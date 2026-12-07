package app.voicecal

import android.content.Context

class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("voicecal", Context.MODE_PRIVATE)

    private fun s(k: String, d: String = "") = sp.getString(k, d) ?: d
    private fun put(k: String, v: String) = sp.edit().putString(k, v).apply()

    /** gigachat | yandex | gemini */
    var provider: String
        get() = s("provider", "gigachat")
        set(v) = put("provider", v)

    // GigaChat
    var gigaKey: String
        get() = s("gigaKey")
        set(v) = put("gigaKey", v)
    var gigaScope: String
        get() = s("gigaScope", "GIGACHAT_API_PERS")
        set(v) = put("gigaScope", v)
    var gigaBaseUrl: String
        get() = s("gigaBaseUrl", "https://api.giga.chat/v1")
        set(v) = put("gigaBaseUrl", v)
    var gigaModel: String
        get() = s("gigaModel", "GigaChat-2")
        set(v) = put("gigaModel", v)

    // YandexGPT
    var yandexKey: String
        get() = s("yandexKey")
        set(v) = put("yandexKey", v)
    var yandexFolder: String
        get() = s("yandexFolder")
        set(v) = put("yandexFolder", v)
    var yandexModel: String
        get() = s("yandexModel", "yandexgpt")
        set(v) = put("yandexModel", v)

    // Gemini
    var geminiKey: String
        get() = s("geminiKey")
        set(v) = put("geminiKey", v)
    var geminiModel: String
        get() = s("geminiModel", "gemini-3.5-flash-lite")
        set(v) = put("geminiModel", v)
    var geminiBaseUrl: String
        get() = s("geminiBaseUrl", "https://generativelanguage.googleapis.com")
        set(v) = put("geminiBaseUrl", v)

    // Напоминания
    var defaultReminder: Int
        get() = sp.getInt("defaultReminder", 30)
        set(v) = sp.edit().putInt("defaultReminder", v).apply()
    var notifyHour: Int
        get() = sp.getInt("notifyHour", 9)
        set(v) = sp.edit().putInt("notifyHour", v).apply()
    var notifyMinute: Int
        get() = sp.getInt("notifyMinute", 0)
        set(v) = sp.edit().putInt("notifyMinute", v).apply()

    // Календарь
    var calendarId: Long
        get() = sp.getLong("calendarId", -1L)
        set(v) = sp.edit().putLong("calendarId", v).apply()

    var setupShown: Boolean
        get() = sp.getBoolean("setupShown", false)
        set(v) = sp.edit().putBoolean("setupShown", v).apply()
}
