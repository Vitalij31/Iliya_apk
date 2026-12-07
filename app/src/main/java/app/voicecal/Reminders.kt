package app.voicecal

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Напоминания: AlarmManager (точные будильники) + уведомления. */
object Reminders {
    const val ACTION = "app.voicecal.REMINDER"
    const val CHANNEL = "reminders"
    private const val MAX = 20

    data class Trigger(val atMillis: Long, val minutes: Int, val date: LocalDate)

    fun createChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(CHANNEL, "Напоминания о делах", NotificationManager.IMPORTANCE_HIGH)
            ch.description = "Уведомления о запланированных делах"
            nm.createNotificationChannel(ch)
        }
    }

    private fun baseIntent(ctx: Context, taskId: String, idx: Int): Intent =
        Intent(ctx, ReminderReceiver::class.java)
            .setAction(ACTION)
            .setData(Uri.parse("voicecal://task/$taskId/$idx"))

    fun cancel(ctx: Context, taskId: String) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        for (i in 0 until MAX) {
            val pi = PendingIntent.getBroadcast(
                ctx, 0, baseIntent(ctx, taskId, i),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            ) ?: continue
            am.cancel(pi)
            pi.cancel()
        }
    }

    fun canScheduleExact(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    /** Моменты срабатывания для ближайших вхождений дела. */
    fun triggers(task: Task, prefs: Prefs, now: Long = System.currentTimeMillis()): List<Trigger> {
        val zone = ZoneId.systemDefault()
        val t = task.localTime
        val mins = task.reminders ?: if (t != null) listOf(prefs.defaultReminder) else listOf(0)
        val notify = LocalTime.of(prefs.notifyHour, prefs.notifyMinute)
        val out = ArrayList<Trigger>()
        for (d in task.occurrences(LocalDate.now(zone), 3)) {
            if (task.isDoneOn(d)) continue
            val base = LocalDateTime.of(d, t ?: notify)
            for (m in mins) {
                val at = base.minusMinutes(m.toLong()).atZone(zone).toInstant().toEpochMilli()
                if (at > now) out.add(Trigger(at, m, d))
            }
        }
        return out.sortedBy { it.atMillis }.take(MAX)
    }

    fun reschedule(ctx: Context, task: Task) {
        cancel(ctx, task.id)
        if (task.recurrence == "none" && task.done) return
        val prefs = Prefs(ctx)
        triggers(task, prefs).forEachIndexed { i, tr ->
            val intent = baseIntent(ctx, task.id, i)
                .putExtra("title", task.title)
                .putExtra("minutes", tr.minutes)
                .putExtra("time", task.time)
                .putExtra("date", tr.date.toString())
                .putExtra("notes", task.notes)
            setAlarm(ctx, tr.atMillis, intent)
        }
    }

    fun rescheduleAll(ctx: Context) {
        TaskStore.load(ctx).tasks.forEach { reschedule(ctx, it) }
    }

    private fun setAlarm(ctx: Context, atMillis: Long, intent: Intent) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            if (canScheduleExact(ctx)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
        }
    }

    /** Тестовое уведомление через минуту — проверить, что телефон не убивает напоминания. */
    fun scheduleTest(ctx: Context) {
        val intent = Intent(ctx, ReminderReceiver::class.java)
            .setAction(ACTION)
            .setData(Uri.parse("voicecal://test/0"))
            .putExtra("title", "Тест напоминаний")
            .putExtra("text", "Если вы видите это уведомление, напоминания работают.")
        setAlarm(ctx, System.currentTimeMillis() + 60_000L, intent)
    }

    private fun whenText(minutes: Int, time: String?): String {
        return if (time != null) {
            when {
                minutes == 0 -> "Сейчас, в $time"
                minutes == 1440 -> "Завтра в $time"
                minutes % 1440 == 0 -> "Через ${minutes / 1440} дн., в $time"
                minutes % 60 == 0 -> "Через ${minutes / 60} ч, в $time"
                else -> "Через $minutes мин, в $time"
            }
        } else {
            when {
                minutes == 0 -> "Сегодня"
                minutes == 1440 -> "Завтра"
                minutes % 1440 == 0 -> "Через ${minutes / 1440} дн."
                else -> "Скоро"
            }
        }
    }

    fun show(ctx: Context, intent: Intent) {
        createChannel(ctx)
        val title = intent.getStringExtra("title") ?: "Дело"
        val text = intent.getStringExtra("text")
            ?: whenText(intent.getIntExtra("minutes", 0), intent.getStringExtra("time"))
        val notes = intent.getStringExtra("notes")
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val body = if (notes.isNullOrBlank()) text else "$text\n$notes"
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        val id = (intent.dataString ?: title).hashCode()
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(id, n)
        } catch (e: SecurityException) {
            // нет разрешения на уведомления
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Reminders.ACTION) return
        Reminders.show(context, intent)
        // следующее вхождение повторяющихся дел и оставшиеся напоминания
        Reminders.rescheduleAll(context)
    }
}

/** Перезагрузка телефона, смена времени/пояса, обновление приложения, выдача права на точные будильники. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Reminders.createChannel(context)
        Reminders.rescheduleAll(context)
    }
}
