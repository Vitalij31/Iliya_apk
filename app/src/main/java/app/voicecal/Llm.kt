package app.voicecal

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class LlmHttpException(val code: Int, val body: String) : Exception("HTTP $code: $body")
class LlmConfigException(msg: String) : Exception(msg)
class LlmParseException(msg: String, cause: Throwable? = null) : Exception(msg, cause)

interface LlmClient {
    suspend fun complete(system: String, user: String): String
}

// ---------- HTTP ----------

object Http {
    fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
        ssl: SSLSocketFactory? = null
    ): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            if (conn is HttpsURLConnection && ssl != null) conn.sslSocketFactory = ssl
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw LlmHttpException(code, text.take(500))
            return text
        } finally {
            conn.disconnect()
        }
    }

    fun getBytes(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            if (conn.responseCode != 200) throw LlmHttpException(conn.responseCode, "")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }
}

private inline fun <T> extract(raw: String, block: () -> T): T = try {
    block()
} catch (e: Exception) {
    throw LlmParseException("Неожиданный формат ответа: ${raw.take(300)}", e)
}

// ---------- Сертификаты Минцифры (нужны для GigaChat) ----------

object GigaCerts {
    private val URLS = listOf(
        "https://gu-st.ru/content/lending/russian_trusted_root_ca_pem.crt",
        "https://gu-st.ru/content/lending/russian_trusted_sub_ca_pem.crt"
    )

    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "certs")

    fun installed(ctx: Context): Boolean = dir(ctx).listFiles()?.any { it.length() > 0 } == true

    /** Скачивает корневой (и промежуточный) сертификат. Вызывать не с главного потока. */
    fun download(ctx: Context): Boolean {
        val d = dir(ctx)
        d.mkdirs()
        var rootOk = false
        URLS.forEachIndexed { i, u ->
            try {
                val bytes = Http.getBytes(u)
                CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(bytes))
                File(d, "ru$i.crt").writeBytes(bytes)
                if (i == 0) rootOk = true
            } catch (e: Exception) {
                // промежуточный сертификат может не скачаться — это не критично
            }
        }
        return rootOk
    }

    /** SSLSocketFactory: системные CA + сертификаты Минцифры. null, если своих сертификатов нет. */
    fun sslFactory(ctx: Context): SSLSocketFactory? {
        val files = dir(ctx).listFiles()?.filter { it.isFile && it.length() > 0 } ?: return null
        if (files.isEmpty()) return null
        val cf = CertificateFactory.getInstance("X.509")
        val ks = KeyStore.getInstance(KeyStore.getDefaultType())
        ks.load(null, null)
        var i = 0
        val def = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        def.init(null as KeyStore?)
        val sysTm = def.trustManagers.filterIsInstance<X509TrustManager>().first()
        sysTm.acceptedIssuers.forEach { ks.setCertificateEntry("sys${i++}", it) }
        files.forEach { f ->
            f.inputStream().use { ins ->
                cf.generateCertificates(ins).forEach { c -> ks.setCertificateEntry("ru${i++}", c) }
            }
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(ks)
        val sc = SSLContext.getInstance("TLS")
        sc.init(null, tmf.trustManagers, null)
        return sc.socketFactory
    }
}

// ---------- GigaChat ----------

class GigaChatClient(private val ctx: Context, private val p: Prefs) : LlmClient {
    companion object {
        private var cachedToken: String? = null
        private var cachedExp = 0L
        private var cachedFor = ""
        private const val OAUTH_URL = "https://ngw.devices.sberbank.ru:9443/api/v2/oauth"
    }

    override suspend fun complete(system: String, user: String): String = withContext(Dispatchers.IO) {
        if (p.gigaKey.isBlank()) throw LlmConfigException("Не указан Authorization Key GigaChat. Откройте настройки.")
        try {
            call(system, user)
        } catch (e: SSLException) {
            if (!GigaCerts.installed(ctx) && GigaCerts.download(ctx)) call(system, user) else throw e
        }
    }

    private fun authKey(): String = p.gigaKey.trim().removePrefix("Basic ").trim()

    private fun token(ssl: SSLSocketFactory?, force: Boolean): String {
        val now = System.currentTimeMillis()
        val t = cachedToken
        if (!force && t != null && cachedFor == authKey() && now < cachedExp - 60_000) return t
        val raw = Http.post(
            OAUTH_URL,
            mapOf(
                "Authorization" to "Basic ${authKey()}",
                "RqUID" to UUID.randomUUID().toString(),
                "Content-Type" to "application/x-www-form-urlencoded",
                "Accept" to "application/json"
            ),
            "scope=" + URLEncoder.encode(p.gigaScope.trim(), "UTF-8"),
            ssl
        )
        val o = AppJson.parseToJsonElement(raw).jsonObject
        val nt = extract(raw) { o["access_token"]!!.jsonPrimitive.content }
        cachedToken = nt
        cachedExp = o["expires_at"]?.jsonPrimitive?.longOrNull ?: (now + 25 * 60_000L)
        cachedFor = authKey()
        return nt
    }

    private fun call(system: String, user: String): String {
        val ssl = GigaCerts.sslFactory(ctx)
        val body = buildJsonObject {
            put("model", p.gigaModel.trim())
            put("temperature", 0.1)
            putJsonArray("messages") {
                add(buildJsonObject { put("role", "system"); put("content", system) })
                add(buildJsonObject { put("role", "user"); put("content", user) })
            }
        }.toString()
        val url = p.gigaBaseUrl.trim().trimEnd('/') + "/chat/completions"
        fun send(force: Boolean): String = Http.post(
            url,
            mapOf(
                "Authorization" to "Bearer ${token(ssl, force)}",
                "Content-Type" to "application/json",
                "Accept" to "application/json"
            ),
            body,
            ssl
        )
        val raw = try {
            send(false)
        } catch (e: LlmHttpException) {
            if (e.code == 401) send(true) else throw e
        }
        return extract(raw) {
            AppJson.parseToJsonElement(raw).jsonObject["choices"]!!.jsonArray[0]
                .jsonObject["message"]!!.jsonObject["content"]!!.jsonPrimitive.content
        }
    }
}

