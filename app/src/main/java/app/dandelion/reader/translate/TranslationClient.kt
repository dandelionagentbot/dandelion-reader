package app.dandelion.reader.translate

import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

data class TranslationLanguage(
    val code: String,
    val nameEn: String,
    val nameEs: String,
) {
    fun displayName(lang: AppLanguage = AppI18n.currentLanguage): String =
        if (lang == AppLanguage.SPANISH_ES) nameEs else nameEn
}

data class TranslationResult(
    val translatedText: String,
    val detectedSourceCode: String? = null,
)

object TranslationLanguages {
    const val AUTO_CODE = "auto"

    val AUTO = TranslationLanguage(AUTO_CODE, "Detect language", "Detectar idioma")

    val TARGETS: List<TranslationLanguage> = listOf(
        TranslationLanguage("en", "English", "Inglés"),
        TranslationLanguage("es", "Spanish", "Español"),
        TranslationLanguage("fr", "French", "Francés"),
        TranslationLanguage("de", "German", "Alemán"),
        TranslationLanguage("it", "Italian", "Italiano"),
        TranslationLanguage("pt", "Portuguese", "Portugués"),
        TranslationLanguage("ja", "Japanese", "Japonés"),
        TranslationLanguage("ko", "Korean", "Coreano"),
        TranslationLanguage("zh-CN", "Chinese (Simplified)", "Chino (simplificado)"),
        TranslationLanguage("zh-TW", "Chinese (Traditional)", "Chino (tradicional)"),
        TranslationLanguage("ru", "Russian", "Ruso"),
        TranslationLanguage("ar", "Arabic", "Árabe"),
        TranslationLanguage("hi", "Hindi", "Hindi"),
        TranslationLanguage("nl", "Dutch", "Neerlandés"),
        TranslationLanguage("pl", "Polish", "Polaco"),
        TranslationLanguage("tr", "Turkish", "Turco"),
        TranslationLanguage("sv", "Swedish", "Sueco"),
        TranslationLanguage("no", "Norwegian", "Noruego"),
        TranslationLanguage("da", "Danish", "Danés"),
        TranslationLanguage("fi", "Finnish", "Finés"),
        TranslationLanguage("cs", "Czech", "Checo"),
        TranslationLanguage("el", "Greek", "Griego"),
        TranslationLanguage("he", "Hebrew", "Hebreo"),
        TranslationLanguage("uk", "Ukrainian", "Ucraniano"),
        TranslationLanguage("ro", "Romanian", "Rumano"),
        TranslationLanguage("hu", "Hungarian", "Húngaro"),
        TranslationLanguage("id", "Indonesian", "Indonesio"),
        TranslationLanguage("vi", "Vietnamese", "Vietnamita"),
        TranslationLanguage("th", "Thai", "Tailandés"),
        TranslationLanguage("ca", "Catalan", "Catalán"),
        TranslationLanguage("gl", "Galician", "Gallego"),
        TranslationLanguage("eu", "Basque", "Euskera"),
        TranslationLanguage("la", "Latin", "Latín"),
    )

    val SOURCES: List<TranslationLanguage> = listOf(AUTO) + TARGETS

    fun findByCode(code: String?): TranslationLanguage? {
        if (code.isNullOrBlank()) return null
        val trimmed = code.trim()
        if (trimmed.equals(AUTO_CODE, ignoreCase = true)) return AUTO
        TARGETS.firstOrNull { it.code.equals(trimmed, ignoreCase = true) }?.let { return it }
        val base = trimmed.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
        if (base == "zh") return TARGETS.firstOrNull { it.code == "zh-CN" }
        return TARGETS.firstOrNull { it.code.equals(base, ignoreCase = true) }
    }

    fun normalizeSource(stored: String?): String =
        findByCode(stored)?.code ?: AUTO_CODE

    fun normalizeTarget(stored: String?, appLanguage: AppLanguage = AppI18n.currentLanguage): String {
        val found = findByCode(stored)
        if (found != null && found.code != AUTO_CODE) return found.code
        return defaultTargetFor(appLanguage)
    }

    fun defaultTargetFor(appLanguage: AppLanguage): String = when (appLanguage) {
        AppLanguage.SPANISH_ES -> "es"
        AppLanguage.ENGLISH -> "en"
    }
}

