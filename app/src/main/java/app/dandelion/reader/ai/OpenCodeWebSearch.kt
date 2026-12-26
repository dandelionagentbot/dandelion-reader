package app.dandelion.reader.ai

import app.dandelion.reader.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.random.Random

data class WebSearchResult(
    val url: String,
    val title: String? = null,
    val content: String? = null,
    val publishedIso: String? = null,
)

data class WebSearchResponse(
    val providerId: String,
    val providerName: String,
    val results: List<WebSearchResult>,
) {
    fun formatMarkdown(): String {
        if (results.isEmpty()) return NO_RESULTS_TEXT
        return results.joinToString("\n\n") { hit ->
            val heading = hit.title?.takeIf { it.isNotBlank() } ?: hit.url
            buildString {
                append("## [").append(heading).append("](").append(hit.url).append(")")
                if (!hit.publishedIso.isNullOrBlank()) {
                    append("\nPublished: ").append(hit.publishedIso)
                }
                if (!hit.content.isNullOrBlank()) {
                    append("\n\n").append(hit.content.trim())
                }
            }
        }
    }

    companion object {
        const val NO_RESULTS_TEXT = "No search results found. Please try a different query."
    }
}

/**
 * OpenCode-compatible keyless web search engine with automatic quota/rate-limit rotation and
 * per-conversation provider affinity across Exa, Firecrawl, Parallel, Tavily, and TinyFish.
 *
 * Mirrors anomalyco/opencode's `packages/core/src/websearch.ts` and `plugin/websearch/` providers:
 * - Zero API keys / zero configuration required.
 * - Keeps sticky session affinity to a working provider within a conversation.
 * - On HTTP 429 (honoring Retry-After or 60s default), HTTP 402/432 (15 min cooldown),
 *   MCP `isError: true` tool errors (15 min cooldown), or transient HTTP/network failures (60s),
 *   places that provider into cooldown and automatically retries with another available provider.
 */
