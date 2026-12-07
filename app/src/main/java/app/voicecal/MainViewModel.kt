package app.voicecal

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import java.util.UUID
import javax.net.ssl.SSLException

enum class Screen { Main, Confirm, Settings, Setup }
enum class Phase { Idle, Listening, Recognizing, Processing }

typealias PermRequester = (Array<String>, (Boolean) -> Unit) -> Unit

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Context get() = getApplication<Application>().applicationContext
    val prefs = Prefs(app)
    private val engine = VoskEngine(app)

    var db by mutableStateOf(TaskDb())
        private set
    var screen by mutableStateOf(Screen.Main)
    var selectedDate by mutableStateOf(LocalDate.now())
    var phase by mutableStateOf(Phase.Idle)
        private set
    var partial by mutableStateOf("")
        private set
    var transcript by mutableStateOf("")
        private set
    var message by mutableStateOf<String?>(null)
    var modelReady by mutableStateOf(false)
        private set
    var modelProgress by mutableStateOf<Float?>(null)
        private set
    var ignored by mutableStateOf<List<String>>(emptyList())
        private set
    var moveTarget by mutableStateOf<Task?>(null)
        private set
    var calendarChoices by mutableStateOf<List<CalInfo>?>(null)
        private set
    var editingTask by mutableStateOf<Task?>(null)
    var busy by mutableStateOf(false)
        private set
    val drafts = mutableStateListOf<Draft>()

    private var afterCalendar: ((Long) -> Unit)? = null
    private var stopTimeout: Job? = null

    init {
        db = TaskStore.load(app)
        modelReady = engine.isInstalled()
        if (!prefs.setupShown) {
            prefs.setupShown = true
            screen = Screen.Setup
        }
    }

    // ---------- списки ----------

    private val order = compareBy<Task>({ if (it.priority == "high") 0 else 1 }, { it.seq })

    /** Дела дня: внутри даты сначала priority=high, потом normal; иначе порядок речи (seq). */
    fun tasksOn(date: LocalDate): List<Task> = db.tasks.filter { it.occursOn(date) }.sortedWith(order)

    /** Невыполненные дела прошлых дней — остаются на виду, пока их не отметят или не перенесут. */
    fun overdue(): List<Task> {
        val today = LocalDate.now()
        return db.tasks
            .filter { it.recurrence == "none" && !it.done && it.localDate.isBefore(today) }
            .sortedWith(compareBy<Task>({ it.localDate }, { it.seq }))
    }

    private fun commit(newDb: TaskDb) {
        db = newDb
        try {
            TaskStore.save(ctx, newDb)
        } catch (e: Exception) {
            message = "Не удалось сохранить данные: ${e.message}"
        }
    }

    private fun replace(t: Task) = commit(db.copy(tasks = db.tasks.map { if (it.id == t.id) t else it }))

    private fun hasCalendarPerm(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    // ---------- действия над делами ----------

    fun toggleDone(t: Task, date: LocalDate) {
        val nt = if (t.recurrence == "none") {
            t.copy(done = !t.done)
        } else {
            val s = date.toString()
            t.copy(doneDates = if (t.doneDates.contains(s)) t.doneDates - s else t.doneDates + s)
        }
        replace(nt)
        viewModelScope.launch(Dispatchers.IO) { Reminders.reschedule(ctx, nt) }
    }

    fun moveTo(t: Task, newDate: LocalDate, newTime: LocalTime? = t.localTime) {
        val nt = t.copy(date = newDate.toString(), time = newTime?.toString(), noDate = false)
        applyChange(nt)
        message = "«${t.title}» перенесено на ${shortDate(newDate)}"
    }

    fun edit(t: Task, e: EditData) {
        val nt = t.copy(
            title = e.title,
            date = (e.date ?: t.localDate).toString(),
            time = e.time?.toString(),
            notes = e.notes.ifBlank { null },
            noDate = if (e.date != null) false else t.noDate
        )
        applyChange(nt)
    }

    private fun applyChange(nt: Task) {
        replace(nt)
        viewModelScope.launch(Dispatchers.IO) {
            Reminders.reschedule(ctx, nt)
            syncCalendar(nt)
        }
    }

    fun delete(t: Task) {
        commit(db.copy(tasks = db.tasks.filter { it.id != t.id }))
        viewModelScope.launch(Dispatchers.IO) {
            Reminders.cancel(ctx, t.id)
            val ev = t.eventId
            if (ev != null && hasCalendarPerm()) {
                try {
                    CalendarRepo.delete(ctx, ev)
                } catch (e: Exception) {
                    // событие уже удалено в календаре
                }
            }
        }
    }

    private suspend fun syncCalendar(t: Task) {
        if (!hasCalendarPerm()) return
        try {
            val calId = prefs.calendarId
            if (t.eventId != null && CalendarRepo.update(ctx, t)) return
            if (calId > 0) {
                val id = CalendarRepo.insert(ctx, t, calId)
                if (id != null) {
                    withContext(Dispatchers.Main) {
                        db.tasks.firstOrNull { it.id == t.id }?.let { replace(it.copy(eventId = id)) }
                    }
                }
            }
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { message = "Календарь: ${e.message}" }
        }
    }

    // ---------- запись голоса ----------

    fun downloadModel() {
        if (modelProgress != null) return
        modelProgress = 0f
        message = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { engine.download { p -> modelProgress = p } }
                modelReady = engine.isInstalled()
                if (!modelReady) message = "Модель скачалась, но повреждена. Попробуйте ещё раз."
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message = "Не удалось скачать модель: ${e.message}. Проверьте интернет."
            } finally {
                modelProgress = null
            }
        }
    }

    fun onRecordClick(requestPerms: PermRequester) {
        if (phase == Phase.Listening) {
            stopRecording()
            return
        }
        if (phase != Phase.Idle) return
        if (!modelReady) {
            message = "Сначала скачайте модель распознавания речи."
            return
        }
        requestPerms(arrayOf(Manifest.permission.RECORD_AUDIO)) { ok ->
            if (ok) startRecording() else message = "Нужен доступ к микрофону."
        }
    }

    fun startVoiceMove(t: Task, requestPerms: PermRequester) {
        if (phase != Phase.Idle) return
        if (!modelReady) {
            message = "Сначала скачайте модель распознавания речи."
            return
        }
        moveTarget = t
        requestPerms(arrayOf(Manifest.permission.RECORD_AUDIO)) { ok ->
            if (ok) {
                startRecording()
            } else {
                moveTarget = null
                message = "Нужен доступ к микрофону."
            }
        }
    }

    private fun startRecording() {
        message = null
        partial = ""
        phase = Phase.Listening
        viewModelScope.launch {
            try {
                engine.ensureModel()
                if (phase != Phase.Listening) {
                    phase = Phase.Idle
                    moveTarget = null
                    return@launch
                }
                engine.start(
                    partialCb = { partial = it },
                    finalCb = { finishRecognition(it) },
                    errorCb = { fail("Ошибка записи: ${it.message}") }
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                fail("Не удалось запустить распознавание: ${e.message}")
            }
        }
    }

    private fun fail(msg: String) {
        stopTimeout?.cancel()
        engine.release()
        phase = Phase.Idle
        partial = ""
        moveTarget = null
        message = msg
    }

    fun stopRecording() {
        if (phase != Phase.Listening) return
        phase = Phase.Recognizing
        engine.stop()
        stopTimeout = viewModelScope.launch {
            delay(3000)
            if (phase == Phase.Recognizing) finishRecognition(engine.text())
        }
    }

    private fun finishRecognition(text: String) {
        if (phase != Phase.Listening && phase != Phase.Recognizing) return
        stopTimeout?.cancel()
        engine.release()
        partial = ""
        val t = text.trim()
        if (t.isEmpty()) {
            phase = Phase.Idle
            moveTarget = null
            message = "Ничего не распознал. Говорите ближе к микрофону и попробуйте ещё раз."
            return
        }
        transcript = t
        processTranscript(t)
    }

    // ---------- LLM ----------

    fun processTranscript(text: String = transcript) {
        if (phase == Phase.Processing) return
        transcript = text
        phase = Phase.Processing
        message = null
        val target = moveTarget
        viewModelScope.launch {
            try {
                val client = LlmFactory.create(ctx, prefs)
                val system = PromptBuilder.build(ctx)
                val input = if (target != null) "${target.title}: $text" else text
                val resp = parseWithRetry(client, system, input)
                if (target != null) {
                    applyVoiceMove(target, resp)
                } else if (resp.events.isEmpty()) {
                    message = "Дел в речи не нашлось. Распознано: «$text»"
                } else {
                    drafts.clear()
                    resp.events.forEachIndexed { i, e -> drafts.add(e.toDraft(i)) }
                    ignored = resp.ignored
                    screen = Screen.Confirm
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message = friendly(e)
            } finally {
                phase = Phase.Idle
                moveTarget = null
            }
        }
    }

    private fun applyVoiceMove(t: Task, resp: LlmResponse) {
        val ev = resp.events.firstOrNull()
        val d = ev?.date?.let { LocalDate.parse(it) }
        val tm = ev?.time?.let { LocalTime.parse(it) }
        if (d == null && tm == null) {
            message = "Не понял, на когда перенести. Распознано: «$transcript»"
            return
        }
        moveTo(t, d ?: t.localDate, tm ?: t.localTime)
        transcript = ""
    }

    fun friendly(e: Throwable): String = when (e) {
        is LlmConfigException -> e.message ?: "Проверьте настройки LLM."
        is LlmHttpException -> when (e.code) {
            401, 403 -> "Провайдер отклонил ключ (${e.code}). Проверьте ключ и область доступа в настройках."
            429 -> "Лимит запросов исчерпан (429). Подождите немного и повторите."
            else -> "Ошибка сервера LLM (${e.code}). ${e.body.take(160)}"
        }
        is LlmParseException -> "Не удалось разобрать ответ модели. Попробуйте ещё раз."
        is SSLException -> "Не удалось установить защищённое соединение. Для GigaChat нажмите «Скачать сертификат Минцифры» в настройках."
        is IOException -> "Нет связи с сервером LLM. Проверьте интернет (для Gemini из России может понадобиться VPN)."
        else -> "Ошибка: ${e.message}"
    }

    fun testLlm() {
        if (busy) return
        busy = true
        message = "Проверяю подключение…"
        viewModelScope.launch {
            try {
                val resp = parseWithRetry(
                    LlmFactory.create(ctx, prefs),
                    PromptBuilder.build(ctx),
                    "завтра в десять позвонить маме"
                )
                val e = resp.events.firstOrNull()
                message = if (e == null) "Подключение работает, но модель не нашла дел в тестовой фразе."
                else "Работает: «${e.title}», ${e.date ?: "без даты"} ${e.time ?: ""}".trim()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message = friendly(e)
            } finally {
                busy = false
            }
        }
    }

    fun downloadCerts() {
        if (busy) return
        busy = true
        message = "Скачиваю сертификат…"
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { GigaCerts.download(ctx) }
            message = if (ok) "Сертификат Минцифры сохранён." else "Не удалось скачать сертификат. Проверьте интернет."
            busy = false
        }
    }

    // ---------- подтверждение и запись ----------

    fun updateDraft(d: Draft) {
        val i = drafts.indexOfFirst { it.id == d.id }
        if (i >= 0) drafts[i] = d
    }

    fun cancelDrafts() {
        drafts.clear()
        screen = Screen.Main
    }

    fun saveDrafts(requestPerms: PermRequester) {
        if (drafts.none { it.include }) {
            message = "Ничего не выбрано."
            return
        }
        requestPerms(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)) { ok ->
            if (!ok) {
                message = "Без доступа к календарю записать дела нельзя."
            } else {
                ensureCalendar { calId -> persist(drafts.filter { it.include }, calId) }
            }
        }
    }

    private fun ensureCalendar(then: (Long) -> Unit) {
        viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) { CalendarRepo.list(ctx) }
                val saved = prefs.calendarId
                when {
                    list.any { it.id == saved } -> then(saved)
                    list.isEmpty() -> {
                        val id = withContext(Dispatchers.IO) { CalendarRepo.createLocal(ctx) }
                        if (id == null) {
                            message = "На телефоне нет календарей, и создать локальный не удалось."
                        } else {
                            prefs.calendarId = id
                            then(id)
                        }
                    }
                    list.size == 1 -> {
                        prefs.calendarId = list[0].id
                        then(list[0].id)
                    }
                    else -> {
                        afterCalendar = then
                        calendarChoices = list
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message = "Календарь недоступен: ${e.message}"
            }
        }
    }

    fun chooseCalendar(id: Long) {
        prefs.calendarId = id
        calendarChoices = null
        val cb = afterCalendar
        afterCalendar = null
        cb?.invoke(id)
    }

    fun dismissCalendarChoice() {
        calendarChoices = null
        afterCalendar = null
    }

    private fun persist(chosen: List<Draft>, calId: Long) {
        viewModelScope.launch {
            val today = LocalDate.now()
            var seq = db.nextSeq
            val fresh = chosen.map { dr ->
                var date = dr.date
                var noDate = false
                if (date == null) {
                    date = today
                    noDate = true
                }
                if (dr.recurrence == "weekdays" &&
                    (date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY)
                ) {
                    date = date.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
                }
                Task(
                    id = UUID.randomUUID().toString(),
                    seq = seq++,
                    title = dr.title,
                    date = date.toString(),
                    time = dr.time?.toString(),
                    endTime = dr.endTime?.toString(),
                    priority = dr.priority,
                    reminders = dr.reminders,
                    location = dr.location,
                    notes = dr.notes,
                    recurrence = dr.recurrence,
                    confidence = dr.confidence,
                    ambiguity = dr.ambiguity,
                    noDate = noDate
                )
            }
            var failed = 0
            val saved = withContext(Dispatchers.IO) {
                fresh.map { t ->
                    val id = try {
                        CalendarRepo.insert(ctx, t, calId)
                    } catch (e: Exception) {
                        null
                    }
                    if (id == null) failed++
                    val withId = if (id != null) t.copy(eventId = id) else t
                    Reminders.reschedule(ctx, withId)
                    withId
                }
            }
            commit(TaskDb(db.tasks + saved, maxOf(db.nextSeq, seq)))
            drafts.clear()
            ignored = emptyList()
            transcript = ""
            selectedDate = saved.firstOrNull()?.localDate ?: today
            screen = Screen.Main
            message = when {
                failed > 0 -> "Сохранено ${saved.size}, но $failed не попали в календарь."
                !Reminders.canScheduleExact(ctx) -> "Записано: ${saved.size}. Но точные будильники не разрешены — откройте «🔔 Напоминания»."
                else -> "Записано в календарь: ${saved.size}"
            }
        }
    }

    // ---------- календари (экран настроек) ----------

    fun loadCalendars(requestPerms: PermRequester, onDone: (List<CalInfo>) -> Unit) {
        requestPerms(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)) { ok ->
            if (!ok) {
                message = "Нужен доступ к календарю."
            } else {
                viewModelScope.launch {
                    try {
                        onDone(withContext(Dispatchers.IO) { CalendarRepo.list(ctx) })
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        message = "Календарь недоступен: ${e.message}"
                    }
                }
            }
        }
    }

    fun createLocalCalendar(onDone: (Long) -> Unit) {
        viewModelScope.launch {
            try {
                val id = withContext(Dispatchers.IO) { CalendarRepo.createLocal(ctx) }
                if (id == null) {
                    message = "Не удалось создать локальный календарь."
                } else {
                    prefs.calendarId = id
                    onDone(id)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message = "Не удалось создать календарь: ${e.message}"
            }
        }
    }

    // ---------- прочее ----------

    fun rescheduleAll() {
        viewModelScope.launch(Dispatchers.IO) { Reminders.rescheduleAll(ctx) }
    }

    fun reloadFromDisk() {
        db = TaskStore.load(ctx)
    }

    override fun onCleared() {
        engine.release()
        super.onCleared()
    }
}