/**
 * Free, API-keyless translation client shared by Android and Desktop.
 *
 * Uses Google Translate's keyless endpoints (`clients5.google.com/translate_a/t` primary,
 * `translate.googleapis.com/translate_a/single` fallback) with MyMemory as a third fallback
 * when an explicit source language is known.
 */
class TranslationClient(
    private val http: OkHttpClient = defaultHttpClient,
    private val clients5BaseUrl: String = CLIENTS5_URL,
    private val gtxBaseUrl: String = GTX_URL,
    private val myMemoryBaseUrl: String = MYMEMORY_URL,
) {
    suspend fun translate(
        text: String,
        sourceLang: String,
        targetLang: String,
    ): Result<TranslationResult> = withContext(Dispatchers.IO) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) {
            return@withContext Result.success(TranslationResult(""))
        }
        val sl = TranslationLanguages.normalizeSource(sourceLang)
        val tl = TranslationLanguages.normalizeTarget(targetLang)
        if (sl != TranslationLanguages.AUTO_CODE && sl.equals(tl, ignoreCase = true)) {
            return@withContext Result.success(TranslationResult(cleaned, sl))
        }

        val chunks = splitIntoChunks(cleaned, MAX_CHUNK_CHARS)
        val outParts = ArrayList<String>(chunks.size)
        var detected: String? = if (sl == TranslationLanguages.AUTO_CODE) null else sl

        for (chunk in chunks) {
            val part = translateChunk(chunk, sl, tl).getOrElse { err ->
                return@withContext Result.failure(err)
            }
            outParts += part.translatedText
            if (detected == null && !part.detectedSourceCode.isNullOrBlank()) {
                detected = part.detectedSourceCode
            }
        }
        Result.success(TranslationResult(outParts.joinToString("\n\n"), detected))
    }

    private fun translateChunk(text: String, sourceLang: String, targetLang: String): Result<TranslationResult> {
        var lastError: Throwable? = null

        runCatching { translateViaClients5(text, sourceLang, targetLang) }
            .onSuccess { return Result.success(it) }
            .onFailure { lastError = it }

        runCatching { translateViaGtx(text, sourceLang, targetLang) }
            .onSuccess { return Result.success(it) }
            .onFailure { lastError = it }

        if (sourceLang != TranslationLanguages.AUTO_CODE && text.length <= 490) {
            runCatching { translateViaMyMemory(text, sourceLang, targetLang) }
                .onSuccess { return Result.success(it) }
                .onFailure { lastError = it }
        }

        val detail = lastError?.message?.takeIf { it.isNotBlank() }
        return Result.failure(
            IOException(
                detail ?: tr(
                    "Unable to translate right now. Check your connection and try again.",
                    "No se pudo traducir ahora mismo. Comprueba tu conexión e inténtalo de nuevo.",
                ),
                lastError,
            ),
        )
    }

    private fun translateViaClients5(text: String, sourceLang: String, targetLang: String): TranslationResult {
        val url = clients5BaseUrl.toHttpUrl().newBuilder()
            .addQueryParameter("client", "dict-chrome-ex")
            .addQueryParameter("sl", sourceLang)
            .addQueryParameter("tl", targetLang)
            .build()
        val body = FormBody.Builder()
            .add("q", text)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json,text/plain,*/*")
            .post(body)
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            return parseClients5Response(raw, sourceLang)
                ?: throw IOException("Unexpected translation response")
        }
    }

    private fun translateViaGtx(text: String, sourceLang: String, targetLang: String): TranslationResult {
        val url = gtxBaseUrl.toHttpUrl().newBuilder()
            .addQueryParameter("client", "gtx")
            .addQueryParameter("sl", sourceLang)
            .addQueryParameter("tl", targetLang)
            .addQueryParameter("dt", "t")
            .build()
        val body = FormBody.Builder()
            .add("q", text)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json,text/plain,*/*")
            .post(body)
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            return parseGtxResponse(raw, sourceLang)
                ?: throw IOException("Unexpected translation response")
        }
    }

    private fun translateViaMyMemory(text: String, sourceLang: String, targetLang: String): TranslationResult {
        val url = myMemoryBaseUrl.toHttpUrl().newBuilder()
            .addQueryParameter("q", text)
            .addQueryParameter("langpair", "$sourceLang|$targetLang")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            return parseMyMemoryResponse(raw, sourceLang)
                ?: throw IOException("Unexpected translation response")
        }
    }

    companion object {
        private const val CLIENTS5_URL = "https://clients5.google.com/translate_a/t"
        private const val GTX_URL = "https://translate.googleapis.com/translate_a/single"
        private const val MYMEMORY_URL = "https://api.mymemory.translated.net/get"
        private const val MAX_CHUNK_CHARS = 3800
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        val shared: TranslationClient by lazy { TranslationClient() }

        private val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(12, TimeUnit.SECONDS)
                .build()
        }

        internal fun parseClients5Response(raw: String, sourceLang: String): TranslationResult? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("[")) return null
            val root = runCatching { JSONArray(trimmed) }.getOrNull() ?: return null
            if (root.length() == 0) return null
            val first = root.opt(0)
            // auto-detect shape: [["translated text", "en"]]
            if (first is JSONArray) {
                val sb = StringBuilder()
                var detected: String? = null
                for (i in 0 until root.length()) {
                    val item = root.optJSONArray(i) ?: continue
                    val chunk = item.optString(0, "")
                    if (chunk.isNotEmpty()) sb.append(chunk)
                    if (detected == null) {
                        val lang = item.optString(1, "").trim()
                        if (lang.isNotEmpty()) detected = lang
                    }
                }
                val text = sb.toString()
                if (text.isEmpty()) return null
                return TranslationResult(text, detected ?: sourceLang.takeIf { it != TranslationLanguages.AUTO_CODE })
            }
            // explicit source shape: ["translated text"]
            if (first is String) {
                val sb = StringBuilder()
                for (i in 0 until root.length()) {
                    val part = root.optString(i, "")
                    if (part.isNotEmpty()) sb.append(part)
                }
                val text = sb.toString()
                if (text.isEmpty()) return null
                return TranslationResult(text, sourceLang.takeIf { it != TranslationLanguages.AUTO_CODE })
            }
            return null
        }

        internal fun parseGtxResponse(raw: String, sourceLang: String): TranslationResult? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("[")) return null
            val root = runCatching { JSONArray(trimmed) }.getOrNull() ?: return null
            val sentences = root.optJSONArray(0) ?: return null
            val sb = StringBuilder()
            for (i in 0 until sentences.length()) {
                val pair = sentences.optJSONArray(i) ?: continue
                val chunk = pair.optString(0, "")
                if (chunk.isNotEmpty()) sb.append(chunk)
            }
            val text = sb.toString()
            if (text.isEmpty()) return null
            val detected = root.optString(2, "").trim().takeIf { it.isNotEmpty() }
                ?: sourceLang.takeIf { it != TranslationLanguages.AUTO_CODE }
            return TranslationResult(text, detected)
        }

        internal fun parseMyMemoryResponse(raw: String, sourceLang: String): TranslationResult? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) return null
            val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
            val status = obj.optInt("responseStatus", 0)
            if (status != 200) return null
            val translated = obj.optJSONObject("responseData")?.optString("translatedText", "")?.trim().orEmpty()
            if (translated.isEmpty()) return null
            return TranslationResult(translated, sourceLang.takeIf { it != TranslationLanguages.AUTO_CODE })
        }

        internal fun splitIntoChunks(text: String, maxChars: Int): List<String> {
            if (text.length <= maxChars) return listOf(text)
            val result = ArrayList<String>()
            val paragraphs = text.split(Regex("\\n\\s*\\n"))
            val current = StringBuilder()
            fun flush() {
                if (current.isNotEmpty()) {
                    result += current.toString().trim()
                    current.setLength(0)
                }
            }
            for (rawPara in paragraphs) {
                val para = rawPara.trim()
                if (para.isEmpty()) continue
                if (para.length > maxChars) {
                    flush()
                    var start = 0
                    while (start < para.length) {
                        val end = (start + maxChars).coerceAtMost(para.length)
                        val splitAt = if (end < para.length) {
                            para.lastIndexOf(' ', end).takeIf { it > start + maxChars / 2 } ?: end
                        } else end
                        result += para.substring(start, splitAt).trim()
                        start = splitAt
                        while (start < para.length && para[start].isWhitespace()) start++
                    }
                } else {
                    val sep = if (current.isEmpty()) 0 else 2
                    if (current.length + sep + para.length > maxChars) flush()
                    if (current.isNotEmpty()) current.append("\n\n")
                    current.append(para)
                }
            }
            flush()
            return result
        }
    }
}
