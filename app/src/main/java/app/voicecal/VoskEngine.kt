package app.voicecal

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/** Офлайн-распознавание речи (Vosk) + загрузка русской модели при первом запуске. */
class VoskEngine(private val ctx: Context) {
    companion object {
        const val MODEL_NAME = "vosk-model-small-ru-0.22"
        const val MODEL_URL = "https://alphacephei.com/vosk/models/$MODEL_NAME.zip"
        const val RATE = 16000f
    }

    private val root get() = File(ctx.applicationContext.filesDir, "vosk")
    private val modelDir get() = File(root, MODEL_NAME)

    private var model: Model? = null
    private var service: SpeechService? = null
    private val acc = StringBuilder()

    fun isInstalled(): Boolean = File(modelDir, "am").isDirectory && File(modelDir, "graph").isDirectory

    /** Блокирующая загрузка и распаковка модели (~46 МБ). Вызывать из IO. */
    fun download(onProgress: (Float) -> Unit) {
        root.mkdirs()
        val zip = File(root, "$MODEL_NAME.zip.part")
        val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                zip.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress(done.toFloat() / total * 0.92f)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        val tmp = File(root, "tmp")
        tmp.deleteRecursively()
        tmp.mkdirs()
        unzip(zip, tmp)
        zip.delete()
        val extracted = tmp.listFiles()?.firstOrNull { it.isDirectory }
            ?: throw IOException("Пустой архив модели")
        modelDir.deleteRecursively()
        if (!extracted.renameTo(modelDir)) throw IOException("Не удалось сохранить модель")
        tmp.deleteRecursively()
        onProgress(1f)
    }

    private fun unzip(zip: File, dest: File) {
        val destPath = dest.canonicalPath + File.separator
        ZipInputStream(zip.inputStream().buffered()).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                val out = File(dest, e.name).canonicalFile
                if (!out.path.startsWith(destPath)) throw IOException("Недопустимый путь в архиве")
                if (e.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zin.copyTo(it) }
                }
            }
        }
    }

    suspend fun ensureModel() = withContext(Dispatchers.Default) {
        if (model == null) {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            model = Model(modelDir.absolutePath)
        }
    }

    fun text(): String = acc.toString()

    /** Запускает запись. Колбэки приходят в главном потоке. */
    fun start(partialCb: (String) -> Unit, finalCb: (String) -> Unit, errorCb: (Exception) -> Unit) {
        val m = model ?: throw IllegalStateException("Модель не загружена")
        acc.setLength(0)
        val rec = Recognizer(m, RATE)
        val svc = SpeechService(rec, RATE)
        service = svc
        svc.startListening(object : RecognitionListener {
            override fun onPartialResult(hypothesis: String?) {
                partialCb(field(hypothesis, "partial"))
            }

            override fun onResult(hypothesis: String?) {
                append(field(hypothesis, "text"))
            }

            override fun onFinalResult(hypothesis: String?) {
                append(field(hypothesis, "text"))
                finalCb(acc.toString())
            }

            override fun onError(exception: Exception?) {
                errorCb(exception ?: Exception("Ошибка распознавания"))
            }

            override fun onTimeout() {
                finalCb(acc.toString())
            }
        })
    }

    private fun append(t: String) {
        if (t.isBlank()) return
        if (acc.isNotEmpty()) acc.append(' ')
        acc.append(t.trim())
    }

    private fun field(h: String?, key: String): String = try {
        JSONObject(h ?: "{}").optString(key, "")
    } catch (e: Exception) {
        ""
    }

    /** Останавливает запись; итоговый текст придёт в finalCb. */
    fun stop() {
        service?.stop()
    }

    fun release() {
        try {
            service?.shutdown()
        } catch (e: Exception) {
            // ignore
        }
        service = null
    }
}
