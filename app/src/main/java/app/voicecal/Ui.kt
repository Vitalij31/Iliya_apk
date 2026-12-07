package app.voicecal

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalTime

// ---------- корень ----------

@Composable
fun VoiceCalApp(vm: MainViewModel, requestPerms: PermRequester) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            BackHandler(enabled = vm.screen != Screen.Main) { vm.screen = Screen.Main }
            when (vm.screen) {
                Screen.Main -> MainScreen(vm, requestPerms)
                Screen.Confirm -> ConfirmScreen(vm, requestPerms)
                Screen.Settings -> SettingsScreen(vm, requestPerms)
                Screen.Setup -> SetupScreen(vm)
            }
            vm.calendarChoices?.let { list ->
                AlertDialog(
                    onDismissRequest = { vm.dismissCalendarChoice() },
                    title = { Text("В какой календарь записывать?") },
                    text = {
                        Column {
                            list.forEach { c ->
                                TextButton(onClick = { vm.chooseCalendar(c.id) }) {
                                    Text("${c.name} (${c.account})")
                                }
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = { TextButton(onClick = { vm.dismissCalendarChoice() }) { Text("Отмена") } }
                )
            }
        }
    }
}

// ---------- общие куски ----------

fun pickDate(ctx: Context, initial: LocalDate, onPicked: (LocalDate) -> Unit) {
    android.app.DatePickerDialog(
        ctx,
        { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) },
        initial.year, initial.monthValue - 1, initial.dayOfMonth
    ).show()
}

fun pickTime(ctx: Context, initial: LocalTime, onPicked: (LocalTime) -> Unit) {
    android.app.TimePickerDialog(
        ctx,
        { _, h, m -> onPicked(LocalTime.of(h, m)) },
        initial.hour, initial.minute, true
    ).show()
}

