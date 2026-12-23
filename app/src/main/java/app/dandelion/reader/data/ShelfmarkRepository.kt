package app.dandelion.reader.data

import android.content.Context
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class ShelfmarkRepository(
    private val context: Context,
    val store: SecureShelfmarkStore,
    private val scope: CoroutineScope,
    private val onDownloadCompleted: () -> Unit = {},
) {
    val connection: StateFlow<ShelfmarkConnection?> = store.connection

    private val _config = MutableStateFlow<ShelfmarkConfig?>(null)
    val config: StateFlow<ShelfmarkConfig?> = _config.asStateFlow()

    private val _sources = MutableStateFlow<List<ShelfmarkReleaseSource>>(emptyList())
    val sources: StateFlow<List<ShelfmarkReleaseSource>> = _sources.asStateFlow()

    private val _status = MutableStateFlow(ShelfmarkStatusSnapshot())
    val status: StateFlow<ShelfmarkStatusSnapshot> = _status.asStateFlow()

    private val _statusError = MutableStateFlow<String?>(null)
    val statusError: StateFlow<String?> = _statusError.asStateFlow()

    private val _statusRefreshing = MutableStateFlow(false)
    val statusRefreshing: StateFlow<Boolean> = _statusRefreshing.asStateFlow()

    private val coverDir: File get() = File(context.cacheDir, "shelfmark_covers").apply { mkdirs() }
    private val coverMutex = Mutex()
    private val inFlightCovers = HashMap<String, Deferred<File?>>()

    // Remember which ShelfmarkBook was queued for each sourceId / normalized title so failed downloads
    // can immediately re-open the book's release picker without losing provider/providerId context.
    private val recentBooksBySourceId = ConcurrentHashMap<String, ShelfmarkBook>()
    private val recentBooksByTitle = ConcurrentHashMap<String, ShelfmarkBook>()

    private var knownCompletedIds: Set<String>? = null
    private var lastStatusFetchMs: Long = 0L
    private var delayedRefreshJob: Job? = null

    fun client(): ShelfmarkClient? = connection.value?.let(::ShelfmarkClient)

    suspend fun testConnection(routes: List<RouteDraft>, apiKey: String): String = withContext(Dispatchers.IO) {
        val cleaned = routes.filter { it.address.isNotBlank() }
        require(cleaned.isNotEmpty()) { "Enter your Shelfmark server address." }
        val parsedRoutes = cleaned.map { draft ->
            val parsed = ShelfmarkAddress.parse(draft.address, draft.allowHttp)
            ServerRoute(parsed.toString().trimEnd('/'), draft.allowHttp && !parsed.isHttps)
        }
        val trimmedKey = apiKey.trim()
        var reachable = 0
        var lastError: Exception? = null
        var version = ""
        for (route in parsedRoutes) {
            val candidate = ShelfmarkConnection(route.endpoint, trimmedKey, route.allowHttp, routes = parsedRoutes)
            try {
                val (cfg, _) = ShelfmarkClient(candidate).testConnection()
                reachable++
                if (version.isBlank() && cfg.releaseVersion.isNotBlank()) version = cfg.releaseVersion
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthenticationException) {
                throw e
            } catch (e: Exception) {
                if (lastError == null) lastError = e
            }
        }
        if (reachable == 0) throw (lastError ?: CatalogException("Could not reach Shelfmark."))
        val ver = if (version.isNotBlank()) " · v$version" else ""
        if (parsedRoutes.size > 1) "Connected ($reachable of ${parsedRoutes.size} routes)$ver" else "Connection successful$ver"
    }

    suspend fun connect(address: String, apiKey: String, allowHttp: Boolean, name: String): ShelfmarkConnection =
        connect(listOf(RouteDraft(address, allowHttp)), apiKey, name)

    suspend fun connect(routes: List<RouteDraft>, apiKey: String, name: String): ShelfmarkConnection = withContext(Dispatchers.IO) {
        val cleaned = routes.filter { it.address.isNotBlank() }
        require(cleaned.isNotEmpty()) { "Enter your Shelfmark server address." }
        val parsedRoutes = cleaned.map { draft ->
            val parsed = ShelfmarkAddress.parse(draft.address, draft.allowHttp)
            ServerRoute(parsed.toString().trimEnd('/'), draft.allowHttp && !parsed.isHttps)
        }.distinctBy { it.endpoint }
        val trimmedKey = apiKey.trim()
        var activeRoute: ServerRoute? = null
        var activeCfg: ShelfmarkConfig? = null
        var activeSources: List<ShelfmarkReleaseSource> = emptyList()
        var failure: Exception? = null
        for (route in parsedRoutes) {
            val candidate = ShelfmarkConnection(
                endpoint = route.endpoint,
                apiKey = trimmedKey,
                allowHttp = route.allowHttp,
                name = name.trim(),
                routes = parsedRoutes,
            )
            try {
                val (cfg, srcs) = ShelfmarkClient(candidate).testConnection()
                activeRoute = route
                activeCfg = cfg
                activeSources = srcs
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthenticationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }
        val active = activeRoute ?: throw (failure ?: CatalogException("Could not connect to Shelfmark."))
        val finalConnection = ShelfmarkConnection(
            endpoint = active.endpoint,
            apiKey = trimmedKey,
            allowHttp = active.allowHttp,
            name = name.trim(),
            routes = parsedRoutes,
        )
        store.save(finalConnection)
        _config.value = activeCfg
        _sources.value = activeSources.filter { it.enabled && it.supportsEbooks }
        knownCompletedIds = null
        lastStatusFetchMs = 0L
        refreshStatus(force = true, showIndicator = false)
        finalConnection
    }

    private suspend fun <T> withFailover(block: suspend (ShelfmarkClient) -> T): T {
        val conn = connection.value ?: throw CatalogException("Connect a Shelfmark server first.")
        val routes = listOf(conn.activeRoute) + conn.allRoutes.filter { it.endpoint != conn.normalizedEndpoint }
        var lastError: Exception? = null
        for ((index, route) in routes.withIndex()) {
            val routed = conn.withRoute(route)
            try {
                val result = block(ShelfmarkClient(routed))
                if (route.endpoint != conn.normalizedEndpoint) {
                    store.save(routed)
                }
                return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val eligible = index < routes.lastIndex && e is java.io.IOException && e !is AuthenticationException &&
                    (e !is ShelfmarkHttpException || e.statusCode in setOf(404, 502, 503, 504))
                if (!eligible) throw e
                lastError = e
            }
        }
        throw lastError ?: CatalogException("Could not reach Shelfmark.")
    }

    fun disconnect() {
        store.clear()
        _config.value = null
        _sources.value = emptyList()
        _status.value = ShelfmarkStatusSnapshot()
        _statusError.value = null
        knownCompletedIds = null
        lastStatusFetchMs = 0L
        delayedRefreshJob?.cancel()
        recentBooksBySourceId.clear()
        recentBooksByTitle.clear()
        runCatching { coverDir.deleteRecursively() }
    }

    suspend fun refreshMetadataAndSources() {
        if (connection.value == null) return
        try {
            val (cfg, srcs) = withFailover { c ->
                c.getConfig(useProbe = true) to c.getReleaseSources(useProbe = true)
            }
            _config.value = cfg
            _sources.value = srcs.filter { it.enabled && it.supportsEbooks }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep cached config/sources if server is transiently unreachable.
        }
    }

    suspend fun searchBooks(
        query: String,
        page: Int = 1,
        sort: String = "relevance",
    ): ShelfmarkSearchPage {
        val cfg = _config.value
        val defaultSrc = _sources.value.firstOrNull { it.name == cfg?.defaultReleaseSource } ?: _sources.value.firstOrNull()
        val directMode = cfg?.searchMode.equals("direct", ignoreCase = true) || defaultSrc?.browseResultsAreReleases == true
        return withFailover { c ->
            c.searchBooks(
                query = query,
                page = page,
                limit = 24,
                sort = sort,
                directMode = directMode,
                source = defaultSrc?.name,
            )
        }
    }

    suspend fun getReleases(
        book: ShelfmarkBook,
        source: String?,
        expandSearch: Boolean = false,
    ): ShelfmarkReleasesResult {
        val langs = _config.value?.defaultLanguages.orEmpty()
        return withFailover { c ->
            c.getReleases(book = book, source = source, expandSearch = expandSearch, languages = langs)
        }
    }

    suspend fun queueDownload(book: ShelfmarkBook, release: ShelfmarkRelease) {
        recentBooksBySourceId[release.sourceId] = book
        recentBooksByTitle[normalizeSearch(book.title)] = book
        withFailover { c -> c.queueDownload(book, release) }
        refreshStatus(force = true, showIndicator = false)
    }

    suspend fun refreshStatus(force: Boolean = true, showIndicator: Boolean = false): ShelfmarkStatusSnapshot {
        if (connection.value == null) return ShelfmarkStatusSnapshot()
        val now = System.currentTimeMillis()
        if (!force && lastStatusFetchMs > 0L && now - lastStatusFetchMs < STATUS_CACHE_TTL_MS) {
            return _status.value
        }
        if (showIndicator) _statusRefreshing.value = true
        return try {
            val snapshot = withFailover { c -> c.getStatus() }
            lastStatusFetchMs = System.currentTimeMillis()
            _status.value = snapshot
            _statusError.value = null
            handleCompletionTransitions(snapshot)
            snapshot
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _statusError.value = userMessage(e)
            _status.value
        } finally {
            if (showIndicator) _statusRefreshing.value = false
        }
    }

    suspend fun cancelDownload(downloadId: String) {
        if (connection.value == null) return
        withFailover { c -> c.cancelDownload(downloadId) }
        refreshStatus(force = true, showIndicator = false)
    }

    suspend fun retryDownload(downloadId: String) {
        if (connection.value == null) return
        withFailover { c -> c.retryDownload(downloadId) }
        refreshStatus(force = true, showIndicator = false)
    }

    suspend fun dismissActivity(downloadId: String) {
        if (connection.value == null) return
        withFailover { c -> c.dismissActivity(downloadId) }
        // Optimistically drop the dismissed item immediately so UI reflects dismissal without flicker.
        _status.update { current ->
            ShelfmarkStatusSnapshot(current.items.filterNot { it.id == downloadId })
        }
        refreshStatus(force = true, showIndicator = false)
    }

    suspend fun dismissTerminalItems() {
        val terminal = _status.value.items.filter { it.bucket.isTerminal }
        if (terminal.isEmpty() || connection.value == null) return
        for (item in terminal) {
            runCatching { withFailover { c -> c.dismissActivity(item.id) } }
        }
        refreshStatus(force = true, showIndicator = false)
    }

    fun resolveBookForDownload(item: ShelfmarkDownloadItem): ShelfmarkBook? {
        recentBooksBySourceId[item.id]?.let { return it }
        recentBooksByTitle[normalizeSearch(item.title)]?.let { return it }
        if (!item.provider.isNullOrBlank() && !item.providerId.isNullOrBlank()) {
            return ShelfmarkBook(
                provider = item.provider,
                providerDisplayName = item.provider.replaceFirstChar { it.uppercase() },
                providerId = item.providerId,
                title = item.title,
                authors = if (item.author.isNotBlank()) listOf(item.author) else emptyList(),
                coverUrl = item.previewUrl,
            )
        }
        return null
    }

    suspend fun loadCover(coverUrl: String?): File? {
        val url = coverUrl?.takeIf { it.isNotBlank() } ?: return null
        val c = client() ?: return null
        val key = stableHash("${c.connection.normalizedEndpoint}|$url")
        val target = File(coverDir, "$key.img")
        if (target.isFile && target.length() > 0L) return target

        val deferred = coverMutex.withLock {
            if (target.isFile && target.length() > 0L) return target
            inFlightCovers[key] ?: scope.async(Dispatchers.IO) {
                try {
                    val bytes = c.fetchCoverBytes(url) ?: return@async null
                    if (bytes.isEmpty()) return@async null
                    val tmp = File(coverDir, "$key.tmp")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                    trimCoverCache()
                    target
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } finally {
                    coverMutex.withLock { inFlightCovers.remove(key) }
                }
            }.also { inFlightCovers[key] = it }
        }
        return deferred.await()
    }

    private fun handleCompletionTransitions(snapshot: ShelfmarkStatusSnapshot) {
        val currentCompleted = snapshot.completed.map { it.id }.toSet()
        val previous = knownCompletedIds
        knownCompletedIds = currentCompleted
        if (previous != null && (currentCompleted - previous).isNotEmpty()) {
            // Trigger an immediate OPDS refresh plus a delayed follow-up so CWA finishes PDF conversion.
            onDownloadCompleted()
            delayedRefreshJob?.cancel()
            delayedRefreshJob = scope.launch {
                delay(12_000L)
                onDownloadCompleted()
            }
        }
    }

    private fun trimCoverCache(maxFiles: Int = 120) {
        val files = coverDir.listFiles()?.filter { it.isFile && it.name.endsWith(".img") } ?: return
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxFiles)
            .forEach { runCatching { it.delete() } }
    }

    companion object {
        const val STATUS_CACHE_TTL_MS = 15L * 60L * 1000L

        fun userMessage(error: Throwable): String = when (error) {
            is AuthenticationException -> tr("Shelfmark rejected the API key. Check your SHELFMARK_API_KEY.", "Shelfmark ha rechazado la clave API. Comprueba tu SHELFMARK_API_KEY.")
            is CatalogException -> error.message ?: tr("Shelfmark returned an unexpected error.", "Shelfmark devolvió un error inesperado.")
            is IllegalArgumentException -> error.message ?: tr("Check the Shelfmark address and API key.", "Comprueba la dirección y la clave API de Shelfmark.")
            else -> LibraryRepository.userMessage(error)
        }
    }
}