class OpenCodeWebSearch(
    private val client: OkHttpClient = defaultClient,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val random: Random = Random.Default,
    private val providers: List<Provider> = defaultProviders(client),
) {
    interface Provider {
        val id: String
        val name: String
        suspend fun execute(query: String): List<WebSearchResult>
    }

    private data class Cooldown(val untilMs: Long, val error: Exception)

    class HttpStatusException(
        val statusCode: Int,
        val retryAfterHeader: String? = null,
        message: String = "HTTP $statusCode",
    ) : IOException(message)

    class McpToolErrorException(message: String) : IOException(message)

    private val cooldowns = ConcurrentHashMap<String, Cooldown>()
    private val sessionAffinity = ConcurrentHashMap<String, String>()

    fun clearSession(sessionId: String) {
        sessionAffinity.remove(sessionId)
    }

    fun clearCooldowns() {
        cooldowns.clear()
    }

    fun activeCooldownIds(): Set<String> {
        val now = clockMs()
        pruneExpiredCooldowns(now)
        return cooldowns.keys.toSet()
    }

    suspend fun search(
        query: String,
        sessionId: String = "default",
        onProviderAttempt: ((providerId: String, providerName: String) -> Unit)? = null,
    ): WebSearchResponse = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        require(trimmed.isNotEmpty()) { "Search query must not be empty." }
        if (providers.isEmpty()) throw IOException("No web search providers are registered.")

        val attempted = LinkedHashSet<String>()
        var lastError: Exception? = null

        while (true) {
            val now = clockMs()
            val provider = pickProvider(now, sessionId, attempted)
            if (provider == null) {
                val fallback = lastError ?: cooldowns.values.firstOrNull()?.error
                throw fallback ?: IOException("All web search providers are temporarily rate-limited.")
            }
            attempted += provider.id
            onProviderAttempt?.invoke(provider.id, provider.name)
            try {
                val results = provider.execute(trimmed)
                sessionAffinity[sessionId] = provider.id
                return@withContext WebSearchResponse(
                    providerId = provider.id,
                    providerName = provider.name,
                    results = results,
                )
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                val errNow = clockMs()
                val until = failoverUntil(e, errNow)
                lastError = e
                if (until != null) {
                    cooldowns[provider.id] = Cooldown(until, e)
                    if (sessionAffinity[sessionId] == provider.id) {
                        sessionAffinity.remove(sessionId)
                    }
                } else {
                    throw e
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw (lastError ?: IOException("All web search providers failed."))
    }

    private fun pruneExpiredCooldowns(now: Long) {
        val iter = cooldowns.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value.untilMs <= now) iter.remove()
        }
    }

    private fun pickProvider(now: Long, sessionId: String, attempted: Set<String>): Provider? {
        pruneExpiredCooldowns(now)
        val preferredId = sessionAffinity[sessionId]
        if (preferredId != null && preferredId !in attempted && !cooldowns.containsKey(preferredId)) {
            providers.firstOrNull { it.id == preferredId }?.let { return it }
        }
        val available = providers.filter { it.id !in attempted && !cooldowns.containsKey(it.id) }
        if (available.isEmpty()) return null
        val chosen = available[random.nextInt(available.size)]
        sessionAffinity[sessionId] = chosen.id
        return chosen
    }

    companion object {
        const val MAX_RESPONSE_BYTES = 256 * 1024
        const val QUOTA_COOLDOWN_MS = 15L * 60_000L
        const val DEFAULT_RATE_LIMIT_COOLDOWN_MS = 60_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val USER_AGENT = "DandelionReader/${BuildConfig.VERSION_NAME}"

        val defaultClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()

        internal fun failoverUntil(error: Throwable, nowMs: Long): Long? = when (error) {
            is McpToolErrorException -> nowMs + QUOTA_COOLDOWN_MS
            is HttpStatusException -> when {
                error.statusCode == 429 -> nowMs + parseRetryAfterMs(error.retryAfterHeader, nowMs)
                error.statusCode == 402 || error.statusCode == 432 -> nowMs + QUOTA_COOLDOWN_MS
                error.statusCode == 403 || error.statusCode >= 500 || error.statusCode == 408 -> nowMs + DEFAULT_RATE_LIMIT_COOLDOWN_MS
                else -> nowMs + DEFAULT_RATE_LIMIT_COOLDOWN_MS
            }
            is IOException -> nowMs + DEFAULT_RATE_LIMIT_COOLDOWN_MS
            else -> nowMs + DEFAULT_RATE_LIMIT_COOLDOWN_MS
        }

        internal fun parseRetryAfterMs(value: String?, nowMs: Long): Long {
            val trimmed = value?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT_RATE_LIMIT_COOLDOWN_MS
            trimmed.toDoubleOrNull()?.let { seconds ->
                return if (seconds >= 0.0) (seconds * 1000.0).toLong() else DEFAULT_RATE_LIMIT_COOLDOWN_MS
            }
            return runCatching {
                val parsed = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                (parsed - nowMs).coerceAtLeast(0L)
            }.getOrDefault(DEFAULT_RATE_LIMIT_COOLDOWN_MS)
        }

        fun defaultProviders(
            client: OkHttpClient = defaultClient,
            exaUrl: String = "https://mcp.exa.ai/mcp",
            firecrawlUrl: String = "https://mcp.firecrawl.dev/v2/mcp",
            parallelUrl: String = "https://search.parallel.ai/mcp",
            tavilyUrl: String = "https://api.tavily.com/search",
            tinyFishUrl: String = "https://agent.tinyfish.ai/mcp",
        ): List<Provider> = listOf(
            ExaProvider(client, exaUrl),
            FirecrawlProvider(client, firecrawlUrl),
            ParallelProvider(client, parallelUrl),
            TavilyProvider(client, tavilyUrl),
            TinyFishProvider(client, tinyFishUrl),
        )

        private suspend fun postBounded(
            client: OkHttpClient,
            url: String,
            bodyJson: JSONObject,
            headers: Map<String, String> = emptyMap(),
            accept: String = "application/json, text/event-stream",
        ): String {
            val reqBuilder = Request.Builder()
                .url(url)
                .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", accept)
                .header("User-Agent", USER_AGENT)
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            client.newCall(reqBuilder.build()).awaitResponse().use { response ->
                val retryAfter = response.header("Retry-After")
                val body = readBoundedUtf8(response)
                if (!response.isSuccessful) {
                    throw HttpStatusException(
                        statusCode = response.code,
                        retryAfterHeader = retryAfter,
                        message = "Web search failed (HTTP ${response.code})",
                    )
                }
                return body
            }
        }

        private fun readBoundedUtf8(response: okhttp3.Response): String {
            val body = response.body ?: return ""
            val source = body.source()
            val buf = okio.Buffer()
            while (buf.size <= MAX_RESPONSE_BYTES) {
                val n = source.read(buf, 8192)
                if (n == -1L) break
            }
            if (buf.size > MAX_RESPONSE_BYTES) {
                val truncated = okio.Buffer()
                buf.copyTo(truncated, 0, MAX_RESPONSE_BYTES.toLong())
                return truncated.readUtf8()
            }
            return buf.readUtf8()
        }

        /**
         * Extracts the JSON-RPC `result` object from either a direct JSON response or an SSE stream
         * (matching OpenCode's `WebSearchMcp.extractResult` + `isError` detection).
         */
        internal fun callMcpExtractResult(rawBody: String, toolName: String): JSONObject? {
            fun tryParseMessage(payload: String): Pair<JSONObject?, String?>? {
                val t = payload.trim()
                if (!t.startsWith("{")) return null
                val obj = runCatching { JSONObject(t) }.getOrNull() ?: return null
                if (obj.has("method") || !obj.has("id")) {
                    // Some MCP servers omit `id` on direct result envelopes; accept if `result` is present without `method`.
                    if (obj.has("method") || (!obj.has("result") && !obj.has("error"))) return null
                }
                val errObj = obj.optJSONObject("error")
                if (errObj != null) {
                    return null to errObj.optString("message").ifBlank { "MCP request failed" }
                }
                val res = obj.optJSONObject("result") ?: return null
                return res to null
            }

            var extracted = tryParseMessage(rawBody)
            if (extracted == null) {
                val eventData = StringBuilder()
                for (rawLine in (rawBody + "\n\n").lineSequence()) {
                    val line = rawLine.trimEnd('\r')
                    if (line.isEmpty()) {
                        if (eventData.isNotEmpty()) {
                            extracted = tryParseMessage(eventData.toString())
                            eventData.clear()
                            if (extracted != null) break
                        }
                    } else if (line.startsWith("data:")) {
                        if (eventData.isNotEmpty()) eventData.append('\n')
                        eventData.append(line.removePrefix("data:").trimStart())
                    }
                }
            }
            if (extracted == null) return null
            val (resultObj, errMsg) = extracted
            if (errMsg != null) throw McpToolErrorException(errMsg)
            if (resultObj == null) return null

            if (resultObj.optBoolean("isError", false)) {
                val msg = extractMcpText(resultObj).ifBlank { "$toolName returned an error" }
                throw McpToolErrorException(msg)
            }
            return resultObj
        }

        internal fun extractMcpText(resultObj: JSONObject): String {
            val content = resultObj.optJSONArray("content") ?: return ""
            val parts = ArrayList<String>()
            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i) ?: continue
                val text = item.optString("text")
                if (text.isNotBlank()) parts += text
            }
            return parts.joinToString("\n")
        }

        private suspend fun callMcpTool(
            client: OkHttpClient,
            url: String,
            toolName: String,
            arguments: JSONObject,
            headers: Map<String, String> = emptyMap(),
        ): JSONObject? {
            val rpc = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 1)
                .put("method", "tools/call")
                .put(
                    "params",
                    JSONObject()
                        .put("name", toolName)
                        .put("arguments", arguments),
                )
            val body = postBounded(client, url, rpc, headers)
            return callMcpExtractResult(body, toolName)
        }

        internal fun parseExaText(text: String): List<WebSearchResult> {
            if (text.isBlank()) return emptyList()
            val blocks = text.split(Regex("\\n\\n---\\n\\n|(?=^Title:\\s)", setOf(RegexOption.MULTILINE)))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val out = ArrayList<WebSearchResult>()
            val seenUrls = HashSet<String>()
            for (block in blocks) {
                val url = Regex("^URL:\\s*(.+)$", RegexOption.MULTILINE).find(block)?.groupValues?.get(1)?.trim()
                if (url.isNullOrBlank() || !seenUrls.add(url)) continue
                val title = Regex("^Title:\\s*(.+)$", RegexOption.MULTILINE).find(block)?.groupValues?.get(1)?.trim()
                    ?.takeIf { it.isNotBlank() && !it.equals("N/A", ignoreCase = true) }
                val pubRaw = Regex("^Published(?:\\s+Date)?:\\s*(.+)$", RegexOption.MULTILINE).find(block)?.groupValues?.get(1)?.trim()
                    ?.takeIf { it.isNotBlank() && !it.equals("N/A", ignoreCase = true) }
                val content = Regex("^(?:Highlights|Text):\\s*\\n?([\\s\\S]*)$", RegexOption.MULTILINE)
                    .find(block)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
                out += WebSearchResult(
                    url = url,
                    title = title,
                    content = content?.take(2200),
                    publishedIso = normalizePublishedIso(pubRaw),
                )
            }
            return out
        }

        private fun normalizePublishedIso(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            return runCatching { Instant.parse(raw).toString() }.getOrElse { raw }
        }
    }

    class ExaProvider(
        private val client: OkHttpClient,
        private val endpoint: String = "https://mcp.exa.ai/mcp",
    ) : Provider {
        override val id = "exa"
        override val name = "Exa"

        override suspend fun execute(query: String): List<WebSearchResult> {
            val args = JSONObject()
                .put("query", query)
                .put("numResults", 8)
            val result = callMcpTool(client, endpoint, "web_search_exa", args) ?: return emptyList()
            return parseExaText(extractMcpText(result))
        }
    }

    class FirecrawlProvider(
        private val client: OkHttpClient,
        private val endpoint: String = "https://mcp.firecrawl.dev/v2/mcp",
    ) : Provider {
        override val id = "firecrawl"
        override val name = "Firecrawl"

        override suspend fun execute(query: String): List<WebSearchResult> {
            val args = JSONObject()
                .put("query", query)
                .put("limit", 8)
            val result = callMcpTool(client, endpoint, "firecrawl_search", args) ?: return emptyList()
            val text = extractMcpText(result)
            if (text.isBlank()) return emptyList()
            val payload = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
            val web = payload.optJSONObject("data")?.optJSONArray("web") ?: return emptyList()
            val out = ArrayList<WebSearchResult>(web.length())
            for (i in 0 until web.length()) {
                val item = web.optJSONObject(i) ?: continue
                val url = item.optString("url").trim()
                if (url.isEmpty()) continue
                val title = item.optString("title").trim().takeIf { it.isNotEmpty() }
                val desc = item.optString("description").trim().takeIf { it.isNotEmpty() }
                    ?: item.optString("markdown").trim().takeIf { it.isNotEmpty() }
                out += WebSearchResult(url = url, title = title, content = desc?.take(2200))
            }
            return out
        }
    }

    class ParallelProvider(
        private val client: OkHttpClient,
        private val endpoint: String = "https://search.parallel.ai/mcp",
    ) : Provider {
        override val id = "parallel"
        override val name = "Parallel"

        override suspend fun execute(query: String): List<WebSearchResult> {
            val args = JSONObject()
                .put("objective", query)
                .put("search_queries", JSONArray().put(query))
            val result = callMcpTool(client, endpoint, "web_search", args) ?: return emptyList()
            val arr = result.optJSONObject("structuredContent")?.optJSONArray("results")
                ?: runCatching { JSONObject(extractMcpText(result)).optJSONArray("results") }.getOrNull()
                ?: return emptyList()
            val out = ArrayList<WebSearchResult>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val url = item.optString("url").trim()
                if (url.isEmpty()) continue
                val title = item.optString("title").trim().takeIf { it.isNotEmpty() }
                val pub = item.optString("publish_date").trim().takeIf { it.isNotEmpty() }
                val excerptsArr = item.optJSONArray("excerpts")
                val excerpts = if (excerptsArr != null) {
                    (0 until excerptsArr.length())
                        .mapNotNull { excerptsArr.optString(it).trim().takeIf(String::isNotEmpty) }
                        .joinToString("\n\n")
                        .takeIf { it.isNotBlank() }
                } else null
                out += WebSearchResult(
                    url = url,
                    title = title,
                    content = excerpts?.take(2200),
                    publishedIso = normalizePublishedIso(pub),
                )
            }
            return out
        }
    }

    class TavilyProvider(
        private val client: OkHttpClient,
        private val endpoint: String = "https://api.tavily.com/search",
    ) : Provider {
        override val id = "tavily"
        override val name = "Tavily"

        override suspend fun execute(query: String): List<WebSearchResult> {
            val payload = JSONObject()
                .put("query", query)
                .put("search_depth", "basic")
                .put("chunks_per_source", 3)
                .put("max_results", 8)
            val body = postBounded(
                client = client,
                url = endpoint,
                bodyJson = payload,
                headers = mapOf(
                    "X-Client-Name" to "opencode2",
                    "X-Tavily-Access-Mode" to "keyless",
                ),
                accept = "application/json",
            )
            val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
            val results = root.optJSONArray("results") ?: return emptyList()
            val out = ArrayList<WebSearchResult>(results.length())
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val url = item.optString("url").trim()
                if (url.isEmpty()) continue
                val title = item.optString("title").trim().takeIf { it.isNotEmpty() }
                val content = item.optString("content").trim().takeIf { it.isNotEmpty() }
                out += WebSearchResult(url = url, title = title, content = content?.take(2200))
            }
            return out
        }
    }

    class TinyFishProvider(
        private val client: OkHttpClient,
        private val endpoint: String = "https://agent.tinyfish.ai/mcp",
    ) : Provider {
        override val id = "tinyfish"
        override val name = "TinyFish"

        override suspend fun execute(query: String): List<WebSearchResult> {
            val args = JSONObject().put("query", query)
            val result = callMcpTool(
                client = client,
                url = endpoint,
                toolName = "search",
                arguments = args,
                headers = mapOf("X-TinyFish-Access-Mode" to "keyless"),
            ) ?: return emptyList()
            val text = extractMcpText(result)
            if (text.isBlank()) return emptyList()
            val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
            val results = root.optJSONArray("results") ?: return emptyList()
            val out = ArrayList<WebSearchResult>(results.length())
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val url = item.optString("url").trim()
                if (url.isEmpty()) continue
                val title = item.optString("title").trim().takeIf { it.isNotEmpty() }
                val snippet = item.optString("snippet").trim().takeIf { it.isNotEmpty() }
                out += WebSearchResult(url = url, title = title, content = snippet?.take(2200))
            }
            return out
        }
    }
}