@Composable
fun MessageBanner(vm: MainViewModel) {
    vm.message?.let { m ->
        Card(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .clickable { vm.message = null }
        ) {
            Text(m, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun EditDialog(
    initial: EditData,
    allowNoDate: Boolean,
    onSave: (EditData) -> Unit,
    onDismiss: () -> Unit
) {
    var title by remember { mutableStateOf(initial.title) }
    var date by remember { mutableStateOf(initial.date) }
    var time by remember { mutableStateOf(initial.time) }
    var notes by remember { mutableStateOf(initial.notes) }
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Изменить дело") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title, onValueChange = { title = it },
                    label = { Text("Название") }, modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { pickDate(ctx, date ?: LocalDate.now()) { date = it } }) {
                        Text(date?.let { fullDate(it) } ?: "Выбрать дату")
                    }
                    if (date != null && allowNoDate) TextButton(onClick = { date = null }) { Text("✕") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { pickTime(ctx, time ?: LocalTime.of(9, 0)) { time = it } }) {
                        Text(time?.toString() ?: "Время не задано")
                    }
                    if (time != null) TextButton(onClick = { time = null }) { Text("✕") }
                }
                OutlinedTextField(
                    value = notes, onValueChange = { notes = it },
                    label = { Text("Заметка") }, modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (title.isNotBlank()) onSave(EditData(title.trim(), date, time, notes.trim()))
            }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

// ---------- главный экран ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel, requestPerms: PermRequester) {
    val today = LocalDate.now()
    val date = vm.selectedDate
    val dayTasks = vm.tasksOn(date)
    val overdue = if (date == today) vm.overdue() else emptyList()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Голосовой календарь") },
                actions = {
                    TextButton(onClick = { vm.screen = Screen.Setup }) { Text("🔔") }
                    TextButton(onClick = { vm.screen = Screen.Settings }) { Text("⚙") }
                }
            )
        }
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .padding(horizontal = 12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.selectedDate = date.minusDays(1) }) { Text("◀") }
                Text(
                    fullDate(date), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center
                )
                TextButton(onClick = { vm.selectedDate = date.plusDays(1) }) { Text("▶") }
            }
            if (date != today) {
                TextButton(onClick = { vm.selectedDate = today }) { Text("Вернуться к сегодняшнему дню") }
            }
            LazyColumn(Modifier.weight(1f)) {
                if (overdue.isNotEmpty()) {
                    item(key = "h_overdue") {
                        Text(
                            "Не сделано раньше",
                            Modifier.padding(top = 8.dp, bottom = 2.dp),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    items(overdue, key = { "o_" + it.id }) { t -> TaskRow(vm, t, t.localDate, true, requestPerms) }
                    item(key = "h_today") {
                        Text(
                            "На сегодня",
                            Modifier.padding(top = 12.dp, bottom = 2.dp),
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                }
                if (dayTasks.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            "На этот день дел нет. Нажмите «Запись» и расскажите, что нужно сделать.",
                            Modifier.padding(vertical = 16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                items(dayTasks, key = { "d_" + it.id }) { t -> TaskRow(vm, t, date, false, requestPerms) }
            }
            BottomPanel(vm, requestPerms)
        }
    }

    vm.editingTask?.let { t ->
        EditDialog(
            initial = EditData(t.title, t.localDate, t.localTime, t.notes ?: ""),
            allowNoDate = false,
            onSave = { vm.edit(t, it); vm.editingTask = null },
            onDismiss = { vm.editingTask = null }
        )
    }
}

@Composable
fun TaskRow(vm: MainViewModel, t: Task, date: LocalDate, overdue: Boolean, requestPerms: PermRequester) {
    val done = t.isDoneOn(date)
    var menu by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    Card(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
    ) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = done, onCheckedChange = { vm.toggleDone(t, date) })
            Column(Modifier.weight(1f)) {
                Text(
                    (if (t.priority == "high") "❗ " else "") + t.title,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (done) TextDecoration.LineThrough else null
                )
                val sub = buildList {
                    add(t.time ?: "весь день")
                    if (overdue) add(shortDate(t.localDate))
                    if (t.noDate) add("дата не была названа")
                    recurrenceLabel(t.recurrence)?.let { add(it) }
                    t.notes?.let { add(it) }
                }.joinToString(" · ")
                Text(
                    sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (overdue) {
                TextButton(onClick = { vm.moveTo(t, LocalDate.now()) }) { Text("Сегодня") }
            }
            Box {
                TextButton(onClick = { menu = true }) { Text("⋮", fontSize = 20.sp) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Изменить") }, onClick = { menu = false; vm.editingTask = t })
                    if (t.recurrence == "none") {
                        DropdownMenuItem(
                            text = { Text("Перенести на завтра") },
                            onClick = { menu = false; vm.moveTo(t, LocalDate.now().plusDays(1)) }
                        )
                        DropdownMenuItem(
                            text = { Text("Перенести на дату…") },
                            onClick = {
                                menu = false
                                pickDate(ctx, LocalDate.now()) { vm.moveTo(t, it) }
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Перенести голосом") },
                            onClick = { menu = false; vm.startVoiceMove(t, requestPerms) }
                        )
                    }
                    DropdownMenuItem(text = { Text("Удалить") }, onClick = { menu = false; vm.delete(t) })
                }
            }
        }
    }
}

@Composable
fun BottomPanel(vm: MainViewModel, requestPerms: PermRequester) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        MessageBanner(vm)

        if (!vm.modelReady) {
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Для распознавания речи нужна русская модель (около 46 МБ). Она скачивается один раз и потом работает без интернета.")
                    val prog = vm.modelProgress
                    if (prog != null) {
                        LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                        Text("Загрузка… ${(prog * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Button(onClick = { vm.downloadModel() }, modifier = Modifier.padding(top = 8.dp)) {
                            Text("Скачать модель")
                        }
                    }
                }
            }
        }

        val status = when (vm.phase) {
            Phase.Idle -> ""
            Phase.Listening -> if (vm.moveTarget != null) "слушаю… скажите, на когда перенести" else "слушаю…"
            Phase.Recognizing -> "распознаю…"
            Phase.Processing -> "обрабатываю…"
        }
        if (status.isNotEmpty()) {
            Text(status, style = MaterialTheme.typography.titleMedium)
        }
        if (vm.phase == Phase.Listening && vm.partial.isNotBlank()) {
            Text(
                vm.partial,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        }
        if (vm.phase == Phase.Processing) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
        }
        if (vm.phase == Phase.Idle && vm.transcript.isNotBlank() && vm.message != null) {
            TextButton(onClick = { vm.processTranscript() }) { Text("Повторить обработку последней записи") }
        }

        val listening = vm.phase == Phase.Listening
        Button(
            onClick = { vm.onRecordClick(requestPerms) },
            enabled = vm.phase == Phase.Idle || listening,
            colors = if (listening) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            else ButtonDefaults.buttonColors(),
            modifier = Modifier
                .fillMaxWidth()
                .height(76.dp)
        ) {
            Text(if (listening) "■  Стоп" else "●  Запись", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
    }
}

// ---------- подтверждение ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfirmScreen(vm: MainViewModel, requestPerms: PermRequester) {
    var text by remember(vm.transcript) { mutableStateOf(vm.transcript) }
    val count = vm.drafts.count { it.include }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Проверьте дела") },
                navigationIcon = { TextButton(onClick = { vm.cancelDrafts() }) { Text("←") } }
            )
        }
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .padding(horizontal = 12.dp)
        ) {
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                label = { Text("Что я услышал (можно поправить)") },
                modifier = Modifier.fillMaxWidth(), maxLines = 4
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { vm.processTranscript(text) },
                    enabled = vm.phase == Phase.Idle && text.isNotBlank()
                ) { Text("Разобрать заново") }
                if (vm.ignored.isNotEmpty()) {
                    Text(
                        "Отброшено: " + vm.ignored.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (vm.phase == Phase.Processing) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            MessageBanner(vm)
            LazyColumn(Modifier.weight(1f)) {
                items(vm.drafts, key = { it.id }) { d -> DraftCard(d) { vm.updateDraft(it) } }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = { vm.cancelDrafts() }) { Text("Отмена") }
                Button(
                    onClick = { vm.saveDrafts(requestPerms) },
                    enabled = count > 0 && vm.phase == Phase.Idle,
                    modifier = Modifier.weight(1f)
                ) { Text("Записать в календарь ($count)") }
            }
        }
    }
}