// ---------- YandexGPT ----------

class YandexClient(private val p: Prefs) : LlmClient {
    override suspend fun complete(system: String, user: String): String = withContext(Dispatchers.IO) {
        if (p.yandexKey.isBlank() || p.yandexFolder.isBlank()) {
            throw LlmConfigException("Для YandexGPT нужны API-ключ и ID каталога. Откройте настройки.")
        }
        val body = buildJsonObject {
            put("modelUri", "gpt://${p.yandexFolder.trim()}/${p.yandexModel.trim()}")
            putJsonObject("completionOptions") {
                put("stream", false)
                put("temperature", 0.1)
                put("maxTokens", "2000")
            }
            putJsonArray("messages") {
                add(buildJsonObject { put("role", "system"); put("text", system) })
                add(buildJsonObject { put("role", "user"); put("text", user) })
            }
        }.toString()
        val raw = Http.post(
            "https://llm.api.cloud.yandex.net/foundationModels/v1/completion",
            mapOf(
                "Authorization" to "Api-Key ${p.yandexKey.trim()}",
                "x-folder-id" to p.yandexFolder.trim(),
                "Content-Type" to "application/json"
            ),
            body
        )
        extract(raw) {
            AppJson.parseToJsonElement(raw).jsonObject["result"]!!.jsonObject["alternatives"]!!.jsonArray[0]
                .jsonObject["message"]!!.jsonObject["text"]!!.jsonPrimitive.content
        }
    }
}

// ---------- Gemini ----------

class GeminiClient(private val p: Prefs) : LlmClient {
    override suspend fun complete(system: String, user: String): String = withContext(Dispatchers.IO) {
        if (p.geminiKey.isBlank()) throw LlmConfigException("Не указан API-ключ Gemini. Откройте настройки.")
        val body = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") { add(buildJsonObject { put("text", system) }) }
            }
            putJsonArray("contents") {
                add(buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { add(buildJsonObject { put("text", user) }) }
                })
            }
            putJsonObject("generationConfig") {
                put("temperature", 0.1)
                put("responseMimeType", "application/json")
            }
        }.toString()
        val url = p.geminiBaseUrl.trim().trimEnd('/') + "/v1beta/models/${p.geminiModel.trim()}:generateContent"
        val raw = Http.post(
            url,
            mapOf("x-goog-api-key" to p.geminiKey.trim(), "Content-Type" to "application/json"),
            body
        )
        extract(raw) {
            val parts = AppJson.parseToJsonElement(raw).jsonObject["candidates"]!!.jsonArray[0]
                .jsonObject["content"]!!.jsonObject["parts"]!!.jsonArray
            parts.joinToString("") { (it as JsonElement).jsonObject["text"]?.jsonPrimitive?.content ?: "" }
        }
    }
}

object LlmFactory {
    fun create(ctx: Context, p: Prefs): LlmClient = when (p.provider) {
        "yandex" -> YandexClient(p)
        "gemini" -> GeminiClient(p)
        else -> GigaChatClient(ctx.applicationContext, p)
    }
}

// ---------- Промпт и разбор ответа ----------

object PromptBuilder {
    fun build(ctx: Context, now: ZonedDateTime = ZonedDateTime.now()): String {
        val tpl = ctx.assets.open("llm_prompt.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
        return tpl
            .replace("{CURRENT_DATE}", now.toLocalDate().toString())
            .replace("{DAY_OF_WEEK}", now.dayOfWeek.getDisplayName(TextStyle.FULL, RU))
            .replace("{CURRENT_TIME}", now.format(DateTimeFormatter.ofPattern("HH:mm")))
            .replace("{TIMEZONE}", now.zone.id)
    }
}

object LlmParser {
    fun extractJson(raw: String): String {
        val s = raw.trim()
        val a = s.indexOf('{')
        val b = s.lastIndexOf('}')
        if (a < 0 || b <= a) throw LlmParseException("В ответе нет JSON")
        return s.substring(a, b + 1)
    }

    fun parse(raw: String): LlmResponse {
        try {
            val r = AppJson.decodeFromString(LlmResponse.serializer(), extractJson(raw))
            return LlmResponse(r.events.mapNotNull { it.sanitized() }, r.ignored)
        } catch (e: LlmParseException) {
            throw e
        } catch (e: Exception) {
            throw LlmParseException("Невалидный JSON", e)
        }
    }
}

/** Один автоматический повтор запроса, если ответ не разобрался как JSON. Сетевые ошибки не повторяются. */
suspend fun parseWithRetry(client: LlmClient, system: String, user: String): LlmResponse {
    var last: Exception? = null
    for (attempt in 0..1) {
        val sys = if (attempt == 0) system else system +
            "\n\nВАЖНО: предыдущий ответ не удалось разобрать как JSON. Верни ТОЛЬКО один JSON-объект по схеме, без markdown и пояснений."
        try {
            return LlmParser.parse(client.complete(sys, user))
        } catch (e: LlmParseException) {
            last = e
        }
    }
    throw LlmParseException("Ответ модели не разобран после повтора", last)
}
