package app.dandelion.reader.ai

import app.dandelion.reader.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class OpenRouterConfig(
    val apiKey: String = "",
    val modelSlug: String = "",
    val modelName: String = "",
) {
    val isConfigured: Boolean
        get() = apiKey.trim().isNotBlank() && modelSlug.trim().isNotBlank()

    val displayModel: String
        get() = modelName.ifBlank { modelSlug }
}

data class OpenRouterModel(
    val id: String,
    val name: String,
    val contextLength: Int = 0,
    val promptPricePerMillion: Double? = null,
    val completionPricePerMillion: Double? = null,
    val supportsFileInput: Boolean = true,
    val supportsTools: Boolean = false,
) {
    val isFree: Boolean
        get() = id.endsWith(":free", ignoreCase = true) ||
            (promptPricePerMillion != null && completionPricePerMillion != null &&
                promptPricePerMillion <= 0.0 && completionPricePerMillion <= 0.0)

    fun contextLabel(): String = when {
        contextLength >= 1_000_000 -> {
            val m = contextLength / 1_000_000.0
            if (m == m.toLong().toDouble()) "${m.toLong()}M ctx" else "${"%.1f".format(m)}M ctx"
        }
        contextLength >= 1_000 -> "${contextLength / 1_000}K ctx"
        contextLength > 0 -> "$contextLength ctx"
        else -> ""
    }

    fun priceLabel(): String {
        if (isFree) return "Free"
        val p = promptPricePerMillion ?: return ""
        val c = completionPricePerMillion
        fun fmt(v: Double): String {
            val rounded = kotlin.math.round(v)
            return when {
                v >= 1.0 && kotlin.math.abs(v - rounded) < 0.005 -> "$${rounded.toLong()}"
                v >= 10.0 -> "$${"%.1f".format(v)}"
                v >= 0.01 -> "$${"%.2f".format(v)}"
                else -> "$${"%.3f".format(v)}"
            }
        }
        return if (c != null) "${fmt(p)}/${fmt(c)} per 1M" else "${fmt(p)} per 1M"
    }
}

data class OpenRouterToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String,
)

data class OpenRouterChatResponse(
    val content: String,
    val toolCalls: List<OpenRouterToolCall>,
    val finishReason: String?,
    val rawMessageJson: JSONObject,
    val reasoning: String? = null,
)

open class OpenRouterException(message: String, val httpCode: Int? = null) : IOException(message)
class OpenRouterToolsUnsupportedException(message: String, httpCode: Int?) : OpenRouterException(message, httpCode)

