package app.dandelion.reader.network

import app.dandelion.reader.BuildConfig
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ShelfmarkHttpException(val statusCode: Int, message: String) : CatalogException(message)

data class ShelfmarkSortOption(
    val label: String,
    val value: String,
)

data class ShelfmarkConfig(
    val releaseVersion: String = "",
    val searchMode: String = "universal",
    val defaultReleaseSource: String = "",
    val defaultLanguages: List<String> = emptyList(),
    val supportedFormats: List<String> = emptyList(),
    val sortOptions: List<ShelfmarkSortOption> = defaultSortOptions,
    val releaseSearchTimeoutSeconds: Double = 90.0,
) {
    companion object {
        val defaultSortOptions = listOf(
            ShelfmarkSortOption("Most relevant", "relevance"),
            ShelfmarkSortOption("Most popular", "popularity"),
            ShelfmarkSortOption("Highest rated", "rating"),
            ShelfmarkSortOption("Newest", "newest"),
        )
    }
}

data class ShelfmarkReleaseSource(
    val name: String,
    val displayName: String,
    val enabled: Boolean,
    val supportedContentTypes: List<String> = emptyList(),
    val browseResultsAreReleases: Boolean = false,
    val canBeDefault: Boolean = false,
) {
    val supportsEbooks: Boolean
        get() = supportedContentTypes.isEmpty() || supportedContentTypes.any { it.equals("ebook", ignoreCase = true) }
}

data class ShelfmarkDisplayField(
    val icon: String = "",
    val label: String,
    val value: String,
)

data class ShelfmarkBook(
    val provider: String,
    val providerDisplayName: String,
    val providerId: String,
    val title: String,
    val subtitle: String? = null,
    val authors: List<String> = emptyList(),
    val coverUrl: String? = null,
    val description: String? = null,
    val publishYear: Int? = null,
    val publisher: String? = null,
    val seriesName: String? = null,
    val seriesPosition: Double? = null,
    val seriesCount: Int? = null,
    val genres: List<String> = emptyList(),
    val isbn10: String? = null,
    val isbn13: String? = null,
    val displayFields: List<ShelfmarkDisplayField> = emptyList(),
    val sourceUrl: String? = null,
) {
    val stableKey: String get() = "$provider:$providerId"
    val authorText: String get() = authors.filter { it.isNotBlank() }.joinToString(", ")
    val seriesLabel: String?
        get() {
            val name = seriesName?.takeIf { it.isNotBlank() } ?: return null
            val pos = seriesPosition ?: return name
            val posText = if (pos % 1.0 == 0.0) pos.toInt().toString() else pos.toString()
            val countSuffix = seriesCount?.takeIf { it > 0 }?.let { " of $it" }.orEmpty()
            return "$name · #$posText$countSuffix"
        }
    val ratingLabel: String?
        get() = displayFields
            .firstOrNull { it.label.equals("Rating", ignoreCase = true) || it.icon == "star" }
            ?.value
            ?.takeIf { raw ->
                val score = raw.substringBefore(" ").toDoubleOrNull()
                score == null || score > 0.0
            }
}

data class ShelfmarkSearchPage(
    val books: List<ShelfmarkBook>,
    val page: Int,
    val hasMore: Boolean,
    val totalFound: Int,
    val provider: String,
    val query: String,
)

data class ShelfmarkRelease(
    val source: String,
    val sourceId: String,
    val title: String,
    val format: String? = null,
    val displayFormat: String = "",
    val size: String? = null,
    val sizeBytes: Long? = null,
    val language: String? = null,
    val protocol: String? = null,
    val indexer: String? = null,
    val seeders: Int? = null,
    val peers: String? = null,
    val downloadUrl: String? = null,
    val infoUrl: String? = null,
    val contentType: String = "ebook",
    val availability: String? = null,
    val hasFreeSlot: Boolean? = null,
    val queueLength: Int? = null,
    val freeleech: Boolean = false,
    val fileCount: Int? = null,
    val extraJson: String = "{}",
) {
    val isPdf: Boolean get() = displayFormat.equals("pdf", ignoreCase = true)
    val providerLabel: String get() = indexer?.takeIf { it.isNotBlank() } ?: source
}

data class ShelfmarkReleasesResult(
    val sourceName: String,
    val releases: List<ShelfmarkRelease>,
    val sourcesSearched: List<String> = emptyList(),
)

