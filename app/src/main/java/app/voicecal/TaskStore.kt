package app.voicecal

import android.content.Context
import java.io.File

/** Хранилище дел: один JSON-файл во внутренней памяти приложения. */
object TaskStore {
    private val lock = Any()

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "tasks.json")

    fun load(ctx: Context): TaskDb = synchronized(lock) {
        val f = file(ctx)
        if (!f.exists()) return@synchronized TaskDb()
        try {
            AppJson.decodeFromString(TaskDb.serializer(), f.readText())
        } catch (e: Exception) {
            // повреждённый файл не затираем молча — оставляем копию
            f.renameTo(File(f.path + ".bad"))
            TaskDb()
        }
    }

    fun save(ctx: Context, db: TaskDb) = synchronized(lock) {
        val f = file(ctx)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(AppJson.encodeToString(TaskDb.serializer(), db))
        if (!tmp.renameTo(f)) {
            f.writeText(tmp.readText())
            tmp.delete()
        }
    }
}