@Composable
fun DraftCard(d: Draft, onChange: (Draft) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Card(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.Top) {
            Checkbox(checked = d.include, onCheckedChange = { onChange(d.copy(include = it)) })
            Column(Modifier.weight(1f)) {
                Text(
                    (if (d.priority == "high") "❗ " else "") + d.title,
                    style = MaterialTheme.typography.titleMedium
                )
                val whenText = buildString {
                    append(d.date?.let { fullDate(it) } ?: "дата не названа — поставлю на сегодня")
                    append(" · ")
                    append(d.time?.toString() ?: "весь день")
                    recurrenceLabel(d.recurrence)?.let { append(" · $it") }
                }
                Text(whenText, style = MaterialTheme.typography.bodyMedium)
                remindersText(d.reminders)?.let {
                    Text("Напомнить: $it", style = MaterialTheme.typography.bodySmall)
                }
                d.notes?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (d.confidence == "low") {
                    Text(
                        "⚠ Уверенность низкая" + (d.ambiguity?.let { ": $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            TextButton(onClick = { editing = true }) { Text("Изменить") }
        }
    }
    if (editing) {
        EditDialog(
            initial = EditData(d.title, d.date, d.time, d.notes ?: ""),
            allowNoDate = true,
            onSave = {
                onChange(
                    d.copy(
                        title = it.title,
                        date = it.date,
                        time = it.time,
                        notes = it.notes.ifBlank { null },
                        confidence = if (it.date != null && d.date == null) "medium" else d.confidence
                    )
                )
                editing = false
            },
            onDismiss = { editing = false }
        )
    }
}

// ---------- настройки ----------

@Composable
fun PrefField(
    label: String,
    value: String,
    secret: Boolean = false,
    number: Boolean = false,
    onChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text)
    )
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        Modifier.padding(top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, requestPerms: PermRequester) {
    val p = vm.prefs
    val ctx = LocalContext.current
    var provider by remember { mutableStateOf(p.provider) }
    var gigaKey by remember { mutableStateOf(p.gigaKey) }
    var gigaScope by remember { mutableStateOf(p.gigaScope) }
    var gigaUrl by remember { mutableStateOf(p.gigaBaseUrl) }
    var gigaModel by remember { mutableStateOf(p.gigaModel) }
    var yKey by remember { mutableStateOf(p.yandexKey) }
    var yFolder by remember { mutableStateOf(p.yandexFolder) }
    var yModel by remember { mutableStateOf(p.yandexModel) }
    var gKey by remember { mutableStateOf(p.geminiKey) }
    var gModel by remember { mutableStateOf(p.geminiModel) }
    var gUrl by remember { mutableStateOf(p.geminiBaseUrl) }
    var defRem by remember { mutableStateOf(p.defaultReminder.toString()) }
    var notifyTime by remember { mutableStateOf(LocalTime.of(p.notifyHour, p.notifyMinute)) }
    var cals by remember { mutableStateOf<List<CalInfo>?>(null) }
    var calId by remember { mutableStateOf(p.calendarId) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Настройки") },
                navigationIcon = { TextButton(onClick = { vm.screen = Screen.Main }) { Text("←") } }
            )
        }
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MessageBanner(vm)

            SectionTitle("Нейросеть (LLM)")
            listOf("gigachat" to "GigaChat", "yandex" to "YandexGPT", "gemini" to "Gemini").forEach { (id, name) ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { provider = id; p.provider = id },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = provider == id, onClick = { provider = id; p.provider = id })
                    Text(name)
                }
            }

            when (provider) {
                "gigachat" -> {
                    Text(
                        "Authorization Key из личного кабинета developers.sber.ru (проект GigaChat API → Настройки API). Для физлиц область GIGACHAT_API_PERS.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    PrefField("Authorization Key", gigaKey, secret = true) { gigaKey = it; p.gigaKey = it }
                    PrefField("Область (scope)", gigaScope) { gigaScope = it; p.gigaScope = it }
                    PrefField("Адрес API", gigaUrl) { gigaUrl = it; p.gigaBaseUrl = it }
                    PrefField("Модель", gigaModel) { gigaModel = it; p.gigaModel = it }
                    OutlinedButton(onClick = { vm.downloadCerts() }, enabled = !vm.busy) {
                        Text("Скачать сертификат Минцифры")
                    }
                    Text(
                        "Нужен, если телефон не доверяет серверам GigaChat. Приложение пробует скачать его само при первой ошибке соединения.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                "yandex" -> {
                    Text(
                        "Нужны API-ключ сервисного аккаунта (роль ai.languageModels.user) и ID каталога Yandex Cloud.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    PrefField("API-ключ", yKey, secret = true) { yKey = it; p.yandexKey = it }
                    PrefField("ID каталога", yFolder) { yFolder = it; p.yandexFolder = it }
                    PrefField("Модель (yandexgpt или yandexgpt-lite)", yModel) { yModel = it; p.yandexModel = it }
                }
                else -> {
                    Text(
                        "API-ключ из Google AI Studio. Из России нужен VPN или свой прокси: тогда впишите его адрес в поле «Адрес API».",
                        style = MaterialTheme.typography.bodySmall
                    )
                    PrefField("API-ключ", gKey, secret = true) { gKey = it; p.geminiKey = it }
                    PrefField("Модель", gModel) { gModel = it; p.geminiModel = it }
                    PrefField("Адрес API", gUrl) { gUrl = it; p.geminiBaseUrl = it }
                }
            }
            Button(onClick = { vm.testLlm() }, enabled = !vm.busy) { Text("Проверить подключение") }

            SectionTitle("Напоминания")
            PrefField("Напоминание по умолчанию, минут до события", defRem, number = true) { v ->
                defRem = v.filter { it.isDigit() }.take(5)
                defRem.toIntOrNull()?.let { p.defaultReminder = it }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Время уведомлений для дел без времени:", Modifier.weight(1f))
                OutlinedButton(onClick = {
                    pickTime(ctx, notifyTime) {
                        notifyTime = it
                        p.notifyHour = it.hour
                        p.notifyMinute = it.minute
                        vm.rescheduleAll()
                    }
                }) { Text(notifyTime.toString()) }
            }

            SectionTitle("Календарь")
            Text(
                "Сейчас выбран: " + (cals?.firstOrNull { it.id == calId }?.let { "${it.name} (${it.account})" }
                    ?: if (calId > 0) "календарь №$calId" else "не выбран — спрошу при первой записи"),
                style = MaterialTheme.typography.bodyMedium
            )
            OutlinedButton(onClick = { vm.loadCalendars(requestPerms) { cals = it } }) {
                Text("Показать список календарей")
            }
            cals?.let { list ->
                if (list.isEmpty()) {
                    Text("На телефоне нет календарей, в которые можно писать.")
                    OutlinedButton(onClick = {
                        vm.createLocalCalendar {
                            calId = it
                            vm.loadCalendars(requestPerms) { l -> cals = l }
                        }
                    }) { Text("Создать локальный календарь") }
                }
                list.forEach { c ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { calId = c.id; p.calendarId = c.id },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = calId == c.id, onClick = { calId = c.id; p.calendarId = c.id })
                        Text("${c.name} (${c.account})")
                    }
                }
            }
            Box(Modifier.height(24.dp))
        }
    }
}

