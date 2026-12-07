package app.voicecal

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

val AppJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    isLenient = true
    encodeDefaults = true
}

val RU: Locale = Locale("ru")

// ---------- Ответ LLM ----------

@Serializable
data class LlmResponse(
    val events: List<LlmEvent> = emptyList(),
    val ignored: List<String> = emptyList()
)

@Serializable
data class LlmEvent(
    val title: String = "",
    val date: String? = null,
    val time: String? = null,
    @SerialName("end_time") val endTime: String? = null,
    val priority: String = "normal",
    @SerialName("reminders_minutes") val remindersMinutes: List<Int>? = null,
    val location: String? = null,
    val notes: String? = null,
    val recurrence: String = "none",
    val confidence: String = "medium",
    val ambiguity: String? = null
)

private val TIME_RE = Regex("^(\\d{1,2}):(\\d{2})$")
private val RECURRENCES = setOf("none", "daily", "weekdays", "weekly", "monthly", "yearly")

fun normTime(s: String?): String? {
    val m = TIME_RE.matchEntire((s ?: return null).trim()) ?: return null
    val h = m.groupValues[1].toInt()
    val mi = m.groupValues[2].toInt()
    if (h !in 0..23 || mi !in 0..59) return null
    return "%02d:%02d".format(h, mi)
}

fun normDate(s: String?): String? {
    if (s == null) return null
    return try {
        LocalDate.parse(s.trim()).toString()
    } catch (e: Exception) {
        null
    }
}

/** Проверка и нормализация события от LLM. null — событие отбрасывается (нет названия). */
fun LlmEvent.sanitized(): LlmEvent? {
    val t = title.trim()
    if (t.isEmpty()) return null
    val d = normDate(date)
    val tm = normTime(time)
    val et = if (tm != null) normTime(endTime) else null
    var conf = confidence.lowercase().takeIf { it in setOf("high", "medium", "low") } ?: "medium"
    var amb = ambiguity?.takeIf { it.isNotBlank() }
    if (date != null && d == null) {
        amb = amb ?: "дата не распознана"
    }
    if (d == null) conf = "low"
    return copy(
        title = t,
        date = d,
        time = tm,
        endTime = et,
        priority = if (priority.lowercase() == "high") "high" else "normal",
        remindersMinutes = remindersMinutes
            ?.filter { it in 0..525_600 }
            ?.distinct()
            ?.takeIf { it.isNotEmpty() },
        location = location?.takeIf { it.isNotBlank() },
        notes = notes?.takeIf { it.isNotBlank() },
        recurrence = recurrence.lowercase().takeIf { it in RECURRENCES } ?: "none",
        confidence = conf,
        ambiguity = amb
    )
}

// ---------- Черновик на экране подтверждения ----------

data class Draft(
    val id: Int,
    val title: String,
    val date: LocalDate?,
    val time: LocalTime?,
    val endTime: LocalTime?,
    val priority: String,
    val reminders: List<Int>?,
    val location: String?,
    val notes: String?,
    val recurrence: String,
    val confidence: String,
    val ambiguity: String?,
    val include: Boolean = true
)

fun LlmEvent.toDraft(id: Int) = Draft(
    id = id,
    title = title,
    date = date?.let { LocalDate.parse(it) },
    time = time?.let { LocalTime.parse(it) },
    endTime = endTime?.let { LocalTime.parse(it) },
    priority = priority,
    reminders = remindersMinutes,
    location = location,
    notes = notes,
    recurrence = recurrence,
    confidence = confidence,
    ambiguity = ambiguity
)

data class EditData(
    val title: String,
    val date: LocalDate?,
    val time: LocalTime?,
    val notes: String
)

// ---------- Сохранённое дело ----------

@Serializable
data class Task(
    val id: String,
    val seq: Long,
    val title: String,
    val date: String,
    val time: String? = null,
    val endTime: String? = null,
    val priority: String = "normal",
    val reminders: List<Int>? = null,
    val location: String? = null,
    val notes: String? = null,
    val recurrence: String = "none",
    val confidence: String = "high",
    val ambiguity: String? = null,
    val noDate: Boolean = false,
    val done: Boolean = false,
    val doneDates: List<String> = emptyList(),
    val eventId: Long? = null
)

@Serializable
data class TaskDb(
    val tasks: List<Task> = emptyList(),
    val nextSeq: Long = 1
)

val Task.localDate: LocalDate get() = LocalDate.parse(date)
val Task.localTime: LocalTime? get() = time?.let { LocalTime.parse(it) }
val Task.localEndTime: LocalTime? get() = endTime?.let { LocalTime.parse(it) }

fun Task.occursOn(d: LocalDate): Boolean {
    val base = localDate
    if (d.isBefore(base)) return false
    return when (recurrence) {
        "daily" -> true
        "weekdays" -> d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY
        "weekly" -> ChronoUnit.DAYS.between(base, d) % 7 == 0L
        "monthly" -> d.dayOfMonth == minOf(base.dayOfMonth, d.lengthOfMonth())
        "yearly" -> d.monthValue == base.monthValue &&
            d.dayOfMonth == minOf(base.dayOfMonth, d.lengthOfMonth())
        else -> d == base
    }
}

/** Ближайшие вхождения, начиная с даты [from]. */
fun Task.occurrences(from: LocalDate, count: Int): List<LocalDate> {
    if (recurrence == "none") return if (!localDate.isBefore(from)) listOf(localDate) else emptyList()
    val out = ArrayList<LocalDate>()
    var d = if (localDate.isAfter(from)) localDate else from
    var guard = 0
    while (out.size < count && guard < 800) {
        if (occursOn(d)) out.add(d)
        d = d.plusDays(1)
        guard++
    }
    return out
}

fun Task.isDoneOn(d: LocalDate): Boolean =
    if (recurrence == "none") done else doneDates.contains(d.toString())

fun recurrenceLabel(r: String): String? = when (r) {
    "daily" -> "каждый день"
    "weekdays" -> "по будням"
    "weekly" -> "каждую неделю"
    "monthly" -> "каждый месяц"
    "yearly" -> "каждый год"
    else -> null
}

fun fullDate(d: LocalDate): String =
    d.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", RU)).replaceFirstChar { it.uppercase() }

fun shortDate(d: LocalDate): String = d.format(DateTimeFormatter.ofPattern("d MMM", RU))

fun remindersText(mins: List<Int>?): String? {
    if (mins == null) return null
    return mins.joinToString(", ") { m ->
        when {
            m == 0 -> "в момент события"
            m % 1440 == 0 -> "за ${m / 1440} дн."
            m % 60 == 0 -> "за ${m / 60} ч"
            else -> "за $m мин"
        }
    }
}