class OpenRouterClient(
    private val client: OkHttpClient = defaultClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) {
    suspend fun fetchFileCapableModels(apiKey: String? = null): List<OpenRouterModel> = withContext(Dispatchers.IO) {
        val url = "${baseUrl.trimEnd('/')}/models"
        val builder = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", "DandelionReader/${BuildConfig.VERSION_NAME}")
            .header("HTTP-Referer", REFERER_URL)
            .header("X-Title", APP_TITLE)
        val trimmedKey = apiKey?.trim().orEmpty()
        if (trimmedKey.isNotEmpty()) {
            builder.header("Authorization", "Bearer $trimmedKey")
        }
        client.newCall(builder.build()).awaitResponse().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw parseError(response.code, bodyStr)
            }
            parseFileCapableModels(bodyStr)
        }
    }

    suspend fun chatCompletion(
        apiKey: String,
        modelSlug: String,
        messages: JSONArray,
        tools: JSONArray? = null,
        includeNativePdfPlugin: Boolean = false,
    ): OpenRouterChatResponse = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        val slug = modelSlug.trim()
        require(key.isNotEmpty()) { "OpenRouter API key is missing." }
        require(slug.isNotEmpty()) { "OpenRouter model slug is missing." }

        val payload = JSONObject()
            .put("model", slug)
            .put("messages", messages)

        if (tools != null && tools.length() > 0) {
            payload.put("tools", tools)
            payload.put("tool_choice", "auto")
        }
        if (includeNativePdfPlugin) {
            payload.put(
                "plugins",
                JSONArray().put(
                    JSONObject()
                        .put("id", "file-parser")
                        .put("pdf", JSONObject().put("engine", "native")),
                ),
            )
        }

        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/chat/completions")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .header("User-Agent", "DandelionReader/${BuildConfig.VERSION_NAME}")
            .header("HTTP-Referer", REFERER_URL)
            .header("X-Title", APP_TITLE)
            .build()

        client.newCall(request).awaitResponse().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val err = parseError(response.code, bodyStr)
                if (tools != null && tools.length() > 0 && isToolsUnsupportedError(response.code, err.message.orEmpty())) {
                    throw OpenRouterToolsUnsupportedException(err.message ?: "Model does not support tools.", response.code)
                }
                throw err
            }
            parseChatCompletion(bodyStr)
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://openrouter.ai/api/v1"
        private const val REFERER_URL = "https://github.com/dandelionagentbot/dandelion-reader"
        private const val APP_TITLE = "Dandelion Reader"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        val defaultClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .build()

        fun parseFileCapableModels(rawJson: String): List<OpenRouterModel> {
            val root = JSONObject(rawJson)
            val data = root.optJSONArray("data") ?: return emptyList()
            val out = ArrayList<OpenRouterModel>(data.length())
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optString("id").trim()
                if (id.isEmpty()) continue
                if (id.endsWith(":batch", ignoreCase = true)) continue

                val arch = item.optJSONObject("architecture")
                val modalities = arch?.optJSONArray("input_modalities")
                var supportsFile = false
                if (modalities != null) {
                    for (m in 0 until modalities.length()) {
                        if (modalities.optString(m).equals("file", ignoreCase = true)) {
                            supportsFile = true
                            break
                        }
                    }
                }
                if (!supportsFile) continue

                val supportedParams = item.optJSONArray("supported_parameters")
                var supportsTools = false
                if (supportedParams != null) {
                    for (p in 0 until supportedParams.length()) {
                        if (supportedParams.optString(p).equals("tools", ignoreCase = true)) {
                            supportsTools = true
                            break
                        }
                    }
                }

                val pricing = item.optJSONObject("pricing")
                val promptPerTok = pricing?.optString("prompt")?.toDoubleOrNull()
                val completionPerTok = pricing?.optString("completion")?.toDoubleOrNull()
                val promptPerM = promptPerTok?.takeIf { it >= 0.0 }?.times(1_000_000.0)
                val completionPerM = completionPerTok?.takeIf { it >= 0.0 }?.times(1_000_000.0)

                val name = item.optString("name").trim().ifEmpty { id }
                val contextLength = item.optInt("context_length", 0).coerceAtLeast(0)
                out += OpenRouterModel(
                    id = id,
                    name = name,
                    contextLength = contextLength,
                    promptPricePerMillion = promptPerM,
                    completionPricePerMillion = completionPerM,
                    supportsFileInput = true,
                    supportsTools = supportsTools,
                )
            }
            return out
        }

        fun parseChatCompletion(rawJson: String): OpenRouterChatResponse {
            val root = JSONObject(rawJson)
            root.optJSONObject("error")?.let { errObj ->
                val msg = errObj.optString("message").ifBlank { "OpenRouter returned an error." }
                val code = errObj.optInt("code").takeIf { it > 0 }
                throw OpenRouterException(msg, code)
            }
            val choices = root.optJSONArray("choices")
            if (choices == null || choices.length() == 0) {
                throw OpenRouterException("OpenRouter returned an empty response.")
            }
            val first = choices.getJSONObject(0)
            val finishReason = first.optString("finish_reason").takeIf { it.isNotBlank() }
            val message = first.optJSONObject("message")
                ?: throw OpenRouterException("OpenRouter response did not include a message.")

            val rawText = extractMessageContent(message.opt("content"))
            val (cleanText, inlineThink) = splitInlineThinkBlocks(rawText)
            val apiReasoning = extractReasoning(message)
            val combinedReasoning = listOfNotNull(apiReasoning, inlineThink)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString("\n\n")
                .takeIf { it.isNotEmpty() }

            val toolCalls = ArrayList<OpenRouterToolCall>()
            val rawToolCalls = message.optJSONArray("tool_calls")
            if (rawToolCalls != null) {
                for (i in 0 until rawToolCalls.length()) {
                    val tc = rawToolCalls.optJSONObject(i) ?: continue
                    val fn = tc.optJSONObject("function") ?: continue
                    val id = tc.optString("id").ifBlank { "call_$i" }
                    val name = fn.optString("name").trim()
                    if (name.isEmpty()) continue
                    val rawArgs = fn.opt("arguments")
                    val argsStr = when (rawArgs) {
                        is String -> rawArgs
                        is JSONObject -> rawArgs.toString()
                        else -> "{}"
                    }
                    toolCalls += OpenRouterToolCall(id = id, name = name, argumentsJson = argsStr)
                }
            }
            return OpenRouterChatResponse(
                content = cleanText,
                toolCalls = toolCalls,
                finishReason = finishReason,
                rawMessageJson = message,
                reasoning = combinedReasoning,
            )
        }

        private fun extractReasoning(message: JSONObject): String? {
            val direct = message.optString("reasoning").takeIf { it.isNotBlank() && it != "null" }
                ?: message.optString("reasoning_content").takeIf { it.isNotBlank() && it != "null" }
            if (direct != null) return direct.trim()
            val details = message.optJSONArray("reasoning_details") ?: return null
            val parts = ArrayList<String>()
            for (i in 0 until details.length()) {
                val obj = details.optJSONObject(i) ?: continue
                val text = obj.optString("text").takeIf { it.isNotBlank() }
                    ?: obj.optString("summary").takeIf { it.isNotBlank() }
                if (text != null) parts += text.trim()
            }
            return parts.joinToString("\n\n").takeIf { it.isNotBlank() }
        }

        private val THINK_BLOCK_REGEX = Regex("(?is)<think>(.*?)</think>")

        private fun splitInlineThinkBlocks(raw: String): Pair<String, String?> {
            if (!raw.contains("<think>", ignoreCase = true)) return raw to null
            val thoughts = ArrayList<String>()
            val cleaned = THINK_BLOCK_REGEX.replace(raw) { m ->
                val inner = m.groupValues[1].trim()
                if (inner.isNotEmpty()) thoughts += inner
                ""
            }.trim()
            return cleaned to thoughts.joinToString("\n\n").takeIf { it.isNotBlank() }
        }

        private fun extractMessageContent(raw: Any?): String = when (raw) {
            null, JSONObject.NULL -> ""
            is String -> raw
            is JSONArray -> buildString {
                for (i in 0 until raw.length()) {
                    val part = raw.opt(i)
                    when (part) {
                        is String -> append(part)
                        is JSONObject -> {
                            val t = part.optString("text")
                            if (t.isNotEmpty()) append(t)
                        }
                    }
                }
            }
            else -> raw.toString()
        }

        private fun parseError(httpCode: Int, body: String): OpenRouterException {
            val detail = runCatching {
                val obj = JSONObject(body)
                val err = obj.optJSONObject("error")
                val meta = err?.optJSONObject("metadata")
                val raw = meta?.optString("raw")?.takeIf { it.isNotBlank() }
                val msg = err?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: obj.optString("message").takeIf { it.isNotBlank() }
                when {
                    msg != null && raw != null && !msg.contains(raw) -> "$msg ($raw)"
                    msg != null -> msg
                    raw != null -> raw
                    else -> null
                }
            }.getOrNull()

            val friendly = when (httpCode) {
                401 -> detail ?: "Invalid OpenRouter API key (HTTP 401)."
                402 -> detail ?: "Insufficient OpenRouter credits (HTTP 402)."
                403 -> detail ?: "Access denied by OpenRouter (HTTP 403)."
                404 -> detail ?: "Model not found or endpoint unavailable on OpenRouter (HTTP 404)."
                429 -> detail ?: "Rate limited by OpenRouter (HTTP 429). Try again shortly."
                else -> detail ?: "OpenRouter request failed (HTTP $httpCode)."
            }
            return OpenRouterException(friendly, httpCode)
        }

        private fun isToolsUnsupportedError(httpCode: Int, message: String): Boolean {
            if (httpCode != 400 && httpCode != 404 && httpCode != 422) return false
            val low = message.lowercase()
            return ("tool" in low || "function" in low) &&
                ("support" in low || "not found" in low || "unavailable" in low || "no endpoints" in low || "invalid" in low)
        }
    }
}

internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, value, _ -> value.close() }
        }
    })
}