enum class ShelfmarkQueueBucket(val apiKey: String, val label: String) {
    QUEUED("queued", "Queued"),
    RESOLVING("resolving", "Resolving"),
    LOCATING("locating", "Locating"),
    DOWNLOADING("downloading", "Downloading"),
    COMPLETE("complete", "Complete"),
    ERROR("error", "Failed"),
    CANCELLED("cancelled", "Cancelled");

    val isActive: Boolean get() = this == QUEUED || this == RESOLVING || this == LOCATING || this == DOWNLOADING
    val isError: Boolean get() = this == ERROR
    val isTerminal: Boolean get() = this == COMPLETE || this == ERROR || this == CANCELLED
}

data class ShelfmarkDownloadItem(
    val id: String,
    val bucket: ShelfmarkQueueBucket,
    val title: String,
    val author: String = "",
    val format: String? = null,
    val size: String? = null,
    val previewUrl: String? = null,
    val progress: Float? = null,
    val statusMessage: String? = null,
    val addedTime: Double? = null,
    val finishedAt: Double? = null,
    val source: String? = null,
    val sourceDisplayName: String? = null,
    val provider: String? = null,
    val providerId: String? = null,
    val retryAvailable: Boolean = false,
    val indexer: String? = null,
) {
    val sourceLabel: String
        get() = listOfNotNull(
            sourceDisplayName?.takeIf { it.isNotBlank() } ?: source?.takeIf { it.isNotBlank() },
            indexer?.takeIf { it.isNotBlank() },
        ).distinct().joinToString(" · ")
}

data class ShelfmarkStatusSnapshot(
    val items: List<ShelfmarkDownloadItem> = emptyList(),
) {
    val active: List<ShelfmarkDownloadItem> get() = items.filter { it.bucket.isActive }
    val errors: List<ShelfmarkDownloadItem> get() = items.filter { it.bucket == ShelfmarkQueueBucket.ERROR }
    val completed: List<ShelfmarkDownloadItem> get() = items.filter { it.bucket == ShelfmarkQueueBucket.COMPLETE }
    val cancelled: List<ShelfmarkDownloadItem> get() = items.filter { it.bucket == ShelfmarkQueueBucket.CANCELLED }
    val byId: Map<String, ShelfmarkDownloadItem> by lazy { items.associateBy { it.id } }
    val activeCount: Int get() = active.size
    val errorCount: Int get() = errors.size
    val isEmpty: Boolean get() = items.isEmpty()
}

/**
 * Origin-isolated HTTP client for Shelfmark's JSON API and cover endpoints.
 * Sends `X-Api-Key` only to the exact configured Shelfmark origin, never following cross-origin redirects.
 */
