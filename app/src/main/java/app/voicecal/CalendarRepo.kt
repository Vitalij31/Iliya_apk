package app.voicecal

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

data class CalInfo(val id: Long, val name: String, val account: String, val primary: Boolean)

/** Работа с системным календарём (CalendarProvider). Напоминания календаря не создаются: уведомляет само приложение. */
object CalendarRepo {

    fun list(ctx: Context): List<CalInfo> {
        val proj = arrayOf(
            Calendars._ID,
            Calendars.CALENDAR_DISPLAY_NAME,
            Calendars.ACCOUNT_NAME,
            Calendars.OWNER_ACCOUNT
        )
        val out = ArrayList<CalInfo>()
        ctx.contentResolver.query(
            Calendars.CONTENT_URI,
            proj,
            "${Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
            arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
            "${Calendars.ACCOUNT_NAME} ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val account = c.getString(2) ?: ""
                out.add(
                    CalInfo(
                        id = c.getLong(0),
                        name = c.getString(1) ?: "Календарь",
                        account = account,
                        primary = account.isNotEmpty() && account == c.getString(3)
                    )
                )
            }
        }
        return out.sortedByDescending { it.primary }
    }

    /** Локальный календарь без аккаунта — на случай, если на телефоне нет ни одного. */
    fun createLocal(ctx: Context): Long? {
        val accountName = "VoiceCalendar"
        val uri = Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(Calendars.ACCOUNT_NAME, accountName)
            .appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            .build()
        val v = ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, accountName)
            put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(Calendars.NAME, "Голосовой календарь")
            put(Calendars.CALENDAR_DISPLAY_NAME, "Голосовой календарь")
            put(Calendars.CALENDAR_COLOR, 0xFF3F51B5.toInt())
            put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER)
            put(Calendars.OWNER_ACCOUNT, accountName)
            put(Calendars.VISIBLE, 1)
            put(Calendars.SYNC_EVENTS, 1)
            put(Calendars.CALENDAR_TIME_ZONE, ZoneId.systemDefault().id)
        }
        return ctx.contentResolver.insert(uri, v)?.lastPathSegment?.toLongOrNull()
    }

    private fun rrule(t: Task): String? = when (t.recurrence) {
        "daily" -> "FREQ=DAILY"
        "weekdays" -> "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR"
        "weekly" -> "FREQ=WEEKLY;BYDAY=" + t.localDate.dayOfWeek.name.take(2)
        "monthly" -> "FREQ=MONTHLY"
        "yearly" -> "FREQ=YEARLY"
        else -> null
    }

    private fun values(t: Task, calId: Long?): ContentValues {
        val v = ContentValues()
        if (calId != null) v.put(Events.CALENDAR_ID, calId)
        v.put(Events.TITLE, t.title)
        val desc = listOfNotNull(t.notes, t.ambiguity).joinToString("\n")
        v.put(Events.DESCRIPTION, desc)
        v.put(Events.EVENT_LOCATION, t.location ?: "")
        v.put(Events.HAS_ALARM, 0)
        val rule = rrule(t)
        val start: LocalTime? = t.localTime
        if (start == null) {
            // событие на весь день: границы в UTC
            val startMs = t.localDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            v.put(Events.ALL_DAY, 1)
            v.put(Events.EVENT_TIMEZONE, "UTC")
            v.put(Events.DTSTART, startMs)
            if (rule != null) {
                v.put(Events.RRULE, rule)
                v.put(Events.DURATION, "P1D")
                v.putNull(Events.DTEND)
            } else {
                v.put(Events.DTEND, startMs + 86_400_000L)
                v.putNull(Events.RRULE)
                v.putNull(Events.DURATION)
            }
        } else {
            val zone = ZoneId.systemDefault()
            val s = LocalDateTime.of(t.localDate, start).atZone(zone)
            var e = t.localEndTime?.let { LocalDateTime.of(t.localDate, it).atZone(zone) } ?: s.plusHours(1)
            if (!e.isAfter(s)) e = s.plusHours(1)
            v.put(Events.ALL_DAY, 0)
            v.put(Events.EVENT_TIMEZONE, zone.id)
            v.put(Events.DTSTART, s.toInstant().toEpochMilli())
            if (rule != null) {
                val secs = (e.toInstant().toEpochMilli() - s.toInstant().toEpochMilli()) / 1000
                v.put(Events.RRULE, rule)
                v.put(Events.DURATION, "P${secs}S")
                v.putNull(Events.DTEND)
            } else {
                v.put(Events.DTEND, e.toInstant().toEpochMilli())
                v.putNull(Events.RRULE)
                v.putNull(Events.DURATION)
            }
        }
        return v
    }

    fun insert(ctx: Context, t: Task, calId: Long): Long? {
        val uri = ctx.contentResolver.insert(Events.CONTENT_URI, values(t, calId)) ?: return null
        return ContentUris.parseId(uri)
    }

    /** true — событие обновлено; false — события в календаре уже нет. */
    fun update(ctx: Context, t: Task): Boolean {
        val id = t.eventId ?: return false
        val uri = ContentUris.withAppendedId(Events.CONTENT_URI, id)
        return ctx.contentResolver.update(uri, values(t, null), null, null) > 0
    }

    fun delete(ctx: Context, eventId: Long) {
        ctx.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, eventId), null, null)
    }
}