// ---------- настройка напоминаний (Xiaomi / HyperOS) ----------

private fun openAppDetails(ctx: Context) {
    try {
        ctx.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (e: Exception) {
        // нечего открывать
    }
}

private fun launchSettings(ctx: Context, intent: Intent) {
    try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        openAppDetails(ctx)
    }
}

@Composable
fun StepCard(title: String, text: String, content: @Composable () -> Unit = {}) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodyMedium)
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val pkg = ctx.packageName
    var tick by remember { mutableStateOf(0) }
    val exact = remember(tick) { Reminders.canScheduleExact(ctx) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Чтобы напоминания приходили") },
                navigationIcon = { TextButton(onClick = { vm.screen = Screen.Main }) { Text("←") } }
            )
        }
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MessageBanner(vm)
            Text(
                "Xiaomi (HyperOS) агрессивно закрывает фоновые приложения. Пройдите все шаги один раз, и уведомления будут приходить вовремя, в том числе после перезагрузки.",
                style = MaterialTheme.typography.bodyMedium
            )

            StepCard("1. Уведомления", "Разрешите показывать уведомления, включая всплывающие и на экране блокировки.") {
                Button(onClick = {
                    launchSettings(
                        ctx,
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                    )
                }) { Text("Открыть настройки уведомлений") }
            }

            StepCard(
                "2. Точные будильники",
                "Статус: " + if (exact) "разрешены ✓" else "не разрешены ✗ (напоминания могут опаздывать)"
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (Build.VERSION.SDK_INT >= 31) {
                        Button(onClick = {
                            launchSettings(
                                ctx,
                                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$pkg"))
                            )
                        }) { Text("Разрешить") }
                    }
                    OutlinedButton(onClick = { tick++ }) { Text("Обновить статус") }
                }
            }

            StepCard(
                "3. Работа в фоне (батарея)",
                "Откройте «О приложении» → «Экономия заряда» и выберите «Нет ограничений». Дополнительно разрешите игнорировать оптимизацию батареи."
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { openAppDetails(ctx) }) { Text("О приложении") }
                    OutlinedButton(onClick = {
                        launchSettings(
                            ctx,
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg"))
                        )
                    }) { Text("Оптимизация") }
                }
            }

            StepCard(
                "4. Автозапуск",
                "Включите «Автозапуск» для этого приложения: без него напоминания не восстановятся после перезагрузки."
            ) {
                Button(onClick = {
                    launchSettings(
                        ctx,
                        Intent().setComponent(
                            ComponentName(
                                "com.miui.securitycenter",
                                "com.miui.permcenter.autostart.AutoStartManagementActivity"
                            )
                        )
                    )
                }) { Text("Открыть автозапуск") }
            }

            StepCard(
                "5. Закрепить в недавних",
                "Откройте список недавних приложений, зажмите карточку «Голосовой календарь» и выберите замок. Так система не будет её выгружать при очистке памяти."
            )

            StepCard(
                "6. Проверка",
                "Нажмите кнопку, заблокируйте экран и подождите минуту: должно прийти тестовое уведомление."
            ) {
                Button(onClick = {
                    Reminders.createChannel(ctx)
                    Reminders.scheduleTest(ctx)
                    vm.message = "Тест запущен: уведомление придёт через минуту. Заблокируйте экран и ждите."
                }) { Text("Тест через минуту") }
            }

            if (!vm.modelReady) {
                StepCard(
                    "7. Распознавание речи",
                    "Модель скачивается один раз (около 46 МБ). Это можно сделать и позже, на главном экране."
                )
            }

            Button(onClick = { vm.screen = Screen.Main }, modifier = Modifier.fillMaxWidth()) { Text("Готово") }
            Box(Modifier.height(16.dp))
        }
    }
}
