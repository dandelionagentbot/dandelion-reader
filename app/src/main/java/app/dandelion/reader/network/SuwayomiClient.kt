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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class SuwayomiServerInfo(
    val name: String,
    val version: String,
    val revision: String = "",
    val buildType: String = "",
)

data class SuwayomiTokens(
    val accessToken: String,
    val refreshToken: String,
)

data class RemoteMangaCategory(
    val id: Int,
    val name: String,
    val order: Int,
    val isDefault: Boolean,
    val totalCount: Int = 0,
)

data class RemoteMangaSeries(
    val remoteId: Int,
    val title: String,
    val author: String = "",
    val artist: String = "",
    val description: String = "",
    val status: String = "UNKNOWN",
    val genres: List<String> = emptyList(),
    val sourceId: String = "",
    val sourceName: String = "",
    val thumbnailUrl: String? = null,
    val inLibrary: Boolean = false,
    val unreadCount: Int = 0,
    val downloadCount: Int = 0,
    val totalChapters: Int = 0,
    val lastReadAt: Long = 0L,
    val latestChapterAt: Long = 0L,
    val categoryIds: List<Int> = emptyList(),
    val url: String = "",
)

data class RemoteMangaChapter(
    val remoteId: Int,
    val mangaRemoteId: Int,
    val name: String,
    val chapterNumber: Float = -1f,
    val scanlator: String = "",
    val uploadDate: Long = 0L,
    val fetchedAt: Long = 0L,
    val pageCount: Int = 0,
    val isRead: Boolean = false,
    val isBookmarked: Boolean = false,
    val lastPageRead: Int = 0,
    val lastReadAt: Long = 0L,
    val isDownloaded: Boolean = false,
    val sourceOrder: Int = 0,
    val url: String = "",
)

data class SuwayomiLibraryUpdateStatus(
    val isRunning: Boolean = false,
    val totalJobs: Int = 0,
    val finishedJobs: Int = 0,
    val failedJobs: Int = 0,
    val skippedJobs: Int = 0,
)

data class SuwayomiServerDownloadItem(
    val chapterRemoteId: Int,
    val mangaRemoteId: Int,
    val mangaTitle: String,
    val chapterName: String,
    val state: String,
    val progress: Float,
    val tries: Int = 0,
)

data class SuwayomiServerDownloadStatus(
    val state: String = "STOPPED",
    val queue: List<SuwayomiServerDownloadItem> = emptyList(),
) {
    val isRunning: Boolean get() = state.equals("STARTED", ignoreCase = true)
}

data class RemoteMangaUpdate(
    val chapter: RemoteMangaChapter,
    val mangaTitle: String,
    val thumbnailUrl: String?,
    val sourceName: String,
)

data class RemoteMangaSource(
    val id: String,
    val name: String,
    val displayName: String,
    val lang: String,
    val iconUrl: String?,
    val supportsLatest: Boolean,
)

data class RemoteMangaExtension(
    val pkgName: String,
    val name: String,
    val lang: String,
    val versionName: String,
    val versionCode: Long = 0L,
    val iconUrl: String? = null,
    val isInstalled: Boolean = false,
    val hasUpdate: Boolean = false,
    val isObsolete: Boolean = false,
    val isNsfw: Boolean = false,
    val repo: String = "",
)

enum class SourceFetchType { POPULAR, LATEST, SEARCH }

data class RemoteSourcePage(
    val hasNextPage: Boolean,
    val mangas: List<RemoteMangaSeries>,
)

/**
 * Lightweight, origin-checked GraphQL & media client for self-hosted Suwayomi-Server.
 * Uses OkHttp + org.json directly (no Apollo codegen bloat) and enforces the same
 * single-origin credential boundary as [TrustedHttp].
 */