class ShelfmarkClient(
    val connection: ShelfmarkConnection,
    private val client: OkHttpClient = defaultClient,
    private val probeClient: OkHttpClient = quickClient,
) {
    fun checkedUrl(value: String): HttpUrl {
        val resolved = connection.resolvePath(value)
        val url = resolved.toHttpUrlOrNull() ?: throw CatalogException("Shelfmark returned an invalid URL.")
        if (url.username.isNotEmpty() || url.password.isNotEmpty() ||
            !ServerAddress.sameOrigin(connection.url, url) || (!url.isHttps && !connection.allowHttp)
        ) {
            throw CatalogException("Shelfmark linked to an untrusted address. Check your server URL.")
        }
        return url
    }

    suspend fun testConnection(): Pair<ShelfmarkConfig, List<ShelfmarkReleaseSource>> {
        // /api/status enforces API key auth when SHELFMARK_API_KEY is configured.
        getJson("/api/status", useProbe = true)
        val config = getConfig(useProbe = true)
        val sources = getReleaseSources(useProbe = true)
        return config to sources
    }

    suspend fun getConfig(useProbe: Boolean = false): ShelfmarkConfig {
        val json = getJsonObject("/api/config", useProbe = useProbe)
        return parseConfig(json)
    }

    suspend fun getReleaseSources(useProbe: Boolean = false): List<ShelfmarkReleaseSource> {
        val raw = getJson("/api/release-sources", useProbe = useProbe)
        val arr = try {
            JSONArray(raw)
        } catch (e: JSONException) {
            throw CatalogException("Shelfmark returned an unreadable response. Check your server URL.", e)
        }
        return parseReleaseSources(arr)
    }

    suspend fun searchBooks(
        query: String,
        page: Int = 1,
        limit: Int = 24,
        sort: String = "relevance",
        directMode: Boolean = false,
        source: String? = null,
    ): ShelfmarkSearchPage {
        if (directMode) {
            val builder = checkedUrl("/api/search").newBuilder()
                .addQueryParameter("query", query.trim())
                .addQueryParameter("content_type", "ebook")
            if (!source.isNullOrBlank()) builder.addQueryParameter("source", source)
            val raw = getJson(builder.build().toString())
            val trimmed = raw.trim()
            return if (trimmed.startsWith("[")) {
                val arr = try {
                    JSONArray(trimmed)
                } catch (e: JSONException) {
                    throw CatalogException("Shelfmark returned an unreadable search response.", e)
                }
                parseDirectSearchArray(arr, fallbackQuery = query, fallbackPage = page, fallbackSource = source.orEmpty())
            } else {
                val json = try {
                    JSONObject(trimmed)
                } catch (e: JSONException) {
                    throw CatalogException("Shelfmark returned an unreadable search response.", e)
                }
                if (json.has("books")) {
                    parseSearchPage(json, fallbackQuery = query, fallbackPage = page)
                } else {
                    val arr = json.optJSONArray("results") ?: json.optJSONArray("releases") ?: JSONArray()
                    parseDirectSearchArray(arr, fallbackQuery = query, fallbackPage = page, fallbackSource = source.orEmpty())
                }
            }
        }
        val url = checkedUrl("/api/metadata/search").newBuilder()
            .addQueryParameter("query", query.trim())
            .addQueryParameter("limit", limit.coerceIn(1, 50).toString())
            .addQueryParameter("page", page.coerceAtLeast(1).toString())
            .addQueryParameter("sort", sort.ifBlank { "relevance" })
            .addQueryParameter("content_type", "ebook")
            .build()
        val json = getJsonObject(url.toString())
        return parseSearchPage(json, fallbackQuery = query, fallbackPage = page)
    }

    suspend fun getReleases(
        book: ShelfmarkBook,
        source: String? = null,
        expandSearch: Boolean = false,
        languages: List<String> = emptyList(),
    ): ShelfmarkReleasesResult {
        val builder = checkedUrl("/api/releases").newBuilder()
            .addQueryParameter("provider", book.provider)
            .addQueryParameter("book_id", book.providerId)
            .addQueryParameter("content_type", "ebook")
        if (!source.isNullOrBlank()) builder.addQueryParameter("source", source)
        if (book.title.isNotBlank()) builder.addQueryParameter("title", book.title)
        if (book.authorText.isNotBlank()) builder.addQueryParameter("author", book.authorText)
        if (expandSearch) builder.addQueryParameter("expand_search", "true")
        if (languages.isNotEmpty()) builder.addQueryParameter("languages", languages.joinToString(","))
        val json = getJsonObject(builder.build().toString())
        return parseReleases(json, fallbackSource = source.orEmpty())
    }

    suspend fun queueDownload(book: ShelfmarkBook, release: ShelfmarkRelease) {
        val payload = buildDownloadPayload(book, release)
        postJson("/api/releases/download", payload)
    }

    suspend fun getStatus(): ShelfmarkStatusSnapshot {
        return try {
            val json = getJsonObject("/api/activity/snapshot", useProbe = true)
            parseActivitySnapshot(json)
        } catch (e: ShelfmarkHttpException) {
            if (e.statusCode == 404) {
                val json = getJsonObject("/api/status", useProbe = true)
                parseStatus(json)
            } else {
                throw e
            }
        }
    }

    suspend fun cancelDownload(downloadId: String) {
        val encoded = URLEncoder.encode(downloadId, "UTF-8").replace("+", "%20")
        requestText("DELETE", "/api/download/$encoded/cancel", body = null, useProbe = true)
    }

    suspend fun retryDownload(downloadId: String) {
        val encoded = URLEncoder.encode(downloadId, "UTF-8").replace("+", "%20")
        postJson("/api/download/$encoded/retry", JSONObject(), useProbe = true)
    }

    suspend fun dismissActivity(downloadId: String) {
        val key = if (downloadId.startsWith("download:")) downloadId else "download:$downloadId"
        val payload = JSONObject()
            .put("item_type", "download")
            .put("item_key", key)
        postJson("/api/activity/dismiss", payload, useProbe = true)
    }

    suspend fun fetchCoverBytes(coverUrl: String, maxBytes: Long = 5L * 1024 * 1024): ByteArray? = withContext(Dispatchers.IO) {
        val resolved = connection.resolvePath(coverUrl)
        var url = resolved.toHttpUrlOrNull() ?: return@withContext null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return@withContext null
        if (!url.isHttps && !(ServerAddress.sameOrigin(connection.url, url) && connection.allowHttp)) {
            return@withContext null
        }
        repeat(5) {
            val sameOrigin = ServerAddress.sameOrigin(connection.url, url)
            val request = buildRequest(url, method = "GET", accept = "image/*", includeApiKey = sameOrigin)
            val call = probeClient.newCall(request)
            val response = call.await()
            if (response.code in listOf(301, 302, 303, 307, 308)) {
                val next = response.header("Location")?.let(url::resolve)
                response.close()
                if (next == null || next.username.isNotEmpty() || next.password.isNotEmpty()) return@withContext null
                if (!next.isHttps && !(ServerAddress.sameOrigin(connection.url, next) && connection.allowHttp)) {
                    return@withContext null
                }
                url = next
            } else {
                return@withContext readBytesCancellable(response, call, maxBytes)
            }
        }
        null
    }

    private suspend fun getJsonObject(pathOrUrl: String, useProbe: Boolean = false): JSONObject {
        val raw = getJson(pathOrUrl, useProbe = useProbe)
        return try {
            JSONObject(raw)
        } catch (e: JSONException) {
            throw CatalogException("Shelfmark returned an unreadable response. Check your server URL or proxy.", e)
        }
    }

    private suspend fun getJson(pathOrUrl: String, useProbe: Boolean = false): String =
        requestText("GET", pathOrUrl, body = null, useProbe = useProbe)

    private suspend fun postJson(pathOrUrl: String, payload: JSONObject, useProbe: Boolean = false): String =
        requestText("POST", pathOrUrl, body = payload.toString(), useProbe = useProbe)

    private suspend fun requestText(
        method: String,
        pathOrUrl: String,
        body: String?,
        useProbe: Boolean,
        maxBytes: Long = MAX_JSON_BYTES,
    ): String = withContext(Dispatchers.IO) {
        var url = checkedUrl(pathOrUrl)
        val http = if (useProbe) probeClient else client
        repeat(5) {
            val request = buildRequest(url, method = method, body = body, accept = "application/json", includeApiKey = true)
            val call = http.newCall(request)
            val response = call.await()
            if (response.code in listOf(301, 302, 303, 307, 308)) {
                val next = response.header("Location")?.let(url::resolve)
                response.close()
                url = checkedUrl(next?.toString() ?: throw CatalogException("Shelfmark returned an invalid redirect."))
            } else {
                val code = response.code
                val text = readTextCancellable(response, call, maxBytes)
                if (code == 401 || code == 403) {
                    throw AuthenticationException()
                }
                if (code !in 200..299) {
                    val serverError = extractServerError(text)
                    throw ShelfmarkHttpException(code, serverError ?: "Shelfmark returned HTTP $code.")
                }
                return@withContext text
            }
        }
        throw CatalogException("Shelfmark redirected too many times.")
    }

    private suspend fun readTextCancellable(response: Response, call: Call, maxBytes: Long): String = coroutineScope {
        val cancellation = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            response.use { resp ->
                val body = resp.body ?: return@use ""
                if (body.contentLength() > maxBytes) throw CatalogException("Shelfmark response is too large.")
                val source = body.source()
                val buffer = okio.Buffer()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = source.read(buffer, 8192)
                    if (read == -1L) break
                    if (buffer.size > maxBytes) throw CatalogException("Shelfmark response is too large.")
                }
                buffer.readString(body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            cancellation.cancel()
        }
    }

    private suspend fun readBytesCancellable(response: Response, call: Call, maxBytes: Long): ByteArray? = coroutineScope {
        val cancellation = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            response.use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                if (body.contentLength() > maxBytes) return@use null
                val source = body.source()
                val buffer = okio.Buffer()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = source.read(buffer, 8192)
                    if (read == -1L) break
                    if (buffer.size > maxBytes) return@use null
                }
                buffer.readByteArray()
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            cancellation.cancel()
        }
    }

    private fun buildRequest(
        url: HttpUrl,
        method: String,
        body: String? = null,
        accept: String = "application/json",
        includeApiKey: Boolean = true,
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", accept)
            .header("User-Agent", "DandelionReader/${BuildConfig.VERSION_NAME}")
        if (includeApiKey && connection.apiKey.isNotBlank()) {
            builder.header("X-Api-Key", connection.apiKey)
        }
        when (method) {
            "POST" -> builder.post((body ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            "DELETE" -> if (body != null) builder.delete(body.toRequestBody(JSON_MEDIA_TYPE)) else builder.delete()
            else -> builder.get()
        }
        return builder.build()
    }

    companion object {
        private const val MAX_JSON_BYTES = 12L * 1024 * 1024
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val FORMAT_TOKEN_REGEX = Regex("""\b(pdf|epub|mobi|azw3|fb2|djvu|cbz|cbr)\b""", RegexOption.IGNORE_CASE)

        val defaultClient: OkHttpClient = TrustedHttp.baseClient.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        val quickClient: OkHttpClient = TrustedHttp.baseClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        internal fun extractServerError(body: String): String? {
            if (body.isBlank()) return null
            return runCatching {
                val obj = JSONObject(body)
                obj.optNullableString("error") ?: obj.optNullableString("message")
            }.getOrNull()
        }

        internal fun parseConfig(json: JSONObject): ShelfmarkConfig {
            val languages = json.optStringList("default_language")
            val formats = json.optStringList("supported_formats")
            val sortArr = json.optJSONArray("metadata_sort_options")
            val sorts = if (sortArr != null && sortArr.length() > 0) {
                buildList {
                    for (i in 0 until sortArr.length()) {
                        val obj = sortArr.optJSONObject(i) ?: continue
                        val label = obj.optNullableString("label") ?: continue
                        val value = obj.optNullableString("value") ?: continue
                        add(ShelfmarkSortOption(label = label, value = value))
                    }
                }.ifEmpty { ShelfmarkConfig.defaultSortOptions }
            } else {
                ShelfmarkConfig.defaultSortOptions
            }
            return ShelfmarkConfig(
                releaseVersion = json.optNullableString("release_version").orEmpty(),
                searchMode = json.optNullableString("search_mode") ?: "universal",
                defaultReleaseSource = json.optNullableString("default_release_source").orEmpty(),
                defaultLanguages = languages,
                supportedFormats = formats,
                sortOptions = sorts,
                releaseSearchTimeoutSeconds = json.optDouble("release_search_timeout", 90.0).takeIf { !it.isNaN() && it > 0 } ?: 90.0,
            )
        }

        internal fun parseReleaseSources(arr: JSONArray): List<ShelfmarkReleaseSource> = buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optNullableString("name") ?: continue
                add(
                    ShelfmarkReleaseSource(
                        name = name,
                        displayName = obj.optNullableString("display_name") ?: name,
                        enabled = obj.optBoolean("enabled", false),
                        supportedContentTypes = obj.optStringList("supported_content_types"),
                        browseResultsAreReleases = obj.optBoolean("browse_results_are_releases", false),
                        canBeDefault = obj.optBoolean("can_be_default", false),
                    ),
                )
            }
        }

        internal fun parseSearchPage(
            json: JSONObject,
            fallbackQuery: String,
            fallbackPage: Int,
        ): ShelfmarkSearchPage {
            val arr = json.optJSONArray("books") ?: JSONArray()
            val books = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val title = obj.optNullableString("title") ?: continue
                    val provider = obj.optNullableString("provider") ?: json.optNullableString("provider") ?: "hardcover"
                    val providerId = obj.optNullableString("provider_id") ?: obj.optNullableString("id") ?: continue
                    val displayArr = obj.optJSONArray("display_fields")
                    val displayFields = buildList {
                        if (displayArr != null) {
                            for (j in 0 until displayArr.length()) {
                                val f = displayArr.optJSONObject(j) ?: continue
                                val label = f.optNullableString("label") ?: continue
                                val value = f.optNullableString("value") ?: continue
                                add(
                                    ShelfmarkDisplayField(
                                        icon = f.optNullableString("icon").orEmpty(),
                                        label = label,
                                        value = value,
                                    ),
                                )
                            }
                        }
                    }
                    val authors = obj.optStringList("authors").ifEmpty {
                        listOfNotNull(obj.optNullableString("author"))
                    }
                    val seriesPos = if (obj.isNull("series_position")) null else obj.optDouble("series_position").takeIf { !it.isNaN() }
                    val seriesCount = if (obj.isNull("series_count")) null else obj.optInt("series_count").takeIf { it > 0 }
                    val publishYear = if (obj.isNull("publish_year")) null else obj.optInt("publish_year").takeIf { it > 0 }
                    add(
                        ShelfmarkBook(
                            provider = provider,
                            providerDisplayName = obj.optNullableString("provider_display_name") ?: provider.replaceFirstChar { it.uppercase(Locale.ROOT) },
                            providerId = providerId,
                            title = title,
                            subtitle = obj.optNullableString("subtitle"),
                            authors = authors,
                            coverUrl = obj.optNullableString("cover_url") ?: obj.optNullableString("preview"),
                            description = obj.optNullableString("description"),
                            publishYear = publishYear,
                            publisher = obj.optNullableString("publisher"),
                            seriesName = obj.optNullableString("series_name"),
                            seriesPosition = seriesPos,
                            seriesCount = seriesCount,
                            genres = obj.optStringList("genres"),
                            isbn10 = obj.optNullableString("isbn_10"),
                            isbn13 = obj.optNullableString("isbn_13"),
                            displayFields = displayFields,
                            sourceUrl = obj.optNullableString("source_url"),
                        ),
                    )
                }
            }
            return ShelfmarkSearchPage(
                books = books,
                page = json.optInt("page", fallbackPage),
                hasMore = json.optBoolean("has_more", false),
                totalFound = json.optInt("total_found", books.size),
                provider = json.optNullableString("provider").orEmpty(),
                query = json.optNullableString("query") ?: fallbackQuery,
            )
        }

        internal fun parseReleases(json: JSONObject, fallbackSource: String): ShelfmarkReleasesResult {
            val arr = json.optJSONArray("releases") ?: JSONArray()
            val releases = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val sourceId = obj.optNullableString("source_id") ?: continue
                    val title = obj.optNullableString("title") ?: continue
                    val source = obj.optNullableString("source") ?: fallbackSource
                    val format = obj.optNullableString("format")
                    val extra = obj.optJSONObject("extra")
                    val displayFormat = resolveDisplayFormat(format, extra, title)
                    val seeders = if (obj.isNull("seeders")) null else obj.optInt("seeders")
                    val sizeBytes = if (obj.isNull("size_bytes")) null else obj.optLong("size_bytes").takeIf { it >= 0L }
                    val availability = extra?.optNullableString("availability")
                    val hasFreeSlot = if (extra != null && extra.has("has_free_upload_slot") && !extra.isNull("has_free_upload_slot")) {
                        extra.optBoolean("has_free_upload_slot")
                    } else {
                        null
                    }
                    val queueLength = if (extra != null && extra.has("queue_length") && !extra.isNull("queue_length")) {
                        extra.optInt("queue_length")
                    } else {
                        null
                    }
                    val fileCount = when {
                        extra != null && extra.has("file_count") && !extra.isNull("file_count") -> extra.optInt("file_count").takeIf { it > 0 }
                        extra != null && extra.has("files") && !extra.isNull("files") -> {
                            val rawFiles = extra.opt("files")
                            when (rawFiles) {
                                is Number -> rawFiles.toInt().takeIf { it > 0 }
                                is JSONArray -> rawFiles.length().takeIf { it > 0 }
                                else -> null
                            }
                        }
                        else -> null
                    }
                    val freeleech = extra?.optBoolean("freeleech", false) == true
                    add(
                        ShelfmarkRelease(
                            source = source,
                            sourceId = sourceId,
                            title = title,
                            format = format,
                            displayFormat = displayFormat,
                            size = obj.optNullableString("size"),
                            sizeBytes = sizeBytes,
                            language = obj.optNullableString("language"),
                            protocol = obj.optNullableString("protocol"),
                            indexer = obj.optNullableString("indexer") ?: extra?.optNullableString("username"),
                            seeders = seeders,
                            peers = obj.optNullableString("peers"),
                            downloadUrl = obj.optNullableString("download_url"),
                            infoUrl = obj.optNullableString("info_url"),
                            contentType = obj.optNullableString("content_type") ?: "ebook",
                            availability = availability,
                            hasFreeSlot = hasFreeSlot,
                            queueLength = queueLength,
                            freeleech = freeleech,
                            fileCount = fileCount,
                            extraJson = extra?.toString() ?: "{}",
                        ),
                    )
                }
            }
            return ShelfmarkReleasesResult(
                sourceName = fallbackSource,
                releases = releases,
                sourcesSearched = json.optStringList("sources_searched"),
            )
        }

        internal fun resolveDisplayFormat(format: String?, extra: JSONObject?, title: String): String {
            format?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.uppercase(Locale.ROOT) }
            if (extra != null) {
                extra.optNullableString("formats_display")?.let { display ->
                    val token = FORMAT_TOKEN_REGEX.find(display)?.groupValues?.getOrNull(1)
                    return (token ?: display).uppercase(Locale.ROOT)
                }
                val formats = extra.opt("formats")
                when (formats) {
                    is JSONArray -> {
                        for (i in 0 until formats.length()) {
                            val f = formats.optString(i).trim()
                            if (f.isNotEmpty() && !f.equals("null", ignoreCase = true)) {
                                return f.uppercase(Locale.ROOT)
                            }
                        }
                    }
                    is String -> formats.trim().takeIf { it.isNotEmpty() }?.let { return it.uppercase(Locale.ROOT) }
                }
            }
            val fromTitle = FORMAT_TOKEN_REGEX.find(title)?.groupValues?.getOrNull(1)
            return fromTitle?.uppercase(Locale.ROOT).orEmpty()
        }

        internal fun parseDirectSearchArray(
            arr: JSONArray,
            fallbackQuery: String,
            fallbackPage: Int,
            fallbackSource: String,
        ): ShelfmarkSearchPage {
            val books = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val title = obj.optNullableString("title") ?: continue
                    val id = obj.optNullableString("id") ?: obj.optNullableString("source_id") ?: continue
                    val source = obj.optNullableString("source") ?: fallbackSource.ifBlank { "direct" }
                    val authors = obj.optStringList("authors").ifEmpty {
                        listOfNotNull(obj.optNullableString("author"))
                    }
                    val format = obj.optNullableString("format")?.uppercase(Locale.ROOT)
                    val size = obj.optNullableString("size")
                    val fields = buildList {
                        if (!format.isNullOrBlank()) add(ShelfmarkDisplayField(label = "Format", value = format))
                        if (!size.isNullOrBlank()) add(ShelfmarkDisplayField(label = "Size", value = size))
                    }
                    add(
                        ShelfmarkBook(
                            provider = source,
                            providerDisplayName = source.replaceFirstChar { it.uppercase(Locale.ROOT) },
                            providerId = id,
                            title = title,
                            authors = authors,
                            coverUrl = obj.optNullableString("preview") ?: obj.optNullableString("cover_url"),
                            publishYear = obj.optString("year").toIntOrNull(),
                            publisher = obj.optNullableString("publisher"),
                            displayFields = fields,
                        ),
                    )
                }
            }
            return ShelfmarkSearchPage(
                books = books,
                page = fallbackPage,
                hasMore = false,
                totalFound = books.size,
                provider = fallbackSource.ifBlank { "direct" },
                query = fallbackQuery,
            )
        }

        internal fun buildDownloadPayload(book: ShelfmarkBook, release: ShelfmarkRelease): JSONObject {
            val extra = runCatching { JSONObject(release.extraJson) }.getOrElse { JSONObject() }
            return JSONObject().apply {
                put("source", release.source)
                put("source_id", release.sourceId)
                if (book.provider.isNotBlank()) put("provider", book.provider)
                if (book.providerId.isNotBlank()) put("provider_id", book.providerId)
                put("title", book.title)
                put("author", book.authorText)
                book.publishYear?.let { put("year", it.toString()) }
                release.format?.let { put("format", it) }
                release.size?.let { put("size", it) }
                release.sizeBytes?.let { put("size_bytes", it) }
                put("downloads", 0)
                release.downloadUrl?.let { put("download_url", it) }
                release.protocol?.let { put("protocol", it) }
                release.indexer?.let { put("indexer", it) }
                release.seeders?.let { put("seeders", it) }
                put("extra", extra)
                book.coverUrl?.let { put("preview", it) }
                put("content_type", "ebook")
                book.seriesName?.let { put("series_name", it) }
                book.seriesPosition?.let { put("series_position", it) }
                book.subtitle?.let { put("subtitle", it) }
                release.language?.let { put("language", it) }
            }
        }

        internal fun parseActivitySnapshot(json: JSONObject): ShelfmarkStatusSnapshot {
            val statusJson = json.optJSONObject("status") ?: json
            val dismissedArr = json.optJSONArray("dismissed")
            val dismissedKeys = HashSet<String>()
            if (dismissedArr != null) {
                for (i in 0 until dismissedArr.length()) {
                    val obj = dismissedArr.optJSONObject(i) ?: continue
                    val type = obj.optNullableString("item_type")
                    if (type == null || type.equals("download", ignoreCase = true)) {
                        obj.optNullableString("item_key")?.let { raw ->
                            dismissedKeys += raw
                            dismissedKeys += raw.removePrefix("download:")
                        }
                    }
                }
            }
            val parsed = parseStatus(statusJson)
            if (dismissedKeys.isEmpty()) return parsed
            return ShelfmarkStatusSnapshot(
                parsed.items.filterNot { item ->
                    item.bucket.isTerminal && (item.id in dismissedKeys || "download:${item.id}" in dismissedKeys)
                },
            )
        }

        internal fun parseStatus(json: JSONObject): ShelfmarkStatusSnapshot {
            val items = mutableListOf<ShelfmarkDownloadItem>()
            for (bucket in ShelfmarkQueueBucket.entries) {
                val bucketObj = json.optJSONObject(bucket.apiKey) ?: continue
                val keys = bucketObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val entry = bucketObj.optJSONObject(key) ?: continue
                    val extra = entry.optJSONObject("extra")
                    val id = entry.optNullableString("id") ?: key
                    val rawProgress = if (entry.isNull("progress")) null else entry.optDouble("progress").takeIf { !it.isNaN() }
                    val progress = rawProgress?.let { (it / 100.0).toFloat().coerceIn(0f, 1f) }
                    val addedTime = if (entry.isNull("added_time")) null else entry.optDouble("added_time").takeIf { !it.isNaN() }
                    val finishedAt = if (entry.isNull("finished_at")) null else entry.optDouble("finished_at").takeIf { !it.isNaN() }
                    val indexer = entry.optNullableString("indexer")
                        ?: extra?.optNullableString("indexer")
                        ?: extra?.optNullableString("username")
                    items += ShelfmarkDownloadItem(
                        id = id,
                        bucket = bucket,
                        title = entry.optNullableString("title") ?: id,
                        author = entry.optNullableString("author").orEmpty(),
                        format = entry.optNullableString("format"),
                        size = entry.optNullableString("size"),
                        previewUrl = entry.optNullableString("preview"),
                        progress = progress,
                        statusMessage = entry.optNullableString("status_message")
                            ?: entry.optNullableString("error"),
                        addedTime = addedTime,
                        finishedAt = finishedAt,
                        source = entry.optNullableString("source"),
                        sourceDisplayName = entry.optNullableString("source_display_name"),
                        provider = entry.optNullableString("provider"),
                        providerId = entry.optNullableString("provider_id"),
                        retryAvailable = entry.optBoolean("retry_available", false),
                        indexer = indexer,
                    )
                }
            }
            val sorted = items.sortedWith(
                compareBy<ShelfmarkDownloadItem>(
                    {
                        when (it.bucket) {
                            ShelfmarkQueueBucket.ERROR -> 0
                            ShelfmarkQueueBucket.DOWNLOADING -> 1
                            ShelfmarkQueueBucket.RESOLVING, ShelfmarkQueueBucket.LOCATING -> 2
                            ShelfmarkQueueBucket.QUEUED -> 3
                            ShelfmarkQueueBucket.COMPLETE -> 4
                            ShelfmarkQueueBucket.CANCELLED -> 5
                        }
                    },
                    { -(it.finishedAt ?: it.addedTime ?: 0.0) },
                ),
            )
            return ShelfmarkStatusSnapshot(sorted)
        }
    }
}

private fun JSONObject.optNullableString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return optString(key).trim().takeIf { it.isNotEmpty() }
}

private fun JSONObject.optStringList(key: String): List<String> {
    val arr = optJSONArray(key) ?: return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val v = arr.optString(i).trim()
            if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) add(v)
        }
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isCancelled) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { _, value, _ -> value.close() }
            }
        },
    )
}