class SuwayomiClient(
    connection: SuwayomiConnection,
    private val client: OkHttpClient = TrustedHttp.baseClient,
    private val onTokensRefreshed: ((accessToken: String, refreshToken: String) -> Unit)? = null,
) {
    @Volatile
    var connection: SuwayomiConnection = connection
        private set

    private val authMutex = Mutex()
    private val sessionCookies = ConcurrentHashMap<String, String>()

    fun checkedUrl(value: String): HttpUrl {
        val resolved = connection.resolveMediaUrl(value)
        val url = resolved.toHttpUrlOrNull() ?: throw CatalogException("Suwayomi returned an invalid URL.")
        if (url.username.isNotEmpty() || url.password.isNotEmpty() ||
            !ServerAddress.sameOrigin(connection.url, url) || (!url.isHttps && !connection.allowHttp)
        ) {
            throw CatalogException("Suwayomi linked to an untrusted address. Check your reverse-proxy settings.")
        }
        return url
    }

    suspend fun authenticateIfNeeded(): SuwayomiConnection {
        when (connection.authMode) {
            SuwayomiAuthMode.SIMPLE_LOGIN -> {
                if (connection.bearerToken.isBlank()) {
                    authMutex.withLock {
                        if (connection.bearerToken.isBlank()) {
                            val tokens = login(connection.username, connection.password)
                            updateTokens(tokens.accessToken, tokens.refreshToken)
                        }
                    }
                }
            }
            SuwayomiAuthMode.COOKIE_LOGIN -> {
                if (sessionCookies.isEmpty()) {
                    authMutex.withLock {
                        if (sessionCookies.isEmpty()) {
                            loginWithCookie(connection.username, connection.password)
                        }
                    }
                }
            }
            else -> Unit
        }
        return connection
    }

    internal suspend fun loginWithCookie(username: String, password: String): Boolean = withContext(Dispatchers.IO) {
        val loginUrl = checkedUrl("/login.html")
        val form = FormBody.Builder()
            .add("user", username)
            .add("pass", password)
            .build()
        val request = Request.Builder()
            .url(loginUrl)
            .post(form)
            .header("User-Agent", "DandelionReader/${BuildConfig.VERSION_NAME}")
            .build()
        val call = client.newCall(request)
        val response = call.awaitResponse()
        response.use { resp ->
            captureCookies(resp)
            if (resp.code == 401 || resp.code == 403) throw AuthenticationException()
            val location = resp.header("Location").orEmpty()
            if (location.contains("login", ignoreCase = true) && sessionCookies.isEmpty()) {
                throw AuthenticationException()
            }
            if (resp.code !in 200..399) {
                throw CatalogException("Suwayomi cookie login returned HTTP ${resp.code}.")
            }
            if (sessionCookies.isEmpty()) {
                throw AuthenticationException()
            }
            true
        }
    }

    private fun captureCookies(response: Response) {
        for (raw in response.headers("Set-Cookie")) {
            val pair = raw.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val name = sanitizeHeaderValue(pair.substring(0, eq).trim())
                val value = sanitizeHeaderValue(pair.substring(eq + 1).trim())
                if (name.isEmpty()) continue
                if (value.isEmpty() || raw.contains("Max-Age=0", ignoreCase = true)) {
                    sessionCookies.remove(name)
                } else {
                    sessionCookies[name] = value
                }
            }
        }
    }

    private fun sanitizeHeaderValue(raw: String): String =
        buildString(raw.length) {
            for (ch in raw) {
                if (ch == '\t' || ch in '\u0020'..'\u007e') append(ch)
            }
        }.trim()

    suspend fun aboutServer(): SuwayomiServerInfo {
        authenticateIfNeeded()
        val data = executeGraphQL(ABOUT_SERVER_QUERY)
        val about = data.optJSONObject("aboutServer")
            ?: throw CatalogException("Unexpected response from Suwayomi server.")
        return SuwayomiServerInfo(
            name = about.optString("name", "Suwayomi-Server"),
            version = about.optString("version", ""),
            revision = about.optString("revision", ""),
            buildType = about.optString("buildType", ""),
        )
    }

    suspend fun login(username: String, password: String): SuwayomiTokens {
        val vars = JSONObject().put(
            "input",
            JSONObject()
                .put("username", username)
                .put("password", password),
        )
        val data = executeGraphQL(LOGIN_MUTATION, vars, skipAuthHeader = true, allowRelogin = false)
        val loginObj = data.optJSONObject("login") ?: throw AuthenticationException()
        val access = loginObj.optString("accessToken").takeIf { it.isNotBlank() } ?: throw AuthenticationException()
        val refresh = loginObj.optString("refreshToken")
        return SuwayomiTokens(access, refresh)
    }

    suspend fun refreshAccessToken(refreshToken: String): String {
        val vars = JSONObject().put("input", JSONObject().put("refreshToken", refreshToken))
        val data = executeGraphQL(REFRESH_TOKEN_MUTATION, vars, skipAuthHeader = true, allowRelogin = false)
        val obj = data.optJSONObject("refreshToken") ?: throw AuthenticationException()
        return obj.optString("accessToken").takeIf { it.isNotBlank() } ?: throw AuthenticationException()
    }

    suspend fun fetchCategories(): List<RemoteMangaCategory> {
        val data = executeGraphQL(CATEGORIES_QUERY)
        val nodes = data.optJSONObject("categories")?.optJSONArray("nodes") ?: JSONArray()
        return parseCategories(nodes)
    }

    suspend fun createCategory(name: String): RemoteMangaCategory {
        val trimmed = name.trim()
        require(trimmed.isNotBlank()) { "Shelf name cannot be empty." }
        val input = JSONObject().put("name", trimmed)
        val data = executeGraphQL(CREATE_CATEGORY_MUTATION, JSONObject().put("input", input))
        val node = data.optJSONObject("createCategory")?.optJSONObject("category")
        if (node != null) {
            return RemoteMangaCategory(
                id = node.optInt("id"),
                name = node.optString("name", trimmed).ifBlank { trimmed },
                order = node.optInt("order", 0),
                isDefault = node.optBoolean("default", false),
                totalCount = node.optJSONObject("mangas")?.optInt("totalCount", 0) ?: 0,
            )
        }
        return fetchCategories().firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
            ?: throw CatalogException("Suwayomi did not return the created shelf.")
    }

    /**
     * Fetches the full in-library manga catalog using paginated GraphQL queries
     * (handles 100+ to 1,000+ entries cleanly without N+1 requests).
     */
    suspend fun fetchLibraryMangas(pageSize: Int = 200): List<RemoteMangaSeries> {
        val all = ArrayList<RemoteMangaSeries>()
        var offset = 0
        var pages = 0
        var useFallback = false
        while (pages < 50) {
            currentCoroutineContext().ensureActive()
            val vars = JSONObject().put("first", pageSize).put("offset", offset)
            val data = if (useFallback) {
                executeGraphQL(LIBRARY_MANGAS_FALLBACK_QUERY, vars)
            } else {
                try {
                    executeGraphQL(LIBRARY_MANGAS_QUERY, vars)
                } catch (e: CatalogException) {
                    if (isFieldUndefinedError(e)) {
                        useFallback = true
                        executeGraphQL(LIBRARY_MANGAS_FALLBACK_QUERY, vars)
                    } else {
                        throw e
                    }
                }
            }
            val mangas = data.optJSONObject("mangas") ?: break
            val nodes = mangas.optJSONArray("nodes") ?: break
            val batch = parseMangaList(nodes)
            all += batch
            val hasNext = mangas.optJSONObject("pageInfo")?.optBoolean("hasNextPage", false) == true
            if (!hasNext || batch.isEmpty()) break
            offset += batch.size
            pages++
        }
        return all
    }

    suspend fun fetchMangaDetail(mangaId: Int, refreshOnline: Boolean = true): RemoteMangaSeries {
        val vars = JSONObject().put("id", mangaId)
        val node = if (refreshOnline) {
            try {
                executeGraphQLWithFallback(
                    FETCH_MANGA_AND_CHAPTERS_MANGA_ONLY_MUTATION,
                    FETCH_MANGA_AND_CHAPTERS_MANGA_ONLY_FALLBACK_MUTATION,
                    vars,
                ).optJSONObject("fetchMangaAndChapters")?.optJSONObject("manga")
            } catch (e: CatalogException) {
                if (isFieldUndefinedError(e)) {
                    try {
                        executeGraphQLWithFallback(FETCH_MANGA_MUTATION, FETCH_MANGA_FALLBACK_MUTATION, vars)
                            .optJSONObject("fetchManga")
                            ?.optJSONObject("manga")
                    } catch (e2: CatalogException) {
                        if (isFieldUndefinedError(e2)) {
                            executeGraphQLWithFallback(MANGA_DETAIL_QUERY, MANGA_DETAIL_FALLBACK_QUERY, vars).optJSONObject("manga")
                        } else throw e2
                    }
                } else {
                    throw e
                }
            }
        } else {
            executeGraphQLWithFallback(MANGA_DETAIL_QUERY, MANGA_DETAIL_FALLBACK_QUERY, vars).optJSONObject("manga")
        } ?: throw CatalogException("Manga details not found on server.")
        return parseMangaNode(node)
    }

    suspend fun fetchChapters(mangaId: Int, refreshOnline: Boolean = false): List<RemoteMangaChapter> {
        val vars = JSONObject().put("mangaId", mangaId)
        val nodes = if (refreshOnline) {
            try {
                executeGraphQLWithFallback(
                    FETCH_MANGA_AND_CHAPTERS_CHAPTERS_ONLY_MUTATION,
                    FETCH_MANGA_AND_CHAPTERS_CHAPTERS_ONLY_FALLBACK_MUTATION,
                    JSONObject().put("id", mangaId),
                ).optJSONObject("fetchMangaAndChapters")?.optJSONArray("chapters") ?: JSONArray()
            } catch (e: CatalogException) {
                if (isFieldUndefinedError(e)) {
                    try {
                        executeGraphQLWithFallback(FETCH_CHAPTERS_MUTATION, FETCH_CHAPTERS_FALLBACK_MUTATION, vars)
                            .optJSONObject("fetchChapters")
                            ?.optJSONArray("chapters")
                            ?: JSONArray()
                    } catch (_: CatalogException) {
                        executeGraphQLWithFallback(CHAPTERS_QUERY, CHAPTERS_FALLBACK_QUERY, vars)
                            .optJSONObject("chapters")
                            ?.optJSONArray("nodes")
                            ?: JSONArray()
                    }
                } else {
                    throw e
                }
            }
        } else {
            executeGraphQLWithFallback(CHAPTERS_QUERY, CHAPTERS_FALLBACK_QUERY, vars)
                .optJSONObject("chapters")
                ?.optJSONArray("nodes")
                ?: JSONArray()
        }
        return parseChapterList(nodes)
    }

    suspend fun fetchMangaAndChapters(
        mangaId: Int,
        refreshOnline: Boolean = true,
    ): Pair<RemoteMangaSeries, List<RemoteMangaChapter>> {
        if (refreshOnline) {
            try {
                val payload = executeGraphQLWithFallback(
                    FETCH_MANGA_AND_CHAPTERS_MUTATION,
                    FETCH_MANGA_AND_CHAPTERS_FALLBACK_MUTATION,
                    JSONObject().put("id", mangaId),
                ).optJSONObject("fetchMangaAndChapters")
                val mangaNode = payload?.optJSONObject("manga")
                val chapterNodes = payload?.optJSONArray("chapters")
                if (mangaNode != null) {
                    return parseMangaNode(mangaNode) to parseChapterList(chapterNodes ?: JSONArray())
                }
            } catch (e: CatalogException) {
                if (!isFieldUndefinedError(e)) throw e
            }
        }
        val detail = fetchMangaDetail(mangaId, refreshOnline = refreshOnline)
        val chapters = fetchChapters(mangaId, refreshOnline = refreshOnline)
        return detail to chapters
    }

    suspend fun fetchChapterPages(chapterId: Int): List<String> {
        val vars = JSONObject().put("chapterId", chapterId)
        val data = executeGraphQL(FETCH_CHAPTER_PAGES_MUTATION, vars)
        val pages = data.optJSONObject("fetchChapterPages")?.optJSONArray("pages") ?: JSONArray()
        return List(pages.length()) { idx -> pages.optString(idx) }.filter { it.isNotBlank() }
    }

    suspend fun fetchRecentUpdates(limit: Int = 100): List<RemoteMangaUpdate> {
        val vars = JSONObject().put("first", limit)
        val data = try {
            executeGraphQLWithFallback(RECENT_UPDATES_QUERY, RECENT_UPDATES_COMPAT_QUERY, vars)
        } catch (e: CatalogException) {
            if (isFieldUndefinedError(e)) {
                // Compatibility fallback for Suwayomi schemas without `inLibrary` on ChapterFilterInput.
                executeGraphQLWithFallback(RECENT_UPDATES_FALLBACK_QUERY, RECENT_UPDATES_FALLBACK_COMPAT_QUERY, vars)
            } else {
                throw e
            }
        }
        val nodes = data.optJSONObject("chapters")?.optJSONArray("nodes") ?: JSONArray()
        return parseRecentUpdates(nodes)
    }

    suspend fun fetchLibraryUpdateStatus(): SuwayomiLibraryUpdateStatus {
        val data = try {
            executeGraphQL(LIBRARY_UPDATE_STATUS_QUERY)
        } catch (e: CatalogException) {
            if (isFieldUndefinedError(e)) {
                executeGraphQL(LIBRARY_UPDATE_STATUS_FALLBACK_QUERY)
            } else {
                throw e
            }
        }
        val status = data.optJSONObject("libraryUpdateStatus") ?: return SuwayomiLibraryUpdateStatus()
        val jobs = status.optJSONObject("jobsInfo")
        val isRunning = if (jobs != null && jobs.has("isRunning")) {
            jobs.optBoolean("isRunning", false)
        } else {
            status.optBoolean("isRunning", false)
        }
        val total = jobs?.optInt("totalJobs", 0) ?: 0
        val finished = jobs?.optInt("finishedJobs", 0) ?: 0
        val failed = status.optJSONObject("failedJobs")?.optJSONObject("mangas")?.optInt("totalCount", 0) ?: 0
        val skipped = status.optJSONObject("skippedJobs")?.optJSONObject("mangas")?.optInt("totalCount", 0) ?: 0
        return SuwayomiLibraryUpdateStatus(
            isRunning = isRunning,
            totalJobs = total,
            finishedJobs = finished,
            failedJobs = failed,
            skippedJobs = skipped,
        )
    }

    suspend fun fetchDownloadStatus(): SuwayomiServerDownloadStatus {
        val data = executeGraphQL(DOWNLOAD_STATUS_QUERY)
        val status = data.optJSONObject("downloadStatus") ?: return SuwayomiServerDownloadStatus()
        val state = status.optString("state", "STOPPED")
        val queueArr = status.optJSONArray("queue") ?: JSONArray()
        val items = buildList {
            for (i in 0 until queueArr.length()) {
                val entry = queueArr.optJSONObject(i) ?: continue
                val chapter = entry.optJSONObject("chapter") ?: continue
                val manga = entry.optJSONObject("manga")
                val rawProgress = entry.optDouble("progress", 0.0).toFloat()
                val safeProgress = if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f
                add(
                    SuwayomiServerDownloadItem(
                        chapterRemoteId = chapter.optInt("id", 0),
                        mangaRemoteId = manga?.optInt("id", 0) ?: chapter.optInt("mangaId", 0),
                        mangaTitle = manga?.optString("title", "Manga").orEmpty(),
                        chapterName = chapter.optString("name", "Chapter"),
                        state = entry.optString("state", "QUEUED"),
                        progress = safeProgress,
                        tries = entry.optInt("tries", 0),
                    ),
                )
            }
        }.distinctBy { if (it.chapterRemoteId > 0) it.chapterRemoteId else System.identityHashCode(it) }
        return SuwayomiServerDownloadStatus(state = state, queue = items)
    }

    suspend fun startServerDownloader() {
        executeGraphQL(START_DOWNLOADER_MUTATION)
    }

    suspend fun stopServerDownloader() {
        executeGraphQL(STOP_DOWNLOADER_MUTATION)
    }

    suspend fun clearServerDownloader() {
        executeGraphQL(CLEAR_DOWNLOADER_MUTATION)
    }

    suspend fun dequeueServerDownloads(chapterIds: List<Int>) {
        if (chapterIds.isEmpty()) return
        val arr = JSONArray()
        chapterIds.distinct().forEach { arr.put(it) }
        val input = JSONObject().put("ids", arr)
        executeGraphQL(DEQUEUE_CHAPTER_DOWNLOADS_MUTATION, JSONObject().put("input", input))
    }

    suspend fun fetchSources(): List<RemoteMangaSource> {
        val data = executeGraphQL(SOURCES_QUERY)
        val nodes = data.optJSONObject("sources")?.optJSONArray("nodes") ?: JSONArray()
        return parseSources(nodes)
    }

    suspend fun fetchExtensions(refreshOnline: Boolean = false): List<RemoteMangaExtension> {
        val nodes = if (refreshOnline) {
            executeGraphQLWithFallback(
                FETCH_EXTENSIONS_MUTATION,
                FETCH_EXTENSIONS_FALLBACK_MUTATION,
                JSONObject().put("input", JSONObject()),
            ).optJSONObject("fetchExtensions")?.optJSONArray("extensions") ?: JSONArray()
        } else {
            executeGraphQLWithFallback(EXTENSIONS_QUERY, EXTENSIONS_FALLBACK_QUERY)
                .optJSONObject("extensions")?.optJSONArray("nodes") ?: JSONArray()
        }
        return parseExtensions(nodes)
    }

    suspend fun updateExtension(
        pkgName: String,
        install: Boolean? = null,
        update: Boolean? = null,
        uninstall: Boolean? = null,
    ): RemoteMangaExtension? {
        val patch = JSONObject()
        if (install != null) patch.put("install", install)
        if (update != null) patch.put("update", update)
        if (uninstall != null) patch.put("uninstall", uninstall)
        val input = JSONObject().put("id", pkgName).put("patch", patch)
        val data = executeGraphQLWithFallback(
            UPDATE_EXTENSION_MUTATION,
            UPDATE_EXTENSION_FALLBACK_MUTATION,
            JSONObject().put("input", input),
        )
        val ext = data.optJSONObject("updateExtension")?.optJSONObject("extension")
        return ext?.let(::parseExtensionNode)
    }

    suspend fun updateExtensions(
        pkgNames: List<String>,
        install: Boolean? = null,
        update: Boolean? = null,
        uninstall: Boolean? = null,
    ): List<RemoteMangaExtension> {
        if (pkgNames.isEmpty()) return emptyList()
        val patch = JSONObject()
        if (install != null) patch.put("install", install)
        if (update != null) patch.put("update", update)
        if (uninstall != null) patch.put("uninstall", uninstall)
        val input = JSONObject().put("ids", JSONArray(pkgNames)).put("patch", patch)
        return try {
            val data = executeGraphQLWithFallback(
                UPDATE_EXTENSIONS_MUTATION,
                UPDATE_EXTENSIONS_FALLBACK_MUTATION,
                JSONObject().put("input", input),
            )
            parseExtensions(data.optJSONObject("updateExtensions")?.optJSONArray("extensions") ?: JSONArray())
        } catch (e: CatalogException) {
            if (isFieldUndefinedError(e)) {
                pkgNames.mapNotNull { pkg -> updateExtension(pkg, install, update, uninstall) }
            } else {
                throw e
            }
        }
    }

    suspend fun enqueueServerDownloads(chapterIds: List<Int>) {
        if (chapterIds.isEmpty()) return
        val input = JSONObject().put("ids", JSONArray(chapterIds))
        executeGraphQL(ENQUEUE_CHAPTER_DOWNLOADS_MUTATION, JSONObject().put("input", input))
    }

    suspend fun deleteServerDownloads(chapterIds: List<Int>) {
        if (chapterIds.isEmpty()) return
        val input = JSONObject().put("ids", JSONArray(chapterIds))
        executeGraphQL(DELETE_DOWNLOADED_CHAPTERS_MUTATION, JSONObject().put("input", input))
    }

    suspend fun fetchAllServerDownloadedChapterIds(): List<Int> {
        val data = executeGraphQL(SERVER_DOWNLOADED_CHAPTERS_QUERY)
        val nodes = data.optJSONObject("chapters")?.optJSONArray("nodes") ?: JSONArray()
        val ids = ArrayList<Int>(nodes.length())
        for (i in 0 until nodes.length()) {
            val id = nodes.optJSONObject(i)?.optInt("id", -1) ?: -1
            if (id >= 0) ids += id
        }
        return ids
    }

    suspend fun fetchSourceManga(
        sourceId: String,
        type: SourceFetchType,
        page: Int = 1,
        query: String? = null,
    ): RemoteSourcePage {
        val input = JSONObject()
            .put("source", sourceId)
            .put("type", type.name)
            .put("page", page.coerceAtLeast(1))
        if (!query.isNullOrBlank()) input.put("query", query)
        val data = executeGraphQL(FETCH_SOURCE_MANGA_MUTATION, JSONObject().put("input", input))
        val container = data.optJSONObject("fetchSourceManga") ?: return RemoteSourcePage(false, emptyList())
        val hasNext = container.optBoolean("hasNextPage", false)
        val mangas = parseMangaList(container.optJSONArray("mangas") ?: JSONArray())
        return RemoteSourcePage(hasNext, mangas)
    }

    suspend fun updateMangaInLibrary(mangaId: Int, inLibrary: Boolean) {
        val vars = JSONObject()
            .put("id", mangaId)
            .put("inLibrary", inLibrary)
        executeGraphQL(UPDATE_MANGA_LIBRARY_MUTATION, vars)
    }

    suspend fun updateMangaCategories(
        mangaId: Int,
        addCategoryIds: List<Int>,
        removeCategoryIds: List<Int>,
    ) {
        val patch = JSONObject()
        if (addCategoryIds.isNotEmpty()) patch.put("addToCategories", JSONArray(addCategoryIds))
        if (removeCategoryIds.isNotEmpty()) patch.put("removeFromCategories", JSONArray(removeCategoryIds))
        val input = JSONObject().put("id", mangaId).put("patch", patch)
        executeGraphQL(UPDATE_MANGA_CATEGORIES_MUTATION, JSONObject().put("input", input))
    }

    suspend fun updateChapter(
        chapterId: Int,
        isRead: Boolean? = null,
        lastPageRead: Int? = null,
        isBookmarked: Boolean? = null,
    ) {
        val patch = JSONObject()
        if (isRead != null) patch.put("isRead", isRead)
        if (lastPageRead != null) patch.put("lastPageRead", lastPageRead)
        if (isBookmarked != null) patch.put("isBookmarked", isBookmarked)
        if (patch.length() == 0) return
        val input = JSONObject().put("id", chapterId).put("patch", patch)
        executeGraphQL(UPDATE_CHAPTER_MUTATION, JSONObject().put("input", input))
    }

    suspend fun updateChapters(
        chapterIds: List<Int>,
        isRead: Boolean? = null,
        isBookmarked: Boolean? = null,
    ) {
        if (chapterIds.isEmpty()) return
        val patch = JSONObject()
        if (isRead != null) patch.put("isRead", isRead)
        if (isBookmarked != null) patch.put("isBookmarked", isBookmarked)
        if (patch.length() == 0) return
        val input = JSONObject().put("ids", JSONArray(chapterIds)).put("patch", patch)
        executeGraphQL(UPDATE_CHAPTERS_MUTATION, JSONObject().put("input", input))
    }

    suspend fun triggerLibraryUpdate(categoryIds: List<Int>? = null) {
        val input = JSONObject()
        if (!categoryIds.isNullOrEmpty()) {
            input.put("categories", JSONArray(categoryIds))
        }
        try {
            executeGraphQL(UPDATE_LIBRARY_MUTATION, JSONObject().put("input", input))
        } catch (e: CatalogException) {
            if (!categoryIds.isNullOrEmpty()) {
                executeGraphQL(UPDATE_CATEGORY_MANGA_MUTATION, JSONObject().put("input", JSONObject().put("categories", JSONArray(categoryIds))))
            } else {
                executeGraphQL(UPDATE_LIBRARY_MANGA_MUTATION, JSONObject().put("input", JSONObject()))
            }
        }
    }

    /**
     * Downloads an image (cover thumbnail or chapter page) from the approved Suwayomi origin
     * with auth headers and redirect origin checking, saving atomically into [destination].
     */
    suspend fun downloadMediaToFile(
        urlOrPath: String,
        destination: File,
        maxBytes: Long = 32L * 1024 * 1024,
    ): Long = withContext(Dispatchers.IO) {
        authenticateIfNeeded()
        downloadMediaAttempt(urlOrPath, destination, maxBytes, allowRelogin = true)
    }

    private suspend fun downloadMediaAttempt(
        urlOrPath: String,
        destination: File,
        maxBytes: Long,
        allowRelogin: Boolean,
    ): Long {
        var url = checkedUrl(urlOrPath)
        repeat(6) {
            val request = applyAuthHeaders(
                Request.Builder()
                    .url(url)
                    .header("Accept", "image/*")
                    .header("User-Agent", "DandelionReader/${BuildConfig.VERSION_NAME}"),
                skipAuthHeader = false,
            ).build()
            val call = client.newCall(request)
            val response = call.awaitResponse()
            captureCookies(response)
            if (response.code in listOf(301, 302, 303, 307, 308)) {
                val location = response.header("Location")
                response.close()
                if (connection.authMode == SuwayomiAuthMode.COOKIE_LOGIN && location?.contains("login", ignoreCase = true) == true) {
                    if (allowRelogin && tryRefreshOrRelogin()) {
                        return downloadMediaAttempt(urlOrPath, destination, maxBytes, allowRelogin = false)
                    }
                    throw AuthenticationException()
                }
                val next = location?.let(url::resolve)
                url = checkedUrl(next?.toString() ?: throw CatalogException("Suwayomi returned an invalid redirect."))
            } else {
                val code = response.code
                if (code == 401 || code == 403) {
                    response.close()
                    if (allowRelogin && tryRefreshOrRelogin()) {
                        return downloadMediaAttempt(urlOrPath, destination, maxBytes, allowRelogin = false)
                    }
                    throw AuthenticationException()
                }
                if (code !in 200..299) {
                    response.close()
                    throw CatalogException("Image request failed with HTTP $code.")
                }
                return streamMediaToFileCancellable(response, call, destination, maxBytes)
            }
        }
        throw CatalogException("Too many redirects while loading image.")
    }

    private suspend fun streamMediaToFileCancellable(
        response: Response,
        call: Call,
        destination: File,
        maxBytes: Long,
    ): Long = coroutineScope {
        val cancellation = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            response.use { resp ->
                val body = resp.body ?: throw IOException("Empty image response.")
                if (body.contentLength() > maxBytes) throw IOException("Image exceeds maximum allowed size.")
                destination.parentFile?.mkdirs()
                val temp = File(destination.parentFile, "${destination.name}.${System.nanoTime()}.part")
                try {
                    var total = 0L
                    body.byteStream().use { input ->
                        temp.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n == -1) break
                                total += n
                                if (total > maxBytes) throw IOException("Image exceeds maximum allowed size.")
                                output.write(buf, 0, n)
                            }
                        }
                    }
                    if (total <= 0L) throw IOException("Empty image file.")
                    if (destination.exists()) destination.delete()
                    if (!temp.renameTo(destination)) throw IOException("Could not save downloaded image.")
                    total
                } catch (e: Exception) {
                    temp.delete()
                    throw e
                }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            cancellation.cancel()
        }
    }

    private suspend fun readGraphQLBodyCancellable(response: Response, call: Call, maxBytes: Long = MAX_GRAPHQL_BYTES): String = coroutineScope {
        val cancellation = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            response.use { resp ->
                val body = resp.body ?: return@use ""
                if (body.contentLength() > maxBytes) throw CatalogException("Suwayomi response is too large.")
                val source = body.source()
                val buffer = okio.Buffer()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = source.read(buffer, 8192)
                    if (n == -1L) break
                    if (buffer.size > maxBytes) throw CatalogException("Suwayomi response is too large.")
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

    private suspend fun executeGraphQLWithFallback(
        primaryQuery: String,
        fallbackQuery: String,
        variables: JSONObject? = null,
    ): JSONObject = try {
        executeGraphQL(primaryQuery, variables)
    } catch (e: CatalogException) {
        if (isFieldUndefinedError(e)) executeGraphQL(fallbackQuery, variables) else throw e
    }

    internal suspend fun executeGraphQL(
        query: String,
        variables: JSONObject? = null,
        skipAuthHeader: Boolean = false,
        allowRelogin: Boolean = true,
    ): JSONObject = withContext(Dispatchers.IO) {
        if (!skipAuthHeader) authenticateIfNeeded()
        val payload = JSONObject().put("query", query)
        if (variables != null) payload.put("variables", variables)
        val bodyBytes = payload.toString().toRequestBody(JSON_MEDIA_TYPE)
        var url = checkedUrl(connection.graphqlUrl)
        repeat(6) {
            val request = applyAuthHeaders(
                Request.Builder()
                    .url(url)
                    .post(bodyBytes)
                    .header("Accept", "application/json")
                    .header("User-Agent", "DandelionReader/${BuildConfig.VERSION_NAME}"),
                skipAuthHeader = skipAuthHeader,
            ).build()
            val call = client.newCall(request)
            val response = call.awaitResponse()
            captureCookies(response)
            if (response.code in listOf(301, 302, 303, 307, 308)) {
                val location = response.header("Location")
                response.close()
                if (connection.authMode == SuwayomiAuthMode.COOKIE_LOGIN && location?.contains("login", ignoreCase = true) == true) {
                    if (allowRelogin && tryRefreshOrRelogin()) {
                        return@withContext executeGraphQL(query, variables, skipAuthHeader = false, allowRelogin = false)
                    }
                    throw AuthenticationException()
                }
                val next = location?.let(url::resolve)
                url = checkedUrl(next?.toString() ?: throw CatalogException("Suwayomi returned an invalid redirect."))
            } else {
                val code = response.code
                val rawBody = readGraphQLBodyCancellable(response, call)
                if (code == 401 || code == 403) {
                    if (allowRelogin && tryRefreshOrRelogin()) {
                        return@withContext executeGraphQL(query, variables, skipAuthHeader = false, allowRelogin = false)
                    }
                    throw AuthenticationException()
                }
                if (code !in 200..299) {
                    if (code == 404) throw CatalogException("Suwayomi GraphQL endpoint (/api/graphql) not found.")
                    throw CatalogException("Suwayomi returned HTTP $code.")
                }
                val root = try {
                    JSONObject(rawBody)
                } catch (e: Exception) {
                    throw CatalogException("Suwayomi returned invalid JSON.", e)
                }
                val errors = root.optJSONArray("errors")
                if (errors != null && errors.length() > 0) {
                    val firstMsg = errors.optJSONObject(0)?.optString("message").orEmpty()
                    if (isAuthErrorMessage(firstMsg)) {
                        if (allowRelogin && tryRefreshOrRelogin()) {
                            return@withContext executeGraphQL(query, variables, skipAuthHeader = false, allowRelogin = false)
                        }
                        throw AuthenticationException()
                    }
                    val dataObj = root.optJSONObject("data")
                    val hasAnyNonNullData = dataObj != null && dataObj.length() > 0 && run {
                        var nonNull = false
                        val keys = dataObj.keys()
                        while (keys.hasNext()) {
                            if (!dataObj.isNull(keys.next())) {
                                nonNull = true
                                break
                            }
                        }
                        nonNull
                    }
                    if (!hasAnyNonNullData) {
                        throw CatalogException(firstMsg.ifBlank { "Suwayomi GraphQL query failed." })
                    }
                }
                return@withContext root.optJSONObject("data")
                    ?: throw CatalogException("Suwayomi returned an empty GraphQL response.")
            }
        }
        throw CatalogException("Suwayomi redirected too many times.")
    }

    private suspend fun tryRefreshOrRelogin(): Boolean = authMutex.withLock {
        when (connection.authMode) {
            SuwayomiAuthMode.SIMPLE_LOGIN -> {
                if (connection.refreshToken.isNotBlank()) {
                    val refreshed = runCatching { refreshAccessToken(connection.refreshToken) }.getOrNull()
                    if (!refreshed.isNullOrBlank()) {
                        updateTokens(refreshed, connection.refreshToken)
                        return@withLock true
                    }
                }
                if (connection.username.isNotBlank() || connection.password.isNotBlank()) {
                    val tokens = runCatching { login(connection.username, connection.password) }.getOrNull()
                    if (tokens != null) {
                        updateTokens(tokens.accessToken, tokens.refreshToken)
                        return@withLock true
                    }
                }
                false
            }
            SuwayomiAuthMode.COOKIE_LOGIN -> {
                sessionCookies.clear()
                runCatching { loginWithCookie(connection.username, connection.password) }.getOrDefault(false)
            }
            else -> false
        }
    }

    private fun updateTokens(accessToken: String, refreshToken: String) {
        connection = connection.withTokens(accessToken, refreshToken)
        onTokensRefreshed?.invoke(accessToken, refreshToken)
    }

    private fun applyAuthHeaders(builder: Request.Builder, skipAuthHeader: Boolean): Request.Builder {
        if (skipAuthHeader) return builder
        when (connection.authMode) {
            SuwayomiAuthMode.NONE -> Unit
            SuwayomiAuthMode.BASIC -> {
                builder.header("Authorization", Credentials.basic(connection.username, connection.password, Charsets.UTF_8))
            }
            SuwayomiAuthMode.SIMPLE_LOGIN, SuwayomiAuthMode.BEARER -> {
                val token = sanitizeHeaderValue(connection.bearerToken)
                if (token.isNotBlank()) {
                    builder.header("Authorization", "Bearer $token")
                }
            }
            SuwayomiAuthMode.COOKIE_LOGIN -> {
                if (sessionCookies.isNotEmpty()) {
                    val header = sanitizeHeaderValue(sessionCookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
                    if (header.isNotBlank()) {
                        builder.header("Cookie", header)
                    }
                }
            }
        }
        return builder
    }

    companion object {
        private const val MAX_GRAPHQL_BYTES = 16L * 1024 * 1024
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal fun isFieldUndefinedError(error: CatalogException): Boolean {
            val msg = error.message.orEmpty()
            return msg.contains("FieldUndefined", ignoreCase = true) ||
                msg.contains("is undefined", ignoreCase = true) ||
                msg.contains("Validation error", ignoreCase = true) ||
                msg.contains("Cannot query field", ignoreCase = true) ||
                msg.contains("Unknown argument", ignoreCase = true) ||
                msg.contains("Unknown type", ignoreCase = true)
        }

        internal fun isAuthErrorMessage(message: String): Boolean {
            val lower = message.lowercase()
            return lower.contains("unauthorized") || lower.contains("unauthenticated") ||
                lower.contains("invalid token") || lower.contains("token expired") ||
                lower.contains("authentication")
        }

        internal fun parseTimestamp(raw: Any?): Long {
            val value = when (raw) {
                null, JSONObject.NULL -> return 0L
                is Number -> raw.toLong()
                is String -> raw.trim().toLongOrNull() ?: return 0L
                else -> return 0L
            }
            if (value <= 0L) return 0L
            // Suwayomi returns some timestamps in epoch seconds (e.g. fetchedAt/lastReadAt) and others in millis (uploadDate).
            return if (value < 10_000_000_000L) value * 1000L else value
        }

        internal fun parseCategories(nodes: JSONArray): List<RemoteMangaCategory> {
            val out = ArrayList<RemoteMangaCategory>(nodes.length())
            for (i in 0 until nodes.length()) {
                val n = nodes.optJSONObject(i) ?: continue
                out += RemoteMangaCategory(
                    id = n.optInt("id", i),
                    name = n.optString("name", "Category"),
                    order = n.optInt("order", i),
                    isDefault = n.optBoolean("default", false),
                    totalCount = n.optJSONObject("mangas")?.optInt("totalCount", 0) ?: 0,
                )
            }
            return out.sortedWith(compareBy<RemoteMangaCategory> { it.order }.thenBy { it.id })
        }

        internal fun parseMangaList(nodes: JSONArray): List<RemoteMangaSeries> {
            val out = ArrayList<RemoteMangaSeries>(nodes.length())
            for (i in 0 until nodes.length()) {
                val n = nodes.optJSONObject(i) ?: continue
                if (n.optInt("id", -1) < 0) continue
                out += parseMangaNode(n)
            }
            return out
        }

        internal fun parseMangaNode(n: JSONObject): RemoteMangaSeries {
            val genreArr = n.optJSONArray("genre") ?: JSONArray()
            val genres = List(genreArr.length()) { genreArr.optString(it) }.filter { it.isNotBlank() }
            val catNodes = n.optJSONObject("categories")?.optJSONArray("nodes") ?: JSONArray()
            val categoryIds = List(catNodes.length()) { catNodes.optJSONObject(it)?.optInt("id", -1) ?: -1 }
                .filter { it >= 0 }
            val sourceObj = n.optJSONObject("source")
            val sourceId = n.optString("sourceId").ifBlank { sourceObj?.optString("id").orEmpty() }
            val sourceName = sourceObj?.optString("displayName")?.takeIf { it.isNotBlank() }
                ?: sourceObj?.optString("name").orEmpty()
            val latestUpload = parseTimestamp(n.optJSONObject("latestUploadedChapter")?.opt("uploadDate"))
            val lastReadFromChapter = parseTimestamp(n.optJSONObject("lastReadChapter")?.opt("lastReadAt"))
            val lastRead = if (lastReadFromChapter > 0L) lastReadFromChapter else parseTimestamp(n.opt("lastReadAt"))
            return RemoteMangaSeries(
                remoteId = n.optInt("id", 0),
                title = n.optString("title", "Untitled"),
                author = n.optString("author").takeUnless { it == "null" }.orEmpty(),
                artist = n.optString("artist").takeUnless { it == "null" }.orEmpty(),
                description = n.optString("description").takeUnless { it == "null" }.orEmpty(),
                status = n.optString("status", "UNKNOWN").takeUnless { it == "null" } ?: "UNKNOWN",
                genres = genres,
                sourceId = sourceId,
                sourceName = sourceName,
                thumbnailUrl = n.optString("thumbnailUrl").takeIf { it.isNotBlank() && it != "null" },
                inLibrary = n.optBoolean("inLibrary", false),
                unreadCount = n.optInt("unreadCount", 0),
                downloadCount = n.optInt("downloadCount", 0),
                totalChapters = n.optJSONObject("chapters")?.optInt("totalCount", 0) ?: 0,
                lastReadAt = lastRead,
                latestChapterAt = latestUpload,
                categoryIds = categoryIds,
            )
        }

        internal fun parseChapterList(nodes: JSONArray): List<RemoteMangaChapter> {
            val out = ArrayList<RemoteMangaChapter>(nodes.length())
            for (i in 0 until nodes.length()) {
                val n = nodes.optJSONObject(i) ?: continue
                if (n.optInt("id", -1) < 0) continue
                out += parseChapterNode(n)
            }
            return out
        }

        internal fun parseChapterNode(n: JSONObject): RemoteMangaChapter = RemoteMangaChapter(
            remoteId = n.optInt("id", 0),
            mangaRemoteId = n.optInt("mangaId", n.optJSONObject("manga")?.optInt("id", 0) ?: 0),
            name = n.optString("name", "Chapter"),
            chapterNumber = n.optDouble("chapterNumber", -1.0).toFloat(),
            scanlator = n.optString("scanlator").takeUnless { it == "null" }.orEmpty(),
            uploadDate = parseTimestamp(n.opt("uploadDate")),
            fetchedAt = parseTimestamp(n.opt("fetchedAt")),
            pageCount = n.optInt("pageCount", 0),
            isRead = n.optBoolean("isRead", false),
            isBookmarked = n.optBoolean("isBookmarked", false),
            lastPageRead = n.optInt("lastPageRead", 0),
            lastReadAt = parseTimestamp(n.opt("lastReadAt")),
            isDownloaded = n.optBoolean("isDownloaded", false),
            sourceOrder = n.optInt("sourceOrder", 0),
        )

        internal fun parseRecentUpdates(nodes: JSONArray): List<RemoteMangaUpdate> {
            val out = ArrayList<RemoteMangaUpdate>(nodes.length())
            for (i in 0 until nodes.length()) {
                val n = nodes.optJSONObject(i) ?: continue
                if (n.optInt("id", -1) < 0) continue
                val chapter = parseChapterNode(n)
                val manga = n.optJSONObject("manga")
                out += RemoteMangaUpdate(
                    chapter = chapter,
                    mangaTitle = manga?.optString("title", "Manga").orEmpty(),
                    thumbnailUrl = manga?.optString("thumbnailUrl")?.takeIf { it.isNotBlank() && it != "null" },
                    sourceName = manga?.optJSONObject("source")?.optString("displayName").orEmpty(),
                )
            }
            return out
        }

        internal fun parseSources(nodes: JSONArray): List<RemoteMangaSource> {
            val out = ArrayList<RemoteMangaSource>(nodes.length())
            for (i in 0 until nodes.length()) {
                val n = nodes.optJSONObject(i) ?: continue
                out += RemoteMangaSource(
                    id = n.optString("id"),
                    name = n.optString("name"),
                    displayName = n.optString("displayName").ifBlank { n.optString("name") },
                    lang = n.optString("lang", "en"),
                    iconUrl = n.optString("iconUrl").takeIf { it.isNotBlank() && it != "null" },
                    supportsLatest = n.optBoolean("supportsLatest", false),
                )
            }
            return out.filter { it.id.isNotBlank() }.distinctBy { it.id }
        }

        internal fun parseExtensions(nodes: JSONArray): List<RemoteMangaExtension> {
            val out = ArrayList<RemoteMangaExtension>(nodes.length())
            for (i in 0 until nodes.length()) {
                val n = nodes.optJSONObject(i) ?: continue
                val ext = parseExtensionNode(n)
                if (ext.pkgName.isNotBlank()) out += ext
            }
            return out
        }

        internal fun parseExtensionNode(n: JSONObject): RemoteMangaExtension = RemoteMangaExtension(
            pkgName = n.optString("pkgName"),
            name = n.optString("name").ifBlank { n.optString("pkgName") },
            lang = n.optString("lang", "all"),
            versionName = n.optString("versionName"),
            versionCode = n.optLong("versionCode", 0L),
            iconUrl = n.optString("iconUrl").takeIf { it.isNotBlank() && it != "null" },
            isInstalled = n.optBoolean("isInstalled", false),
            hasUpdate = n.optBoolean("hasUpdate", false),
            isObsolete = n.optBoolean("isObsolete", false),
            isNsfw = n.optBoolean("isNsfw", false),
            repo = n.optString("repo").takeUnless { it == "null" }.orEmpty(),
        )

        private const val ABOUT_SERVER_QUERY = """
            query AboutServer {
              aboutServer {
                name
                version
                revision
                buildType
              }
            }
        """

        private const val LOGIN_MUTATION = """
            mutation Login(${'$'}input: LoginInput!) {
              login(input: ${'$'}input) {
                accessToken
                refreshToken
              }
            }
        """

        private const val REFRESH_TOKEN_MUTATION = """
            mutation RefreshToken(${'$'}input: RefreshTokenInput!) {
              refreshToken(input: ${'$'}input) {
                accessToken
              }
            }
        """

        private const val CATEGORIES_QUERY = """
            query GetCategories {
              categories {
                nodes {
                  id
                  name
                  order
                  default
                  mangas {
                    totalCount
                  }
                }
              }
            }
        """

        private const val CREATE_CATEGORY_MUTATION = """
            mutation CreateCategory(${'$'}input: CreateCategoryInput!) {
              createCategory(input: ${'$'}input) {
                category {
                  id
                  name
                  order
                  default
                  mangas {
                    totalCount
                  }
                }
              }
            }
        """

        private const val MANGA_FIELDS = """
            id
            title
            author
            artist
            description
            status
            genre
            sourceId
            source {
              id
              displayName
              lang
            }
            thumbnailUrl
            inLibrary
            unreadCount
            downloadCount
            lastReadChapter {
              lastReadAt
            }
            latestUploadedChapter {
              uploadDate
            }
            chapters {
              totalCount
            }
            categories {
              nodes {
                id
              }
            }
        """

        private const val MANGA_FIELDS_FALLBACK = """
            id
            title
            author
            artist
            description
            status
            genre
            sourceId
            source {
              id
              displayName
              lang
            }
            thumbnailUrl
            inLibrary
            unreadCount
            chapters {
              totalCount
            }
            categories {
              nodes {
                id
              }
            }
        """

        private const val LIBRARY_MANGAS_QUERY = """
            query GetLibraryMangas(${'$'}first: Int!, ${'$'}offset: Int!) {
              mangas(condition: { inLibrary: true }, first: ${'$'}first, offset: ${'$'}offset) {
                pageInfo {
                  hasNextPage
                }
                nodes {
                  $MANGA_FIELDS
                }
              }
            }
        """

        private const val LIBRARY_MANGAS_FALLBACK_QUERY = """
            query GetLibraryMangasFallback(${'$'}first: Int!, ${'$'}offset: Int!) {
              mangas(condition: { inLibrary: true }, first: ${'$'}first, offset: ${'$'}offset) {
                pageInfo {
                  hasNextPage
                }
                nodes {
                  $MANGA_FIELDS_FALLBACK
                }
              }
            }
        """

        private const val FETCH_MANGA_MUTATION = """
            mutation FetchManga(${'$'}id: Int!) {
              fetchManga(input: { id: ${'$'}id }) {
                manga {
                  $MANGA_FIELDS
                }
              }
            }
        """

        private const val FETCH_MANGA_FALLBACK_MUTATION = """
            mutation FetchMangaFallback(${'$'}id: Int!) {
              fetchManga(input: { id: ${'$'}id }) {
                manga {
                  $MANGA_FIELDS_FALLBACK
                }
              }
            }
        """

        private const val MANGA_DETAIL_QUERY = """
            query GetManga(${'$'}id: Int!) {
              manga(id: ${'$'}id) {
                $MANGA_FIELDS
              }
            }
        """

        private const val MANGA_DETAIL_FALLBACK_QUERY = """
            query GetMangaFallback(${'$'}id: Int!) {
              manga(id: ${'$'}id) {
                $MANGA_FIELDS_FALLBACK
              }
            }
        """

        private const val CHAPTER_FIELDS = """
            id
            mangaId
            name
            chapterNumber
            scanlator
            uploadDate
            fetchedAt
            pageCount
            isRead
            isBookmarked
            lastPageRead
            lastReadAt
            isDownloaded
            sourceOrder
        """

        private const val CHAPTER_FIELDS_FALLBACK = """
            id
            mangaId
            name
            chapterNumber
            scanlator
            uploadDate
            fetchedAt
            pageCount
            isRead
            isBookmarked
            lastPageRead
            lastReadAt
        """

        private const val FETCH_MANGA_AND_CHAPTERS_MUTATION = """
            mutation FetchMangaAndChapters(${'$'}id: Int!) {
              fetchMangaAndChapters(input: { id: ${'$'}id, fetchManga: true, fetchChapters: true }) {
                manga {
                  $MANGA_FIELDS
                }
                chapters {
                  $CHAPTER_FIELDS
                }
              }
            }
        """

        private const val FETCH_MANGA_AND_CHAPTERS_FALLBACK_MUTATION = """
            mutation FetchMangaAndChaptersFallback(${'$'}id: Int!) {
              fetchMangaAndChapters(input: { id: ${'$'}id, fetchManga: true, fetchChapters: true }) {
                manga {
                  $MANGA_FIELDS_FALLBACK
                }
                chapters {
                  $CHAPTER_FIELDS_FALLBACK
                }
              }
            }
        """

        private const val FETCH_MANGA_AND_CHAPTERS_MANGA_ONLY_MUTATION = """
            mutation FetchMangaOnly(${'$'}id: Int!) {
              fetchMangaAndChapters(input: { id: ${'$'}id, fetchManga: true, fetchChapters: false }) {
                manga {
                  $MANGA_FIELDS
                }
              }
            }
        """

        private const val FETCH_MANGA_AND_CHAPTERS_MANGA_ONLY_FALLBACK_MUTATION = """
            mutation FetchMangaOnlyFallback(${'$'}id: Int!) {
              fetchMangaAndChapters(input: { id: ${'$'}id, fetchManga: true, fetchChapters: false }) {
                manga {
                  $MANGA_FIELDS_FALLBACK
                }
              }
            }
        """

        private const val FETCH_MANGA_AND_CHAPTERS_CHAPTERS_ONLY_MUTATION = """
            mutation FetchChaptersOnly(${'$'}id: Int!) {
              fetchMangaAndChapters(input: { id: ${'$'}id, fetchManga: false, fetchChapters: true }) {
                chapters {
                  $CHAPTER_FIELDS
                }
              }
            }
        """

        private const val FETCH_MANGA_AND_CHAPTERS_CHAPTERS_ONLY_FALLBACK_MUTATION = """
            mutation FetchChaptersOnlyFallback(${'$'}id: Int!) {
              fetchMangaAndChapters(input: { id: ${'$'}id, fetchManga: false, fetchChapters: true }) {
                chapters {
                  $CHAPTER_FIELDS_FALLBACK
                }
              }
            }
        """

        private const val CHAPTERS_QUERY = """
            query GetChapters(${'$'}mangaId: Int!) {
              chapters(condition: { mangaId: ${'$'}mangaId }, orderBy: SOURCE_ORDER, orderByType: DESC) {
                nodes {
                  $CHAPTER_FIELDS
                }
              }
            }
        """

        private const val CHAPTERS_FALLBACK_QUERY = """
            query GetChaptersFallback(${'$'}mangaId: Int!) {
              chapters(condition: { mangaId: ${'$'}mangaId }, orderBy: SOURCE_ORDER, orderByType: DESC) {
                nodes {
                  $CHAPTER_FIELDS_FALLBACK
                }
              }
            }
        """

        private const val FETCH_CHAPTERS_MUTATION = """
            mutation FetchChapters(${'$'}mangaId: Int!) {
              fetchChapters(input: { mangaId: ${'$'}mangaId }) {
                chapters {
                  $CHAPTER_FIELDS
                }
              }
            }
        """

        private const val FETCH_CHAPTERS_FALLBACK_MUTATION = """
            mutation FetchChaptersFallback(${'$'}mangaId: Int!) {
              fetchChapters(input: { mangaId: ${'$'}mangaId }) {
                chapters {
                  $CHAPTER_FIELDS_FALLBACK
                }
              }
            }
        """

        private const val FETCH_CHAPTER_PAGES_MUTATION = """
            mutation FetchChapterPages(${'$'}chapterId: Int!) {
              fetchChapterPages(input: { chapterId: ${'$'}chapterId }) {
                pages
              }
            }
        """

        private const val RECENT_UPDATES_QUERY = """
            query GetRecentUpdates(${'$'}first: Int!) {
              chapters(filter: { inLibrary: { equalTo: true } }, orderBy: FETCHED_AT, orderByType: DESC, first: ${'$'}first) {
                nodes {
                  $CHAPTER_FIELDS
                  manga {
                    id
                    title
                    thumbnailUrl
                    source {
                      displayName
                    }
                  }
                }
              }
            }
        """

        private const val RECENT_UPDATES_COMPAT_QUERY = """
            query GetRecentUpdatesCompat(${'$'}first: Int!) {
              chapters(filter: { inLibrary: { equalTo: true } }, orderBy: FETCHED_AT, orderByType: DESC, first: ${'$'}first) {
                nodes {
                  $CHAPTER_FIELDS_FALLBACK
                  manga {
                    id
                    title
                    thumbnailUrl
                    source {
                      displayName
                    }
                  }
                }
              }
            }
        """

        private const val RECENT_UPDATES_FALLBACK_QUERY = """
            query GetRecentUpdatesFallback(${'$'}first: Int!) {
              chapters(orderBy: FETCHED_AT, orderByType: DESC, first: ${'$'}first) {
                nodes {
                  $CHAPTER_FIELDS
                  manga {
                    id
                    title
                    thumbnailUrl
                    source {
                      displayName
                    }
                  }
                }
              }
            }
        """

        private const val RECENT_UPDATES_FALLBACK_COMPAT_QUERY = """
            query GetRecentUpdatesFallbackCompat(${'$'}first: Int!) {
              chapters(orderBy: FETCHED_AT, orderByType: DESC, first: ${'$'}first) {
                nodes {
                  $CHAPTER_FIELDS_FALLBACK
                  manga {
                    id
                    title
                    thumbnailUrl
                    source {
                      displayName
                    }
                  }
                }
              }
            }
        """

        private const val LIBRARY_UPDATE_STATUS_QUERY = """
            query GetLibraryUpdateStatus {
              libraryUpdateStatus {
                jobsInfo {
                  isRunning
                  totalJobs
                  finishedJobs
                }
                failedJobs {
                  mangas {
                    totalCount
                  }
                }
                skippedJobs {
                  mangas {
                    totalCount
                  }
                }
              }
            }
        """

        private const val LIBRARY_UPDATE_STATUS_FALLBACK_QUERY = """
            query GetLibraryUpdateStatusFallback {
              libraryUpdateStatus {
                isRunning
              }
            }
        """

        private const val DOWNLOAD_STATUS_QUERY = """
            query GetDownloadStatus {
              downloadStatus {
                state
                queue {
                  state
                  progress
                  tries
                  chapter {
                    id
                    mangaId
                    name
                  }
                  manga {
                    id
                    title
                  }
                }
              }
            }
        """

        private const val START_DOWNLOADER_MUTATION = """
            mutation StartDownloader {
              startDownloader(input: {}) {
                downloadStatus {
                  state
                }
              }
            }
        """

        private const val STOP_DOWNLOADER_MUTATION = """
            mutation StopDownloader {
              stopDownloader(input: {}) {
                downloadStatus {
                  state
                }
              }
            }
        """

        private const val CLEAR_DOWNLOADER_MUTATION = """
            mutation ClearDownloader {
              clearDownloader(input: {}) {
                downloadStatus {
                  state
                }
              }
            }
        """

        private const val DEQUEUE_CHAPTER_DOWNLOADS_MUTATION = """
            mutation DequeueChapterDownloads(${'$'}input: DequeueChapterDownloadsInput!) {
              dequeueChapterDownloads(input: ${'$'}input) {
                downloadStatus {
                  state
                }
              }
            }
        """

        private const val SOURCES_QUERY = """
            query GetSources {
              sources {
                nodes {
                  id
                  name
                  displayName
                  lang
                  iconUrl
                  supportsLatest
                }
              }
            }
        """

        private const val FETCH_SOURCE_MANGA_MUTATION = """
            mutation FetchSourceManga(${'$'}input: FetchSourceMangaInput!) {
              fetchSourceManga(input: ${'$'}input) {
                hasNextPage
                mangas {
                  id
                  title
                  thumbnailUrl
                  inLibrary
                  sourceId
                  author
                  artist
                  status
                  source {
                    id
                    displayName
                    lang
                  }
                }
              }
            }
        """

        private const val UPDATE_MANGA_LIBRARY_MUTATION = """
            mutation UpdateMangaLibrary(${'$'}id: Int!, ${'$'}inLibrary: Boolean!) {
              updateManga(input: { id: ${'$'}id, patch: { inLibrary: ${'$'}inLibrary } }) {
                manga {
                  id
                  inLibrary
                }
              }
            }
        """

        private const val UPDATE_MANGA_CATEGORIES_MUTATION = """
            mutation UpdateMangaCategories(${'$'}input: UpdateMangaCategoriesInput!) {
              updateMangaCategories(input: ${'$'}input) {
                manga {
                  id
                }
              }
            }
        """

        private const val UPDATE_CHAPTER_MUTATION = """
            mutation UpdateChapter(${'$'}input: UpdateChapterInput!) {
              updateChapter(input: ${'$'}input) {
                chapter {
                  id
                  isRead
                  lastPageRead
                  isBookmarked
                }
              }
            }
        """

        private const val UPDATE_CHAPTERS_MUTATION = """
            mutation UpdateChapters(${'$'}input: UpdateChaptersInput!) {
              updateChapters(input: ${'$'}input) {
                chapters {
                  id
                  isRead
                  isBookmarked
                }
              }
            }
        """

        private const val UPDATE_LIBRARY_MUTATION = """
            mutation UpdateLibrary(${'$'}input: UpdateLibraryInput!) {
              updateLibrary(input: ${'$'}input) {
                clientMutationId
              }
            }
        """

        private const val UPDATE_CATEGORY_MANGA_MUTATION = """
            mutation UpdateCategoryManga(${'$'}input: UpdateCategoryMangaInput!) {
              updateCategoryManga(input: ${'$'}input) {
                clientMutationId
              }
            }
        """

        private const val UPDATE_LIBRARY_MANGA_MUTATION = """
            mutation UpdateLibraryManga(${'$'}input: UpdateLibraryMangaInput!) {
              updateLibraryManga(input: ${'$'}input) {
                clientMutationId
              }
            }
        """

        private const val EXTENSION_FIELDS = """
            pkgName
            name
            lang
            versionName
            versionCode
            iconUrl
            isInstalled
            hasUpdate
            isObsolete
            isNsfw
            repo
        """

        private const val EXTENSION_FIELDS_FALLBACK = """
            pkgName
            name
            lang
            versionName
            versionCode
            iconUrl
            isInstalled
            hasUpdate
            isObsolete
        """

        private const val EXTENSIONS_QUERY = """
            query GetExtensions {
              extensions {
                nodes {
                  $EXTENSION_FIELDS
                }
              }
            }
        """

        private const val EXTENSIONS_FALLBACK_QUERY = """
            query GetExtensionsFallback {
              extensions {
                nodes {
                  $EXTENSION_FIELDS_FALLBACK
                }
              }
            }
        """

        private const val FETCH_EXTENSIONS_MUTATION = """
            mutation FetchExtensions(${'$'}input: FetchExtensionsInput!) {
              fetchExtensions(input: ${'$'}input) {
                extensions {
                  $EXTENSION_FIELDS
                }
              }
            }
        """

        private const val FETCH_EXTENSIONS_FALLBACK_MUTATION = """
            mutation FetchExtensionsFallback(${'$'}input: FetchExtensionsInput!) {
              fetchExtensions(input: ${'$'}input) {
                extensions {
                  $EXTENSION_FIELDS_FALLBACK
                }
              }
            }
        """

        private const val UPDATE_EXTENSION_MUTATION = """
            mutation UpdateExtension(${'$'}input: UpdateExtensionInput!) {
              updateExtension(input: ${'$'}input) {
                extension {
                  $EXTENSION_FIELDS
                }
              }
            }
        """

        private const val UPDATE_EXTENSION_FALLBACK_MUTATION = """
            mutation UpdateExtensionFallback(${'$'}input: UpdateExtensionInput!) {
              updateExtension(input: ${'$'}input) {
                extension {
                  $EXTENSION_FIELDS_FALLBACK
                }
              }
            }
        """

        private const val UPDATE_EXTENSIONS_MUTATION = """
            mutation UpdateExtensions(${'$'}input: UpdateExtensionsInput!) {
              updateExtensions(input: ${'$'}input) {
                extensions {
                  $EXTENSION_FIELDS
                }
              }
            }
        """

        private const val UPDATE_EXTENSIONS_FALLBACK_MUTATION = """
            mutation UpdateExtensionsFallback(${'$'}input: UpdateExtensionsInput!) {
              updateExtensions(input: ${'$'}input) {
                extensions {
                  $EXTENSION_FIELDS_FALLBACK
                }
              }
            }
        """

        private const val ENQUEUE_CHAPTER_DOWNLOADS_MUTATION = """
            mutation EnqueueChapterDownloads(${'$'}input: EnqueueChapterDownloadsInput!) {
              enqueueChapterDownloads(input: ${'$'}input) {
                clientMutationId
              }
            }
        """

        private const val DELETE_DOWNLOADED_CHAPTERS_MUTATION = """
            mutation DeleteDownloadedChapters(${'$'}input: DeleteDownloadedChaptersInput!) {
              deleteDownloadedChapters(input: ${'$'}input) {
                chapters {
                  id
                  isDownloaded
                }
              }
            }
        """

        private const val SERVER_DOWNLOADED_CHAPTERS_QUERY = """
            query GetServerDownloadedChapters {
              chapters(condition: { isDownloaded: true }) {
                nodes {
                  id
                }
              }
            }
        """
    }
}

private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!continuation.isCancelled) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, value, _ -> value.close() }
        }
    })
}
