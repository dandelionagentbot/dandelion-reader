package app.dandelion.reader.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.core.graphics.createBitmap
import androidx.work.*
import app.dandelion.reader.epub.EpubBook
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.localmanga.AndroidExtensionLoader
import app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID
import app.dandelion.reader.localmanga.LocalChapterPage
import app.dandelion.reader.localmanga.LocalExtensionRepo
import app.dandelion.reader.localmanga.LocalMangaEngine
import app.dandelion.reader.localmanga.MihonInjektBootstrap
import app.dandelion.reader.network.*
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.roundToInt

data class MangaSyncStatus(
    val active: Boolean = false,
    val count: Int = 0,
    val error: String? = null,
    val needsAuthentication: Boolean = false,
)

data class MangaDownloadProgress(
    val completedPages: Int = 0,
    val totalPages: Int = 0,
)

data class MigrationOptions(
    val copyProgress: Boolean = true,
    val copyCategories: Boolean = true,
    val removeOldFromLibrary: Boolean = true,
    val deleteOldLocalDownloads: Boolean = false,
)

data class MigrationPreview(
    val targetSeries: RemoteMangaSeries,
    val targetChapters: List<RemoteMangaChapter>,
)

sealed interface MangaPageSource {
    data class Local(val files: List<File>) : MangaPageSource
    data class Remote(val urls: List<String>) : MangaPageSource
}

class MangaRepository(
    private val context: Context,
    val dao: MangaDao,
    val libraryDao: LibraryDao,
    val store: SecureSuwayomiStore,
    val preferences: Preferences,
    private val scope: CoroutineScope,
    val localEngine: LocalMangaEngine = run {
        val networkHelper = NetworkHelper(context)
        val app = context.applicationContext as? android.app.Application
        if (app != null) MihonInjektBootstrap.ensureInitialized(app, context.applicationContext, networkHelper)
        LocalMangaEngine(File(context.filesDir, "local_manga"), networkHelper, AndroidExtensionLoader(context))
    },
) {
    private val syncMutex = Mutex()
    private val flushMutex = Mutex()
    private val progressMutex = Mutex()
    private val pendingSyncMutex = Mutex()
    private val downloadMutation = Mutex()
    private val mutableServerUpdateStatus = MutableStateFlow(SuwayomiLibraryUpdateStatus())
    val serverUpdateStatus = mutableServerUpdateStatus.asStateFlow()
    private val mutableServerDownloadStatus = MutableStateFlow(SuwayomiServerDownloadStatus())
    val serverDownloadStatus = mutableServerDownloadStatus.asStateFlow()
    private var serverUpdatePollJob: Job? = null
    private var serverDownloadPollJob: Job? = null
    private val pageCacheMutex = Mutex()
    private val reconcileMutex = Mutex()
    @Volatile private var lastReconcileAt = 0L
    private val pageCacheWrittenSinceTrim = AtomicLong(0L)
    private val lastPageCacheTrimAt = AtomicLong(0L)
    private val chapterPageUrlCache = LruCache<String, List<String>>(64)
    private val localChapterPagesCache = LruCache<String, List<LocalChapterPage>>(64)
    private val localComicImageEntriesCache = LruCache<String, List<String>>(32)
    private val comicExtractLocks = ConcurrentHashMap<String, Mutex>()
    private val comicPdfRenderLocks = ConcurrentHashMap<String, Mutex>()
    private val chapterPageFetchesInFlight = ConcurrentHashMap<String, Deferred<List<String>>>()
    private val downloadOwners = HashMap<String, String>()
    private var refreshJob: Job? = null
    private var coverSyncJob: Job? = null
    private val coversInFlight = ConcurrentHashMap.newKeySet<String>()
    private val pageFetchesInFlight = ConcurrentHashMap<String, Deferred<File>>()
    private val browseThumbsInFlight = ConcurrentHashMap<String, Deferred<File?>>()

    val localRepos get() = localEngine.repos

    suspend fun isLocalMode(): Boolean =
        runCatching { preferences.values.first().mangaLocalMode }.getOrDefault(true)

    suspend fun ensureLocalReady() = withContext(Dispatchers.IO) {
        localEngine.ensureLoaded()
        ensureDefaultLocalShelf()
    }

    suspend fun ensureDefaultLocalShelf() = withContext(Dispatchers.IO) {
        if (dao.categories(LOCAL_MANGA_SERVER_ID).isEmpty()) {
            dao.upsertCategories(
                listOf(
                    MangaCategoryEntity(
                        serverId = LOCAL_MANGA_SERVER_ID,
                        id = 0,
                        name = tr("Default", "Predeterminada"),
                        sortOrder = 0,
                        isDefault = true,
                        hidden = false,
                    ),
                ),
            )
        }
    }

    suspend fun addLocalExtensionRepo(rawUrl: String): LocalExtensionRepo = withContext(Dispatchers.IO) {
        localEngine.addRepository(rawUrl)
    }

    suspend fun removeLocalExtensionRepo(repoUrl: String) = withContext(Dispatchers.IO) {
        localEngine.removeRepository(repoUrl)
    }

    private val mutableSync = MutableStateFlow(MangaSyncStatus())
    val sync = mutableSync.asStateFlow()

    private val mutableDownloadProgress = MutableStateFlow<Map<String, MangaDownloadProgress>>(emptyMap())
    val downloadProgress = mutableDownloadProgress.asStateFlow()

    val coverDirectory = File(context.filesDir, "manga_covers").apply { mkdirs() }
    val chaptersDirectory = File(context.filesDir, "manga_chapters").apply { mkdirs() }
    val localComicsDirectory = File(context.filesDir, "local_comics").apply { mkdirs() }
    val pageCacheDirectory = File(context.cacheDir, "manga_page_cache").apply { mkdirs() }
    val browseThumbDirectory = File(context.cacheDir, "manga_browse_thumbs").apply { mkdirs() }
    private val work get() = WorkManager.getInstance(context)

    suspend fun connect(
        routes: List<RouteDraft>,
        authMode: SuwayomiAuthMode,
        username: String,
        password: String,
        bearerToken: String,
        existingId: String? = null,
        name: String = "",
    ): SuwayomiConnection = withContext(Dispatchers.IO) {
        val cleaned = routes.filter { it.address.isNotBlank() }
        require(cleaned.isNotEmpty()) { tr("Enter your Suwayomi server address.", "Introduce la dirección de tu servidor Suwayomi.") }
        val planned = cleaned.map { draft ->
            val url = SuwayomiAddress.normalize(draft.address, draft.allowHttp)
            Triple(draft, url, draft.allowHttp && url.scheme == "http")
        }
        val trimmedUser = username.trim()
        val trimmedToken = bearerToken.trim()
        var validatedRoute: ServerRoute? = null
        var validatedIndex = -1
        var validatedConnection: SuwayomiConnection? = null
        var failure: Exception? = null

        for ((index, entry) in planned.withIndex()) {
            val (_, url, allowHttp) = entry
            val httpClient = if (index < planned.lastIndex) TrustedHttp.probeClient else TrustedHttp.baseClient
            val tentative = SuwayomiConnection(
                endpoint = url.toString().trimEnd('/'),
                authMode = authMode,
                username = trimmedUser,
                password = password,
                bearerToken = if (authMode == SuwayomiAuthMode.BEARER) trimmedToken else "",
                allowHttp = allowHttp,
            )
            try {
                val suwayomi = SuwayomiClient(tentative, httpClient)
                suwayomi.aboutServer()
                validatedRoute = ServerRoute(url.toString().trimEnd('/'), allowHttp)
                validatedIndex = index
                validatedConnection = suwayomi.connection
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthenticationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }
        val active = validatedRoute ?: throw (failure ?: CatalogException("Could not connect to Suwayomi-Server."))
        val finalRoutes = planned.mapIndexed { index, (_, url, allowHttp) ->
            if (index == validatedIndex) active
            else ServerRoute(url.toString().trimEnd('/'), allowHttp)
        }.distinctBy { it.endpoint }

        val serverId = existingId ?: run {
            val candidateId = stableHash("suwayomi:${active.endpoint.trimEnd('/')}")
            if (store.servers.value.any { it.id == candidateId }) java.util.UUID.randomUUID().toString()
            else candidateId
        }
        val connection = SuwayomiConnection(
            endpoint = active.endpoint,
            authMode = authMode,
            username = trimmedUser,
            password = password,
            bearerToken = validatedConnection?.bearerToken ?: if (authMode == SuwayomiAuthMode.BEARER) trimmedToken else "",
            refreshToken = validatedConnection?.refreshToken.orEmpty(),
            allowHttp = active.allowHttp,
            id = serverId,
            name = name.trim(),
            routes = finalRoutes,
        )
        refreshJob?.cancelAndJoin()
        coverSyncJob?.cancel()
        store.save(connection)
        connection
    }

    suspend fun selectServer(serverId: String) = withContext(Dispatchers.IO) {
        refreshJob?.cancelAndJoin()
        coverSyncJob?.cancel()
        mutableSync.value = MangaSyncStatus()
        store.select(serverId)
    }

    suspend fun testConnection(
        routes: List<RouteDraft>,
        authMode: SuwayomiAuthMode,
        username: String,
        password: String,
        bearerToken: String,
    ): String = withContext(Dispatchers.IO) {
        val cleaned = routes.filter { it.address.isNotBlank() }
        require(cleaned.isNotEmpty()) { tr("Enter your Suwayomi server address.", "Introduce la dirección de tu servidor Suwayomi.") }
        val normalizedRoutes = cleaned.map { draft ->
            val url = SuwayomiAddress.normalize(draft.address, draft.allowHttp)
            ServerRoute(url.toString().trimEnd('/'), draft.allowHttp && !url.isHttps)
        }.distinctBy { it.endpoint }
        var reachable = 0
        var info: SuwayomiServerInfo? = null
        var failure: Exception? = null
        for (route in normalizedRoutes) {
            val candidate = SuwayomiConnection(
                endpoint = route.endpoint,
                authMode = authMode,
                username = username.trim(),
                password = password,
                bearerToken = bearerToken.trim(),
                allowHttp = route.allowHttp,
                routes = normalizedRoutes,
            )
            try {
                val about = SuwayomiClient(candidate, TrustedHttp.probeClient).aboutServer()
                reachable++
                if (info == null) info = about
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthenticationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }
        if (reachable == 0) throw (failure ?: CatalogException("Could not reach Suwayomi-Server."))
        val ver = info?.version?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        if (normalizedRoutes.size > 1) "Connected ($reachable of ${normalizedRoutes.size} routes)$ver" else "Connected to ${info?.name ?: "Suwayomi"}$ver"
    }

    suspend fun removeServer(serverId: String) = withContext(Dispatchers.IO) {
        refreshJob?.cancelAndJoin()
        coverSyncJob?.cancel()
        mutableSync.value = MangaSyncStatus()
        val seriesList = dao.allSeriesForServer(serverId)
        for (series in seriesList) {
            deleteSeriesDownloads(series.id)
            series.coverPath?.let { File(it).delete() }
        }
        dao.deletePendingSyncsForServer(serverId)
        dao.deleteChaptersForServer(serverId)
        dao.deleteCrossRefsForServer(serverId)
        dao.deleteSeriesForServer(serverId)
        dao.deleteCategoriesForServer(serverId)
        store.remove(serverId)
    }

    suspend fun <T> withFailover(
        connection: SuwayomiConnection,
        block: suspend (SuwayomiConnection, SuwayomiClient) -> T,
    ): T {
        val routes = connection.orderedRoutes()
        var lastError: Exception? = null
        for ((index, route) in routes.withIndex()) {
            val routed = connection.withRoute(route)
            val httpClient = if (index < routes.lastIndex) TrustedHttp.failoverClient else TrustedHttp.baseClient
            val client = SuwayomiClient(
                connection = routed,
                client = httpClient,
                onTokensRefreshed = { access, refresh ->
                    store.updateTokens(connection.id, access, refresh)
                },
            )
            try {
                val result = block(client.connection, client)
                if (route.endpoint != connection.endpoint) {
                    store.updateActiveRoute(connection.id, route)
                }
                return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val canFailover = index < routes.lastIndex && isFailoverEligible(e)
                if (!canFailover) throw e
                lastError = e
            }
        }
        throw lastError ?: CatalogException("Could not reach any route for your Suwayomi server.")
    }

    private fun isFailoverEligible(error: Exception): Boolean =
        error is IOException &&
            error !is AuthenticationException &&
            error !is InsufficientStorageException &&
            (error !is CatalogException || isTransientSuwayomiError(error))

    private fun isTransientSuwayomiError(error: CatalogException): Boolean {
        val msg = error.message.orEmpty()
        return msg.contains("HTTP 502") || msg.contains("HTTP 503") || msg.contains("HTTP 504") ||
            msg.contains("not found", ignoreCase = true) || msg.contains("invalid JSON", ignoreCase = true)
    }

    @Synchronized fun refreshLibrary(userInitiated: Boolean = false, categoryId: Int? = null) {
        if (refreshJob?.isActive == true || mutableSync.value.active) return
        mutableSync.value = MangaSyncStatus(active = true)
        refreshJob = scope.launch {
            try {
                val local = isLocalMode()
                if (local) {
                    val notify = userInitiated && runCatching { preferences.values.first().mangaNotifyNewChapters }.getOrDefault(false)
                    refreshLocalLibraryFromSources(categoryId = categoryId, notifyOnFinish = notify)
                } else {
                    val connection = store.connection.value
                    if (connection == null) {
                        val folders = withContext(Dispatchers.IO) { libraryDao.localFolders(LOCAL_FOLDER_SCOPE_MANGA) }
                        if (folders.isNotEmpty()) {
                            scanLocalComicFolders()
                        }
                        return@launch
                    }
                    val prefs = runCatching { preferences.values.first() }.getOrElse { AppPreferences() }
                    val notify = userInitiated && prefs.mangaNotifyNewChapters
                    if (userInitiated && prefs.mangaPullUpdatesServer) {
                        withFailover(connection) { _, client ->
                            client.triggerLibraryUpdate(categoryId?.let { listOf(it) })
                        }
                        val initialStatus = runCatching { fetchLibraryUpdateStatus() }.getOrElse {
                            SuwayomiLibraryUpdateStatus(isRunning = true)
                        }
                        mutableServerUpdateStatus.value = initialStatus
                        synchronizeLibrary(awaitCovers = false)
                        if (initialStatus.isRunning) {
                            pollServerLibraryUpdateUntilDone(notifyOnFinish = notify)
                        } else if (notify) {
                            runCatching { refreshUpdates(notifyIfNew = true) }
                        }
                    } else {
                        synchronizeLibrary(awaitCovers = false)
                        if (notify) {
                            runCatching { refreshUpdates(notifyIfNew = true) }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                mutableSync.value = MangaSyncStatus(
                    active = false,
                    error = if (t is Exception) LibraryRepository.userMessage(t) else "Could not refresh library.",
                    needsAuthentication = t is AuthenticationException,
                )
            } finally {
                if (mutableSync.value.active) mutableSync.value = MangaSyncStatus()
            }
        }
    }

    suspend fun refreshLocalLibraryFromSources(
        categoryId: Int? = null,
        notifyOnFinish: Boolean = false,
    ): Int = syncMutex.withLock {
        mutableSync.value = MangaSyncStatus(active = true)
        try {
            withContext(Dispatchers.IO) {
                ensureLocalReady()
                val comicFolders = libraryDao.localFolders(LOCAL_FOLDER_SCOPE_MANGA)
                val folderScanResult = if (comicFolders.isNotEmpty()) {
                    try {
                        Result.success(scanLocalComicFoldersLocked(comicFolders))
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Result.failure<LocalFolderScanSummary>(t)
                    }
                } else null
                val folderError = folderScanResult?.exceptionOrNull()?.message
                    ?: folderScanResult?.getOrNull()?.folderErrors?.firstOrNull()

                val allInLib = dao.allSeriesForServer(LOCAL_MANGA_SERVER_ID).filter { it.inLibrary }
                val targets = if (categoryId != null) {
                    allInLib.filter { s -> categoryId in dao.seriesCategoryIds(s.id) }
                } else {
                    allInLib
                }
                if (targets.isEmpty()) {
                    preferences.mangaSynced(LOCAL_MANGA_SERVER_ID)
                    mutableSync.value = MangaSyncStatus(
                        active = false,
                        count = folderScanResult?.getOrNull()?.totalMatchedFiles ?: 0,
                        error = folderError,
                    )
                    mutableServerUpdateStatus.value = SuwayomiLibraryUpdateStatus()
                    return@withContext folderScanResult?.getOrNull()?.booksAdded ?: 0
                }

                val finished = AtomicInteger(0)
                val failed = AtomicInteger(0)
                val total = targets.size
                val newlyDetected = java.util.Collections.synchronizedList(ArrayList<NewChapterNotificationItem>())
                mutableServerUpdateStatus.value = SuwayomiLibraryUpdateStatus(
                    isRunning = true,
                    totalJobs = total,
                    finishedJobs = 0,
                    failedJobs = 0,
                )

                val sem = Semaphore(3)
                coroutineScope {
                    for (series in targets) {
                        launch(Dispatchers.IO) {
                            sem.withPermit {
                                currentCoroutineContext().ensureActive()
                                try {
                                    val added = refreshLocalSeriesDetailInternal(series).second
                                    if (added.isNotEmpty()) newlyDetected.addAll(added)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Throwable) {
                                    failed.incrementAndGet()
                                } finally {
                                    val done = finished.incrementAndGet()
                                    mutableServerUpdateStatus.value = SuwayomiLibraryUpdateStatus(
                                        isRunning = done < total,
                                        totalJobs = total,
                                        finishedJobs = done,
                                        failedJobs = failed.get(),
                                    )
                                }
                            }
                        }
                    }
                }

                mutableServerUpdateStatus.value = SuwayomiLibraryUpdateStatus()
                preferences.mangaSynced(LOCAL_MANGA_SERVER_ID)
                mutableSync.value = MangaSyncStatus(active = false, count = targets.size)

                val snapshot = ArrayList(newlyDetected)
                if (notifyOnFinish && snapshot.isNotEmpty() && snapshot.size <= 25) {
                    val notifyEnabled = runCatching { preferences.values.first().mangaNotifyNewChapters }.getOrDefault(false)
                    if (notifyEnabled) {
                        MangaUpdateNotifier.notifyNewChapters(context, snapshot)
                    }
                }
                snapshot.size
            }
        } catch (e: CancellationException) {
            mutableServerUpdateStatus.value = SuwayomiLibraryUpdateStatus()
            mutableSync.value = MangaSyncStatus()
            throw e
        } catch (t: Throwable) {
            mutableServerUpdateStatus.value = SuwayomiLibraryUpdateStatus()
            mutableSync.value = MangaSyncStatus(
                active = false,
                error = if (t is Exception) LibraryRepository.userMessage(t) else "Could not check sources for updates.",
            )
            0
        }
    }

    suspend fun synchronizeLibrary(awaitCovers: Boolean = false) = syncMutex.withLock {
        val connection = store.connection.value
        val comicFolders = withContext(Dispatchers.IO) { libraryDao.localFolders(LOCAL_FOLDER_SCOPE_MANGA) }
        if (connection == null && comicFolders.isEmpty()) {
            if (mutableSync.value.active) mutableSync.value = MangaSyncStatus()
            return@withLock
        }
        mutableSync.value = MangaSyncStatus(active = true)
        try {
            withContext(Dispatchers.IO) {
                val folderScanDeferred = if (comicFolders.isNotEmpty()) {
                    async {
                        try {
                            Result.success(scanLocalComicFoldersLocked(comicFolders))
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            Result.failure<LocalFolderScanSummary>(t)
                        }
                    }
                } else null

                if (connection == null) {
                    val folderRes = folderScanDeferred?.await()
                    val folderSummary = folderRes?.getOrNull()
                    val folderErr = folderRes?.exceptionOrNull()?.let { if (it is Exception) LibraryRepository.userMessage(it) else it.message }
                        ?: folderSummary?.folderErrors?.firstOrNull()
                    mutableSync.value = MangaSyncStatus(
                        active = false,
                        count = folderSummary?.totalMatchedFiles ?: 0,
                        error = folderErr,
                    )
                    return@withContext
                }

                var suwayomiErr: String? = null
                var suwayomiNeedsAuth = false
                var seriesCount = 0
                var coverJob: Job? = null
                try {
                    flushPendingSyncInternal(connection)
                    val existingCategories = dao.categories(connection.id).associateBy { it.id }
                    val existingSeries = dao.allSeriesForServer(connection.id).associateBy { it.id }
                    val localDownloadedCounts = dao.allLocalChapters()
                        .filter { it.localState == MangaChapterEntity.READY }
                        .groupingBy { it.seriesId }
                        .eachCount()

                    val (client, remoteCategories, remoteSeries) = withFailover(connection) { _, suwayomi ->
                        val cats = suwayomi.fetchCategories()
                        val mangas = suwayomi.fetchLibraryMangas(pageSize = 200)
                        Triple(suwayomi, cats, mangas)
                    }

                    val categoryEntities = remoteCategories.map { cat ->
                        MangaCategoryEntity(
                            serverId = connection.id,
                            id = cat.id,
                            name = cat.name,
                            sortOrder = cat.order,
                            isDefault = cat.isDefault,
                            hidden = existingCategories[cat.id]?.hidden ?: false,
                        )
                    }
                    if (categoryEntities.isNotEmpty()) {
                        dao.upsertCategories(categoryEntities)
                        dao.pruneCategoriesSafe(connection.id, categoryEntities.map { it.id })
                    }

                    val seriesEntities = ArrayList<MangaSeriesEntity>(remoteSeries.size)
                    val crossRefs = ArrayList<MangaCategoryCrossRef>(remoteSeries.size * 2)
                    for (remote in remoteSeries) {
                        val sid = mangaSeriesId(connection.id, remote.remoteId)
                        val old = existingSeries[sid]
                        val existingCover = old?.coverPath?.takeIf { File(it).isFile }
                        val localDl = localDownloadedCounts[sid] ?: 0
                        val entity = MangaSeriesEntity(
                            id = sid,
                            serverId = connection.id,
                            remoteId = remote.remoteId,
                            title = remote.title,
                            author = remote.author,
                            artist = remote.artist,
                            description = remote.description,
                            status = remote.status,
                            genresJson = encodeGenresJson(remote.genres),
                            sourceId = remote.sourceId,
                            sourceName = remote.sourceName,
                            thumbnailUrl = remote.thumbnailUrl,
                            coverPath = existingCover,
                            inLibrary = true,
                            unreadCount = remote.unreadCount,
                            downloadedCount = localDl,
                            totalChapters = remote.totalChapters,
                            lastReadAt = maxOf(remote.lastReadAt, old?.lastReadAt ?: 0L),
                            latestChapterAt = maxOf(remote.latestChapterAt, old?.latestChapterAt ?: 0L),
                            preferredReaderMode = old?.preferredReaderMode,
                            searchText = buildMangaSearchText(remote.title, remote.author, remote.artist, remote.genres, remote.sourceName),
                        )
                        seriesEntities += entity
                        val catIds = if (remote.categoryIds.isNotEmpty()) remote.categoryIds
                        else listOfNotNull(categoryEntities.firstOrNull { it.isDefault }?.id)
                        for (catId in catIds.distinct()) {
                            crossRefs += MangaCategoryCrossRef(sid, catId)
                        }
                    }

                    if (seriesEntities.isNotEmpty()) {
                        dao.upsertSeries(seriesEntities)
                        dao.markRemovedFromLibrarySafe(connection.id, seriesEntities.map { it.id })
                        dao.replaceSeriesCrossRefs(seriesEntities.map { it.id }, crossRefs)
                    } else {
                        dao.clearLibraryFlags(connection.id)
                    }

                    preferences.mangaSynced(connection.id)
                    seriesCount = seriesEntities.size
                    val needCovers = seriesEntities.filter { it.thumbnailUrl != null && it.coverPath != coverFile(it).path }
                    coverJob = scheduleCoverSync(client, needCovers)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    suwayomiErr = if (t is Exception) LibraryRepository.userMessage(t) else "Could not refresh Suwayomi library."
                    suwayomiNeedsAuth = t is AuthenticationException
                }

                val folderRes = folderScanDeferred?.await()
                val folderSummary = folderRes?.getOrNull()
                val folderErr = folderRes?.exceptionOrNull()?.let { if (it is Exception) LibraryRepository.userMessage(it) else it.message }
                    ?: folderSummary?.folderErrors?.firstOrNull()

                mutableSync.value = MangaSyncStatus(
                    active = false,
                    count = seriesCount + (folderSummary?.totalMatchedFiles ?: 0),
                    error = suwayomiErr ?: folderErr,
                    needsAuthentication = suwayomiNeedsAuth,
                )
                if (awaitCovers) coverJob?.join()
            }
        } catch (e: CancellationException) {
            mutableSync.value = MangaSyncStatus()
            throw e
        } catch (t: Throwable) {
            mutableSync.value = MangaSyncStatus(
                active = false,
                error = if (t is Exception) LibraryRepository.userMessage(t) else "Could not refresh Suwayomi library.",
                needsAuthentication = t is AuthenticationException,
            )
        }
    }

    suspend fun triggerServerLibraryUpdate(categoryId: Int? = null, notifyOnFinish: Boolean = false) = withContext(Dispatchers.IO) {
        if (isLocalMode()) {
            refreshLocalLibraryFromSources(categoryId = categoryId, notifyOnFinish = notifyOnFinish)
            return@withContext
        }
        val connection = store.connection.value ?: return@withContext
        withFailover(connection) { _, client ->
            client.triggerLibraryUpdate(categoryId?.let { listOf(it) })
        }
        val initialStatus = runCatching { fetchLibraryUpdateStatus() }.getOrElse {
            SuwayomiLibraryUpdateStatus(isRunning = true)
        }
        mutableServerUpdateStatus.value = initialStatus
        if (initialStatus.isRunning) {
            pollServerLibraryUpdateUntilDone(notifyOnFinish)
        } else {
            synchronizeLibrary(awaitCovers = false)
            runCatching { refreshUpdates(notifyIfNew = notifyOnFinish) }
        }
    }

    suspend fun fetchLibraryUpdateStatus(): SuwayomiLibraryUpdateStatus = withContext(Dispatchers.IO) {
        val connection = store.connection.value ?: return@withContext SuwayomiLibraryUpdateStatus()
        val status = withFailover(connection) { _, client -> client.fetchLibraryUpdateStatus() }
        mutableServerUpdateStatus.value = status
        status
    }

    private fun pollServerLibraryUpdateUntilDone(notifyOnFinish: Boolean) {
        serverUpdatePollJob?.cancel()
        serverUpdatePollJob = scope.launch(Dispatchers.IO) {
            var completedNormally = false
            try {
                repeat(45) {
                    delay(2_000L)
                    val status = runCatching { fetchLibraryUpdateStatus() }.getOrNull() ?: return@launch
                    if (!status.isRunning) {
                        completedNormally = true
                        synchronizeLibrary(awaitCovers = false)
                        runCatching { refreshUpdates(notifyIfNew = notifyOnFinish) }
                        return@launch
                    }
                }
            } finally {
                if (!completedNormally && mutableServerUpdateStatus.value.isRunning) {
                    val finalStatus = withContext(NonCancellable) {
                        runCatching { fetchLibraryUpdateStatus() }.getOrNull()
                    }
                    if (finalStatus == null || finalStatus.isRunning) {
                        mutableServerUpdateStatus.value = SuwayomiLibraryUpdateStatus()
                    }
                }
            }
        }
    }

    suspend fun fetchServerDownloadStatus(): SuwayomiServerDownloadStatus = withContext(Dispatchers.IO) {
        if (isLocalMode()) return@withContext SuwayomiServerDownloadStatus()
        val connection = store.connection.value ?: return@withContext SuwayomiServerDownloadStatus()
        val status = withFailover(connection) { _, client -> client.fetchDownloadStatus() }
        mutableServerDownloadStatus.value = status
        status
    }

    suspend fun startServerDownloader(): SuwayomiServerDownloadStatus = withContext(Dispatchers.IO) {
        if (isLocalMode()) return@withContext SuwayomiServerDownloadStatus()
        val connection = store.connection.value ?: return@withContext SuwayomiServerDownloadStatus()
        withFailover(connection) { _, client -> client.startServerDownloader() }
        fetchServerDownloadStatus().also { if (it.queue.isNotEmpty()) pollServerDownloadsBriefly(null) }
    }

    suspend fun stopServerDownloader(): SuwayomiServerDownloadStatus = withContext(Dispatchers.IO) {
        if (isLocalMode()) return@withContext SuwayomiServerDownloadStatus()
        val connection = store.connection.value ?: return@withContext SuwayomiServerDownloadStatus()
        withFailover(connection) { _, client -> client.stopServerDownloader() }
        fetchServerDownloadStatus()
    }

    suspend fun clearServerDownloader(): SuwayomiServerDownloadStatus = withContext(Dispatchers.IO) {
        if (isLocalMode()) return@withContext SuwayomiServerDownloadStatus()
        val connection = store.connection.value ?: return@withContext SuwayomiServerDownloadStatus()
        withFailover(connection) { _, client -> client.clearServerDownloader() }
        fetchServerDownloadStatus()
    }

    suspend fun dequeueServerDownloads(chapterRemoteIds: List<Int>): SuwayomiServerDownloadStatus = withContext(Dispatchers.IO) {
        if (isLocalMode()) return@withContext SuwayomiServerDownloadStatus()
        val connection = store.connection.value ?: return@withContext SuwayomiServerDownloadStatus()
        withFailover(connection) { _, client -> client.dequeueServerDownloads(chapterRemoteIds) }
        fetchServerDownloadStatus()
    }

    private fun pollServerDownloadsBriefly(seriesIdToRefresh: String?) {
        serverDownloadPollJob?.cancel()
        serverDownloadPollJob = scope.launch(Dispatchers.IO) {
            repeat(30) {
                delay(2_500L)
                val status = runCatching { fetchServerDownloadStatus() }.getOrNull() ?: return@launch
                if (status.queue.isEmpty() || !status.isRunning) {
                    if (seriesIdToRefresh != null) {
                        runCatching { refreshSeriesDetail(seriesIdToRefresh, refreshOnline = false) }
                    }
                    return@launch
                }
            }
        }
    }

    suspend fun refreshUpdates(notifyIfNew: Boolean = true): Int = withContext(Dispatchers.IO) {
        if (isLocalMode()) {
            return@withContext refreshLocalLibraryFromSources(categoryId = null, notifyOnFinish = notifyIfNew)
        }
        val connection = store.connection.value ?: return@withContext 0
        val existingChapterIds = dao.allChapterIdsForServer(connection.id).toSet()
        val updates = withFailover(connection) { _, client ->
            client.fetchRecentUpdates(limit = 120)
        }
        val librarySeries = dao.allSeriesForServer(connection.id).filter { it.inLibrary }.associateBy { it.id }
        val pendingByChapter = dao.pendingSyncs(connection.id).associateBy { it.chapterId }
        val chaptersToUpsert = ArrayList<MangaChapterEntity>(updates.size)
        val newlyDetected = ArrayList<NewChapterNotificationItem>()
        for (update in updates) {
            val sid = mangaSeriesId(connection.id, update.chapter.mangaRemoteId)
            val series = librarySeries[sid] ?: continue
            val cid = mangaChapterId(connection.id, update.chapter.remoteId)
            val existing = dao.chapter(cid)
            val pending = pendingByChapter[cid]
            val merged = mergeChapterEntity(cid, sid, update.chapter, existing, pending)
            chaptersToUpsert += merged
            if (existingChapterIds.size >= 3 && cid !in existingChapterIds && !merged.isRead) {
                newlyDetected += NewChapterNotificationItem(
                    seriesId = sid,
                    seriesTitle = series.title.ifBlank { update.mangaTitle },
                    chapterId = cid,
                    chapterName = merged.name,
                )
            }
        }
        if (chaptersToUpsert.isNotEmpty()) {
            dao.upsertChapters(chaptersToUpsert)
        }
        if (notifyIfNew && newlyDetected.isNotEmpty() && newlyDetected.size <= 25) {
            val notifyEnabled = preferences.values.first().mangaNotifyNewChapters
            if (notifyEnabled) {
                MangaUpdateNotifier.notifyNewChapters(context, newlyDetected)
            }
        }
        chaptersToUpsert.size
    }

    suspend fun refreshSeriesDetail(seriesId: String, refreshOnline: Boolean = false): MangaSeriesEntity? =
        withContext(Dispatchers.IO) {
            val current = dao.series(seriesId) ?: return@withContext null
            if (current.isLocalComic) return@withContext current
            if (current.isLocalManga) {
                if (!refreshOnline && dao.chapters(seriesId).isNotEmpty()) {
                    if (current.thumbnailUrl != null && current.coverPath == null) {
                        scope.launch(Dispatchers.IO) { cacheLocalCover(current) }
                    }
                    return@withContext current
                }
                return@withContext refreshLocalSeriesDetailInternal(current).first
            }
            val connection = store.connection.value ?: return@withContext current
            val (client, detail, remoteChapters) = withFailover(connection) { _, suwayomi ->
                val (d, chs) = suwayomi.fetchMangaAndChapters(current.remoteId, refreshOnline = refreshOnline)
                Triple(suwayomi, d, chs)
            }
            val existingChapters = dao.chapters(seriesId).associateBy { it.id }
            val pendingByChapter = dao.pendingSyncs(connection.id).associateBy { it.chapterId }
            val mergedChapters = remoteChapters.map { ch ->
                val cid = mangaChapterId(connection.id, ch.remoteId)
                mergeChapterEntity(cid, seriesId, ch, existingChapters[cid], pendingByChapter[cid])
            }
            if (mergedChapters.isNotEmpty()) {
                dao.upsertChapters(mergedChapters)
                val remoteIds = mergedChapters.mapTo(HashSet()) { it.id }
                for ((oldId, oldCh) in existingChapters) {
                    if (oldId !in remoteIds && oldCh.localState == MangaChapterEntity.NONE) {
                        dao.deleteChapter(oldId)
                    }
                }
            }
            val unread = mergedChapters.count { !it.isRead }
            val localDl = mergedChapters.count { it.localState == MangaChapterEntity.READY }
            val latestUpload = mergedChapters.maxOfOrNull { maxOf(it.uploadDate, it.fetchedAt) } ?: detail.latestChapterAt
            val lastRead = maxOf(
                detail.lastReadAt,
                current.lastReadAt,
                mergedChapters.maxOfOrNull { it.lastReadAt } ?: 0L,
            )
            val thumbnailChanged = detail.thumbnailUrl != null && detail.thumbnailUrl != current.thumbnailUrl
            val updated = current.copy(
                title = detail.title,
                author = detail.author,
                artist = detail.artist,
                description = detail.description,
                status = detail.status,
                genresJson = encodeGenresJson(detail.genres),
                sourceId = detail.sourceId.ifBlank { current.sourceId },
                sourceName = detail.sourceName.ifBlank { current.sourceName },
                thumbnailUrl = detail.thumbnailUrl ?: current.thumbnailUrl,
                inLibrary = detail.inLibrary,
                unreadCount = if (mergedChapters.isNotEmpty()) unread else detail.unreadCount,
                downloadedCount = localDl,
                totalChapters = if (mergedChapters.isNotEmpty()) mergedChapters.size else detail.totalChapters,
                lastReadAt = lastRead,
                latestChapterAt = maxOf(latestUpload, current.latestChapterAt),
                searchText = buildMangaSearchText(
                    detail.title,
                    detail.author,
                    detail.artist,
                    detail.genres,
                    detail.sourceName.ifBlank { current.sourceName },
                ),
            )
            dao.upsertSingleSeries(updated)
            if (detail.categoryIds.isNotEmpty()) {
                dao.replaceSeriesCrossRefs(
                    listOf(seriesId),
                    detail.categoryIds.distinct().map { MangaCategoryCrossRef(seriesId, it) },
                )
            }
            if (updated.thumbnailUrl != null && (updated.coverPath == null || thumbnailChanged || updated.coverPath != coverFile(updated).path)) {
                scope.launch(Dispatchers.IO) { cacheCover(client, updated) }
            }
            updated
        }

    private suspend fun refreshLocalSeriesDetailInternal(
        current: MangaSeriesEntity,
    ): Pair<MangaSeriesEntity, List<NewChapterNotificationItem>> {
        val (detail, remoteChapters) = localEngine.fetchMangaDetailAndChapters(
            sourceId = current.sourceId,
            mangaUrl = current.remoteUrl,
            fallbackTitle = current.title,
        )
        val existingChapters = dao.chapters(current.id)
        val existingById = existingChapters.associateBy { it.id }
        val existingByUrl = existingChapters.filter { it.remoteUrl.isNotBlank() }.associateBy { it.remoteUrl }
        val hadChaptersBefore = existingChapters.isNotEmpty()
        val newlyAdded = ArrayList<NewChapterNotificationItem>()

        val mergedChapters = remoteChapters.map { ch ->
            val cid = mangaChapterId(LOCAL_MANGA_SERVER_ID, ch.remoteId)
            val existing = existingById[cid] ?: ch.url.takeIf { it.isNotBlank() }?.let { existingByUrl[it] }
            val effectiveId = existing?.id ?: cid
            val entity = MangaChapterEntity(
                id = effectiveId,
                seriesId = current.id,
                remoteId = existing?.remoteId ?: ch.remoteId,
                name = ch.name,
                chapterNumber = ch.chapterNumber,
                scanlator = ch.scanlator,
                uploadDate = ch.uploadDate,
                fetchedAt = existing?.fetchedAt?.takeIf { it > 0L } ?: ch.fetchedAt,
                pageCount = maxOf(ch.pageCount, existing?.pageCount ?: 0),
                isRead = existing?.isRead ?: false,
                isBookmarked = existing?.isBookmarked ?: false,
                lastPageRead = existing?.lastPageRead ?: 0,
                lastReadAt = existing?.lastReadAt ?: 0L,
                localState = existing?.localState ?: MangaChapterEntity.NONE,
                localPath = existing?.localPath,
                localBytes = existing?.localBytes ?: 0L,
                serverDownloaded = false,
                sourceOrder = ch.sourceOrder,
                remoteUrl = ch.url.ifBlank { existing?.remoteUrl.orEmpty() },
            )
            if (hadChaptersBefore && existing == null && !entity.isRead) {
                newlyAdded += NewChapterNotificationItem(
                    seriesId = current.id,
                    seriesTitle = detail.title.ifBlank { current.title },
                    chapterId = entity.id,
                    chapterName = entity.name,
                )
            }
            entity
        }
        if (mergedChapters.isNotEmpty()) {
            dao.upsertChapters(mergedChapters)
            val activeIds = mergedChapters.mapTo(HashSet()) { it.id }
            for (oldCh in existingChapters) {
                if (oldCh.id !in activeIds && oldCh.localState == MangaChapterEntity.NONE) {
                    dao.deleteChapter(oldCh.id)
                }
            }
        }
        val unread = mergedChapters.count { !it.isRead }
        val localDl = mergedChapters.count { it.localState == MangaChapterEntity.READY }
        val latestUpload = mergedChapters.maxOfOrNull { maxOf(it.uploadDate, it.fetchedAt) } ?: detail.latestChapterAt
        val lastRead = maxOf(current.lastReadAt, mergedChapters.maxOfOrNull { it.lastReadAt } ?: 0L)
        val resolvedTitle = detail.title.ifBlank { current.title }
        val resolvedAuthor = detail.author.ifBlank { current.author }
        val resolvedArtist = detail.artist.ifBlank { current.artist }
        val resolvedGenres = detail.genres.ifEmpty { current.genres }
        val resolvedSourceName = detail.sourceName.ifBlank { current.sourceName }
        val nextThumb = detail.thumbnailUrl ?: current.thumbnailUrl
        val thumbChanged = nextThumb != null && nextThumb != current.thumbnailUrl
        val updated = current.copy(
            title = resolvedTitle,
            author = resolvedAuthor,
            artist = resolvedArtist,
            description = detail.description.ifBlank { current.description },
            status = if (detail.status != "UNKNOWN") detail.status else current.status,
            genresJson = encodeGenresJson(resolvedGenres),
            sourceId = detail.sourceId.ifBlank { current.sourceId },
            sourceName = resolvedSourceName,
            thumbnailUrl = nextThumb,
            unreadCount = if (mergedChapters.isNotEmpty()) unread else current.unreadCount,
            downloadedCount = localDl,
            totalChapters = if (mergedChapters.isNotEmpty()) mergedChapters.size else current.totalChapters,
            lastReadAt = lastRead,
            latestChapterAt = maxOf(latestUpload, current.latestChapterAt),
            searchText = buildMangaSearchText(resolvedTitle, resolvedAuthor, resolvedArtist, resolvedGenres, resolvedSourceName),
            remoteUrl = detail.url.ifBlank { current.remoteUrl },
        )
        dao.upsertSingleSeries(updated)
        if (updated.thumbnailUrl != null && (updated.coverPath == null || thumbChanged || updated.coverPath != coverFile(updated).path)) {
            scope.launch(Dispatchers.IO) { cacheLocalCover(updated) }
        }
        return updated to newlyAdded
    }

    suspend fun ensureRemoteSeriesSaved(remote: RemoteMangaSeries): MangaSeriesEntity = withContext(Dispatchers.IO) {
        val local = isLocalMode()
        val scopeServerId = if (local) LOCAL_MANGA_SERVER_ID else {
            store.connection.value?.id ?: throw CatalogException("No Suwayomi server connected.")
        }
        val sid = mangaSeriesId(scopeServerId, remote.remoteId)
        val existing = dao.series(sid)
        val entity = existing?.copy(
            title = remote.title.ifBlank { existing.title },
            author = remote.author.ifBlank { existing.author },
            artist = remote.artist.ifBlank { existing.artist },
            status = if (remote.status != "UNKNOWN") remote.status else existing.status,
            sourceId = remote.sourceId.ifBlank { existing.sourceId },
            sourceName = remote.sourceName.ifBlank { existing.sourceName },
            thumbnailUrl = remote.thumbnailUrl ?: existing.thumbnailUrl,
            inLibrary = remote.inLibrary || existing.inLibrary,
            remoteUrl = remote.url.ifBlank { existing.remoteUrl },
        ) ?: MangaSeriesEntity(
            id = sid,
            serverId = scopeServerId,
            remoteId = remote.remoteId,
            title = remote.title,
            author = remote.author,
            artist = remote.artist,
            description = remote.description,
            status = remote.status,
            genresJson = encodeGenresJson(remote.genres),
            sourceId = remote.sourceId,
            sourceName = remote.sourceName,
            thumbnailUrl = remote.thumbnailUrl,
            inLibrary = remote.inLibrary,
            unreadCount = remote.unreadCount,
            totalChapters = remote.totalChapters,
            searchText = buildMangaSearchText(remote.title, remote.author, remote.artist, remote.genres, remote.sourceName),
            remoteUrl = remote.url,
        )
        dao.upsertSingleSeries(entity)
        entity
    }

    suspend fun setSeriesInLibrary(
        seriesId: String,
        inLibrary: Boolean,
        categoryIds: Set<Int>? = null,
    ) = withContext(Dispatchers.IO) {
        val series = dao.series(seriesId) ?: return@withContext
        if (series.isLocalComic) {
            if (!inLibrary) removeLocalComicSeries(seriesId)
            return@withContext
        }
        if (series.isLocalManga) {
            ensureDefaultLocalShelf()
            dao.setInLibrary(seriesId, inLibrary)
            if (inLibrary) {
                val chosen = categoryIds?.takeIf { it.isNotEmpty() }
                    ?: dao.categories(LOCAL_MANGA_SERVER_ID).firstOrNull { it.isDefault }?.let { setOf(it.id) }
                    ?: emptySet()
                dao.deleteCrossRefsForSeries(seriesId)
                if (chosen.isNotEmpty()) {
                    dao.upsertCategoryCrossRefs(chosen.map { MangaCategoryCrossRef(seriesId, it) })
                }
            } else {
                dao.deleteCrossRefsForSeries(seriesId)
            }
            return@withContext
        }
        val connection = store.connection.value ?: throw CatalogException("No Suwayomi server connected.")
        withFailover(connection) { _, client ->
            client.updateMangaInLibrary(series.remoteId, inLibrary)
            if (inLibrary && categoryIds != null) {
                val existingIds = dao.seriesCategoryIds(seriesId).toSet()
                val add = (categoryIds - existingIds).toList()
                val remove = (existingIds - categoryIds).toList()
                if (add.isNotEmpty() || remove.isNotEmpty()) {
                    client.updateMangaCategories(series.remoteId, add, remove)
                }
            }
        }
        dao.setInLibrary(seriesId, inLibrary)
        if (inLibrary && categoryIds != null) {
            dao.deleteCrossRefsForSeries(seriesId)
            if (categoryIds.isNotEmpty()) {
                dao.upsertCategoryCrossRefs(categoryIds.map { MangaCategoryCrossRef(seriesId, it) })
            }
        } else if (!inLibrary) {
            dao.deleteCrossRefsForSeries(seriesId)
        }
    }

    suspend fun updateSeriesCategories(seriesId: String, selectedCategoryIds: Set<Int>) = withContext(Dispatchers.IO) {
        val series = dao.series(seriesId) ?: return@withContext
        if (series.isLocalManga || series.isLocalComic) {
            if (series.isLocalManga) ensureDefaultLocalShelf()
            if (!series.inLibrary) dao.setInLibrary(seriesId, true)
            dao.deleteCrossRefsForSeries(seriesId)
            if (selectedCategoryIds.isNotEmpty()) {
                dao.upsertCategoryCrossRefs(selectedCategoryIds.map { MangaCategoryCrossRef(seriesId, it) })
            }
            return@withContext
        }
        val connection = store.connection.value ?: throw CatalogException("No Suwayomi server connected.")
        val existingIds = dao.seriesCategoryIds(seriesId).toSet()
        val add = (selectedCategoryIds - existingIds).toList()
        val remove = (existingIds - selectedCategoryIds).toList()
        withFailover(connection) { _, client ->
            if (!series.inLibrary) {
                client.updateMangaInLibrary(series.remoteId, true)
            }
            if (add.isNotEmpty() || remove.isNotEmpty()) {
                client.updateMangaCategories(series.remoteId, add, remove)
            }
        }
        if (!series.inLibrary) dao.setInLibrary(seriesId, true)
        dao.deleteCrossRefsForSeries(seriesId)
        if (selectedCategoryIds.isNotEmpty()) {
            dao.upsertCategoryCrossRefs(selectedCategoryIds.map { MangaCategoryCrossRef(seriesId, it) })
        }
    }

    suspend fun setCategoryHidden(categoryId: Int, hidden: Boolean) = withContext(Dispatchers.IO) {
        val serverId = if (isLocalMode()) LOCAL_MANGA_SERVER_ID else (store.connection.value?.id ?: return@withContext)
        dao.setCategoryHidden(serverId, categoryId, hidden)
    }

    suspend fun createCategory(name: String): MangaCategoryEntity = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        require(trimmed.isNotBlank()) { "Shelf name cannot be empty." }
        if (isLocalMode()) {
            ensureDefaultLocalShelf()
            val existing = dao.categories(LOCAL_MANGA_SERVER_ID)
            val nextId = (existing.maxOfOrNull { it.id } ?: 0) + 1
            val nextOrder = (existing.maxOfOrNull { it.sortOrder } ?: 0) + 1
            val entity = MangaCategoryEntity(
                serverId = LOCAL_MANGA_SERVER_ID,
                id = nextId,
                name = trimmed,
                sortOrder = nextOrder,
                isDefault = false,
                hidden = false,
            )
            dao.upsertCategories(listOf(entity))
            return@withContext entity
        }
        val connection = store.connection.value ?: throw CatalogException("No Suwayomi server connected.")
        val created = withFailover(connection) { _, client -> client.createCategory(trimmed) }
        val existingById = dao.categories(connection.id).associateBy { it.id }
        val entity = MangaCategoryEntity(
            serverId = connection.id,
            id = created.id,
            name = created.name,
            sortOrder = created.order,
            isDefault = created.isDefault,
            hidden = existingById[created.id]?.hidden ?: false,
        )
        dao.upsertCategories(listOf(entity))
        // Best-effort refresh so sort order matches server if categories were reindexed.
        runCatching {
            val remoteCategories = withFailover(connection) { _, client -> client.fetchCategories() }
            if (remoteCategories.isNotEmpty()) {
                val refreshed = remoteCategories.map { cat ->
                    MangaCategoryEntity(
                        serverId = connection.id,
                        id = cat.id,
                        name = cat.name,
                        sortOrder = cat.order,
                        isDefault = cat.isDefault,
                        hidden = existingById[cat.id]?.hidden ?: false,
                    )
                }
                dao.upsertCategories(refreshed)
            }
        }
        entity
    }

    suspend fun setPreferredReaderMode(seriesId: String, mode: MangaReaderMode) = withContext(Dispatchers.IO) {
        dao.setPreferredReaderMode(seriesId, mode.name)
    }

    /**
     * Updates chapter read/page/bookmark state locally immediately, then syncs to Suwayomi
     * or enqueues into [PendingMangaSyncEntity] when offline.
     * Skips all writes and remote updates when [incognito] is true.
     */
    suspend fun updateChapterProgress(
        chapterId: String,
        isRead: Boolean? = null,
        lastPageRead: Int? = null,
        isBookmarked: Boolean? = null,
        incognito: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        if (incognito) return@withContext
        val now = System.currentTimeMillis()
        progressMutex.withLock {
            val chapter = dao.chapter(chapterId) ?: return@withLock
            val series = dao.series(chapter.seriesId) ?: return@withLock
            val nextRead = isRead ?: chapter.isRead
            val nextPage = lastPageRead ?: chapter.lastPageRead
            val nextBookmarked = isBookmarked ?: chapter.isBookmarked

            dao.updateChapterReadProgress(chapterId, nextRead, nextPage, if (isRead != null || lastPageRead != null) now else chapter.lastReadAt)
            if (isBookmarked != null) {
                dao.updateChaptersBookmarkedChunked(listOf(chapterId), nextBookmarked)
            }
            recomputeSeriesCounts(series.id, touchLastReadAt = if (isRead != null || lastPageRead != null) now else null)
            if (series.isLocalManga || series.isLocalComic) return@withLock

            val connection = store.servers.value.firstOrNull { it.id == series.serverId } ?: store.connection.value
            val synced = if (connection != null) {
                runCatching {
                    withFailover(connection) { _, client ->
                        client.updateChapter(
                            chapterId = chapter.remoteId,
                            isRead = isRead,
                            lastPageRead = lastPageRead,
                            isBookmarked = isBookmarked,
                        )
                    }
                }.isSuccess
            } else {
                false
            }

            if (synced) {
                clearSyncedPendingFields(chapterId, syncedRead = isRead != null, syncedPage = lastPageRead != null, syncedBookmarked = isBookmarked != null)
            } else {
                enqueuePendingSync(
                    serverId = series.serverId,
                    chapterId = chapterId,
                    remoteChapterId = chapter.remoteId,
                    isRead = isRead,
                    lastPageRead = lastPageRead,
                    isBookmarked = isBookmarked,
                    updatedAt = now,
                )
            }
        }
    }

    suspend fun batchUpdateChapters(
        seriesId: String,
        chapterIds: List<String>,
        isRead: Boolean? = null,
        isBookmarked: Boolean? = null,
    ) = withContext(Dispatchers.IO) {
        if (chapterIds.isEmpty()) return@withContext
        val series = dao.series(seriesId) ?: return@withContext
        val chapters = chapterIds.mapNotNull { dao.chapter(it) }
        if (chapters.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        if (isRead != null) dao.updateChaptersReadChunked(chapters.map { it.id }, isRead)
        if (isBookmarked != null) dao.updateChaptersBookmarkedChunked(chapters.map { it.id }, isBookmarked)
        recomputeSeriesCounts(seriesId)
        if (series.isLocalManga || series.isLocalComic) return@withContext

        val connection = store.servers.value.firstOrNull { it.id == series.serverId } ?: store.connection.value
        val synced = if (connection != null) {
            runCatching {
                withFailover(connection) { _, client ->
                    client.updateChapters(
                        chapterIds = chapters.map { it.remoteId },
                        isRead = isRead,
                        isBookmarked = isBookmarked,
                    )
                }
            }.isSuccess
        } else {
            false
        }
        if (synced) {
            chapters.forEach { ch ->
                clearSyncedPendingFields(ch.id, syncedRead = isRead != null, syncedPage = false, syncedBookmarked = isBookmarked != null)
            }
        } else {
            for (ch in chapters) {
                enqueuePendingSync(
                    serverId = series.serverId,
                    chapterId = ch.id,
                    remoteChapterId = ch.remoteId,
                    isRead = isRead,
                    lastPageRead = null,
                    isBookmarked = isBookmarked,
                    updatedAt = now,
                )
            }
        }
    }

    private suspend fun clearSyncedPendingFields(
        chapterId: String,
        syncedRead: Boolean,
        syncedPage: Boolean,
        syncedBookmarked: Boolean,
    ) = pendingSyncMutex.withLock {
        val existing = dao.pendingSync(chapterId) ?: return@withLock
        val remainingRead = if (syncedRead) null else existing.isRead
        val remainingPage = if (syncedPage) null else existing.lastPageRead
        val remainingBookmarked = if (syncedBookmarked) null else existing.isBookmarked
        if (remainingRead == null && remainingPage == null && remainingBookmarked == null) {
            dao.deletePendingSync(chapterId)
        } else {
            dao.upsertPendingSync(
                existing.copy(
                    isRead = remainingRead,
                    lastPageRead = remainingPage,
                    isBookmarked = remainingBookmarked,
                ),
            )
        }
    }

    private suspend fun enqueuePendingSync(
        serverId: String,
        chapterId: String,
        remoteChapterId: Int,
        isRead: Boolean?,
        lastPageRead: Int?,
        isBookmarked: Boolean?,
        updatedAt: Long,
    ) = pendingSyncMutex.withLock {
        val existing = dao.pendingSync(chapterId)
        dao.upsertPendingSync(
            PendingMangaSyncEntity(
                chapterId = chapterId,
                serverId = serverId,
                remoteChapterId = remoteChapterId,
                isRead = isRead ?: existing?.isRead,
                lastPageRead = lastPageRead ?: existing?.lastPageRead,
                isBookmarked = isBookmarked ?: existing?.isBookmarked,
                updatedAt = updatedAt,
            ),
        )
    }

    suspend fun flushPendingSync(): Int = withContext(Dispatchers.IO) {
        val connection = store.connection.value ?: return@withContext 0
        flushPendingSyncInternal(connection)
    }

    internal suspend fun flushPendingSyncInternal(connection: SuwayomiConnection): Int = flushMutex.withLock {
        val pending = dao.pendingSyncs(connection.id)
        if (pending.isEmpty()) return@withLock 0
        var flushed = 0
        for (item in pending) {
            currentCoroutineContext().ensureActive()
            try {
                withFailover(connection) { _, client ->
                    client.updateChapter(
                        chapterId = item.remoteChapterId,
                        isRead = item.isRead,
                        lastPageRead = item.lastPageRead,
                        isBookmarked = item.isBookmarked,
                    )
                }
                pendingSyncMutex.withLock {
                    dao.deletePendingSyncIfUnchanged(item.chapterId, item.updatedAt)
                }
                flushed++
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthenticationException) {
                break
            } catch (e: CatalogException) {
                if (isTransientSuwayomiError(e)) {
                    break
                } else {
                    pendingSyncMutex.withLock {
                        dao.deletePendingSyncIfUnchanged(item.chapterId, item.updatedAt)
                    }
                }
            } catch (e: IOException) {
                break
            } catch (_: Exception) {
                break
            }
        }
        flushed
    }

    suspend fun fetchSources(): List<RemoteMangaSource> = withContext(Dispatchers.IO) {
        if (isLocalMode()) return@withContext localEngine.fetchSources()
        val connection = store.connection.value ?: return@withContext emptyList()
        withFailover(connection) { _, client -> client.fetchSources() }
    }

    suspend fun fetchExtensions(refreshOnline: Boolean = false): List<RemoteMangaExtension> = withContext(Dispatchers.IO) {
        if (isLocalMode()) return@withContext localEngine.fetchExtensions(refreshOnline = refreshOnline)
        val connection = store.connection.value ?: return@withContext emptyList()
        withFailover(connection) { _, client -> client.fetchExtensions(refreshOnline = refreshOnline) }
    }

    suspend fun updateExtension(
        pkgName: String,
        install: Boolean? = null,
        update: Boolean? = null,
        uninstall: Boolean? = null,
    ): RemoteMangaExtension? = withContext(Dispatchers.IO) {
        if (isLocalMode()) {
            return@withContext when {
                uninstall == true -> localEngine.uninstallExtension(pkgName)
                install == true || update == true -> localEngine.installOrUpdateExtension(pkgName)
                else -> null
            }
        }
        val connection = store.connection.value ?: throw CatalogException("No Suwayomi server connected.")
        withFailover(connection) { _, client ->
            client.updateExtension(pkgName = pkgName, install = install, update = update, uninstall = uninstall)
        }
    }

    suspend fun updateAllExtensions(pkgNames: List<String>): List<RemoteMangaExtension> = withContext(Dispatchers.IO) {
        if (pkgNames.isEmpty()) return@withContext emptyList()
        if (isLocalMode()) {
            return@withContext pkgNames.mapNotNull { pkg ->
                runCatching { localEngine.installOrUpdateExtension(pkg) }.getOrNull()
            }
        }
        val connection = store.connection.value ?: throw CatalogException("No Suwayomi server connected.")
        withFailover(connection) { _, client ->
            client.updateExtensions(pkgNames = pkgNames, update = true)
        }
    }

    suspend fun enqueueServerChapterDownloads(seriesId: String, chapterIds: List<String>) = withContext(Dispatchers.IO) {
        if (chapterIds.isEmpty() || isLocalMode()) return@withContext
        val connection = store.connection.value ?: throw CatalogException("No Suwayomi server connected.")
        val chapters = chapterIds.mapNotNull { dao.chapter(it) }
        if (chapters.isEmpty()) return@withContext
        withFailover(connection) { _, client ->
            client.enqueueServerDownloads(chapters.map { it.remoteId })
        }
        runCatching { fetchServerDownloadStatus() }
        pollServerDownloadsBriefly(seriesId)
    }

    suspend fun deleteServerChapterDownloads(seriesId: String, chapterIds: List<String>) = withContext(Dispatchers.IO) {
        if (chapterIds.isEmpty() || isLocalMode()) return@withContext
        val connection = store.connection.value ?: throw CatalogException("No Suwayomi server connected.")
        val chapters = chapterIds.mapNotNull { dao.chapter(it) }
        if (chapters.isEmpty()) return@withContext
        withFailover(connection) { _, client ->
            client.deleteServerDownloads(chapters.map { it.remoteId })
        }
        dao.updateChaptersServerDownloadedChunked(chapters.map { it.id }, downloaded = false)
        runCatching { fetchServerDownloadStatus() }
        runCatching { refreshSeriesDetail(seriesId, refreshOnline = false) }
    }

    suspend fun previewMigrationTarget(remote: RemoteMangaSeries): MigrationPreview = withContext(Dispatchers.IO) {
        if (isLocalMode()) {
            val (detail, chapters) = localEngine.fetchMangaDetailAndChapters(remote.sourceId, remote.url, remote.title)
            return@withContext MigrationPreview(detail, chapters)
        }
        previewMigrationTarget(remote.remoteId)
    }

    suspend fun previewMigrationTarget(remoteMangaId: Int): MigrationPreview = withContext(Dispatchers.IO) {
        val connection = store.connection.value ?: throw CatalogException("No Suwayomi server connected.")
        withFailover(connection) { _, client ->
            val (detail, chapters) = client.fetchMangaAndChapters(remoteMangaId, refreshOnline = true)
            MigrationPreview(detail, chapters)
        }
    }

    suspend fun migrateSeries(
        sourceSeriesId: String,
        target: RemoteMangaSeries,
        options: MigrationOptions = MigrationOptions(),
    ): MangaSeriesEntity = withContext(Dispatchers.IO) {
        val oldSeries = dao.series(sourceSeriesId) ?: throw CatalogException("Source series not found.")
        if (oldSeries.isLocalManga || isLocalMode()) {
            val oldCategories = dao.seriesCategoryIds(sourceSeriesId).distinct()
            val oldChapters = dao.chapters(sourceSeriesId)
            val savedTarget = ensureRemoteSeriesSaved(target.copy(inLibrary = true))
            val refreshed = refreshLocalSeriesDetailInternal(savedTarget).first
            dao.setInLibrary(refreshed.id, true)
            if (options.copyCategories && oldCategories.isNotEmpty()) {
                dao.deleteCrossRefsForSeries(refreshed.id)
                dao.upsertCategoryCrossRefs(oldCategories.map { MangaCategoryCrossRef(refreshed.id, it) })
            }
            if (options.copyProgress && oldChapters.isNotEmpty()) {
                val targetChapters = dao.chapters(refreshed.id)
                val readNums = oldChapters.filter { it.isRead && it.chapterNumber >= 0f }.map { it.chapterNumber }.toSet()
                val bookmarkedNums = oldChapters.filter { it.isBookmarked && it.chapterNumber >= 0f }.map { it.chapterNumber }.toSet()
                val readIds = targetChapters.filter { !it.isRead && it.chapterNumber >= 0f && it.chapterNumber in readNums }.map { it.id }
                if (readIds.isNotEmpty()) dao.updateChaptersReadChunked(readIds, true)
                val bmIds = targetChapters.filter { !it.isBookmarked && it.chapterNumber >= 0f && it.chapterNumber in bookmarkedNums }.map { it.id }
                if (bmIds.isNotEmpty()) dao.updateChaptersBookmarkedChunked(bmIds, true)
                recomputeSeriesCounts(refreshed.id)
            }
            if (options.removeOldFromLibrary && oldSeries.id != refreshed.id) {
                dao.setInLibrary(oldSeries.id, false)
                dao.deleteCrossRefsForSeries(oldSeries.id)
            }
            if (options.deleteOldLocalDownloads && oldSeries.id != refreshed.id) {
                deleteSeriesDownloads(oldSeries.id)
            }
            return@withContext dao.series(refreshed.id) ?: refreshed
        }
        migrateSeries(sourceSeriesId, target.remoteId, options)
    }

    /**
     * Migrates an existing library series to a replacement manga entry on another Suwayomi source:
     * adds the target to library, optionally copies categories, matches & transfers read/bookmark
     * progress by chapter number, and optionally removes the old entry and its local downloads.
     */
    suspend fun migrateSeries(
        sourceSeriesId: String,
        targetRemoteId: Int,
        options: MigrationOptions = MigrationOptions(),
    ): MangaSeriesEntity = withContext(Dispatchers.IO) {
        val connection = store.connection.value ?: throw CatalogException("No Suwayomi server connected.")
        val oldSeries = dao.series(sourceSeriesId) ?: throw CatalogException("Source series not found.")
        val oldCategories = dao.seriesCategoryIds(sourceSeriesId).distinct()
        var oldChapters = dao.chapters(sourceSeriesId)
        if (oldChapters.isEmpty()) {
            runCatching { refreshSeriesDetail(sourceSeriesId, refreshOnline = false) }
            oldChapters = dao.chapters(sourceSeriesId)
        }

        val (targetDetail, targetRemoteChapters) = withFailover(connection) { _, client ->
            val (detail, chapters) = client.fetchMangaAndChapters(targetRemoteId, refreshOnline = true)

            client.updateMangaInLibrary(targetRemoteId, true)

            if (options.copyCategories && oldCategories.isNotEmpty()) {
                val existingTargetCats = detail.categoryIds.toSet()
                val toAdd = oldCategories.filter { it !in existingTargetCats }
                val toRemove = existingTargetCats.filter { it !in oldCategories }
                if (toAdd.isNotEmpty() || toRemove.isNotEmpty()) {
                    client.updateMangaCategories(targetRemoteId, toAdd, toRemove)
                }
            }

            if (options.copyProgress && oldChapters.isNotEmpty() && chapters.isNotEmpty()) {
                val readChapterNums = oldChapters.filter { it.isRead && it.chapterNumber >= 0f }.map { it.chapterNumber }.toSet()
                val bookmarkedChapterNums = oldChapters.filter { it.isBookmarked && it.chapterNumber >= 0f }.map { it.chapterNumber }.toSet()

                val targetIdsToMarkRead = chapters.filter { ch ->
                    !ch.isRead && ch.chapterNumber >= 0f && ch.chapterNumber in readChapterNums
                }.map { it.remoteId }
                if (targetIdsToMarkRead.isNotEmpty()) {
                    client.updateChapters(targetIdsToMarkRead, isRead = true)
                }

                val targetIdsToBookmark = chapters.filter { ch ->
                    !ch.isBookmarked && ch.chapterNumber >= 0f && ch.chapterNumber in bookmarkedChapterNums
                }.map { it.remoteId }
                if (targetIdsToBookmark.isNotEmpty()) {
                    client.updateChapters(targetIdsToBookmark, isBookmarked = true)
                }
            }

            if (options.removeOldFromLibrary && oldSeries.remoteId != targetRemoteId) {
                client.updateMangaInLibrary(oldSeries.remoteId, false)
            }
            detail to chapters
        }

        val newSid = mangaSeriesId(connection.id, targetRemoteId)
        ensureRemoteSeriesSaved(targetDetail.copy(inLibrary = true))
        dao.setInLibrary(newSid, true)
        if (options.copyCategories && oldCategories.isNotEmpty()) {
            dao.deleteCrossRefsForSeries(newSid)
            dao.upsertCategoryCrossRefs(oldCategories.map { MangaCategoryCrossRef(newSid, it) })
        }
        if (options.removeOldFromLibrary && oldSeries.id != newSid) {
            dao.setInLibrary(oldSeries.id, false)
            dao.deleteCrossRefsForSeries(oldSeries.id)
        }
        if (options.deleteOldLocalDownloads && oldSeries.id != newSid) {
            deleteSeriesDownloads(oldSeries.id)
        }

        // Refresh the newly migrated series from server so chapter read/bookmark states & counts reflect immediately.
        refreshSeriesDetail(newSid, refreshOnline = false)
            ?: dao.series(newSid)
            ?: ensureRemoteSeriesSaved(targetDetail.copy(inLibrary = true, totalChapters = targetRemoteChapters.size))
    }

    suspend fun fetchSourceManga(
        sourceId: String,
        type: SourceFetchType,
        page: Int = 1,
        query: String? = null,
    ): RemoteSourcePage = withContext(Dispatchers.IO) {
        if (isLocalMode()) {
            val res = localEngine.fetchSourceManga(sourceId, type, page, query)
            val libSeries = dao.allSeriesForServer(LOCAL_MANGA_SERVER_ID).filter { it.inLibrary }
            val libIds = libSeries.mapTo(HashSet()) { it.remoteId }
            val libUrls = libSeries.filter { it.sourceId == sourceId && it.remoteUrl.isNotBlank() }.mapTo(HashSet()) { it.remoteUrl }
            return@withContext res.copy(
                mangas = res.mangas.map { m ->
                    if (m.remoteId in libIds || (m.url.isNotBlank() && m.url in libUrls)) m.copy(inLibrary = true) else m
                },
            )
        }
        val connection = store.connection.value ?: return@withContext RemoteSourcePage(false, emptyList())
        withFailover(connection) { _, client -> client.fetchSourceManga(sourceId, type, page, query) }
    }

    private fun pageCacheFile(chapterId: String, pageIndex: Int): File =
        File(File(pageCacheDirectory, stableHash(chapterId).take(16)), String.format(Locale.US, "%04d.img", pageIndex))

    /** Fast non-network check for an already-cached remote page on disk (call on IO thread). */
    fun cachedRemotePage(chapterId: String, pageIndex: Int): File? {
        val target = pageCacheFile(chapterId, pageIndex)
        return if (target.isFile && target.length() > 0L) target else null
    }

    fun invalidateChapterPageUrls(chapter: MangaChapterEntity) {
        localChapterPagesCache.remove(chapter.id)
        chapterPageUrlCache.remove("$LOCAL_MANGA_SERVER_ID:${chapter.remoteId}")
        val connectionId = store.connection.value?.id ?: return
        chapterPageUrlCache.remove("$connectionId:${chapter.remoteId}")
    }

    suspend fun resolveChapterPages(chapter: MangaChapterEntity, forceRefresh: Boolean = false): MangaPageSource =
        withContext(Dispatchers.IO) {
            if (chapter.isLocalComicFile) {
                return@withContext resolveLocalComicChapterPages(chapter, forceRefresh)
            }
            val localFiles = localChapterPages(chapter)
            if (localFiles.isNotEmpty()) {
                return@withContext MangaPageSource.Local(localFiles)
            }
            val series = dao.series(chapter.seriesId)
            if (series?.isLocalManga == true) {
                val cacheKey = chapter.id
                if (!forceRefresh) {
                    localChapterPagesCache.get(cacheKey)?.takeIf { it.isNotEmpty() }?.let { cached ->
                        return@withContext MangaPageSource.Remote(cached.mapIndexed { i, p -> p.imageUrl ?: "local-page:$i" })
                    }
                } else {
                    localChapterPagesCache.remove(cacheKey)
                }
                val deferred = chapterPageFetchesInFlight.computeIfAbsent(cacheKey) {
                    scope.async(Dispatchers.IO) {
                        try {
                            val pages = localEngine.fetchChapterPages(series.sourceId, chapter.remoteUrl, chapter.name)
                            if (pages.isNotEmpty()) localChapterPagesCache.put(cacheKey, pages)
                            pages.mapIndexed { i, p -> p.imageUrl ?: "local-page:$i" }
                        } finally {
                            chapterPageFetchesInFlight.remove(cacheKey)
                        }
                    }
                }
                val urls = deferred.await()
                if (urls.isEmpty()) throw CatalogException("This chapter has no pages.")
                return@withContext MangaPageSource.Remote(urls)
            }
            val connection = store.connection.value ?: throw CatalogException("Connect to Suwayomi to read online chapters.")
            val cacheKey = "${connection.id}:${chapter.remoteId}"
            if (!forceRefresh) {
                chapterPageUrlCache.get(cacheKey)?.takeIf { it.isNotEmpty() }?.let { cached ->
                    return@withContext MangaPageSource.Remote(cached)
                }
            } else {
                chapterPageUrlCache.remove(cacheKey)
            }
            val deferred = chapterPageFetchesInFlight.computeIfAbsent(cacheKey) {
                scope.async(Dispatchers.IO) {
                    try {
                        val urls = withFailover(connection) { _, client ->
                            client.fetchChapterPages(chapter.remoteId)
                        }
                        if (urls.isNotEmpty()) chapterPageUrlCache.put(cacheKey, urls)
                        urls
                    } finally {
                        chapterPageFetchesInFlight.remove(cacheKey)
                    }
                }
            }
            val urls = deferred.await()
            if (urls.isEmpty()) throw CatalogException("This chapter has no pages.")
            MangaPageSource.Remote(urls)
        }

    /**
     * Speculatively resolves a chapter's page URLs and warms its initial pages into disk cache
     * in the background (used when opening series detail or tapping Resume/Chapter).
     */
    fun prewarmChapter(chapterId: String, warmPageCount: Int = 2) {
        if (chapterId.isBlank()) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val chapter = dao.chapter(chapterId) ?: return@launch
                if (localChapterPages(chapter).isNotEmpty()) return@launch
                val source = resolveChapterPages(chapter) as? MangaPageSource.Remote ?: return@launch
                if (source.urls.isEmpty()) return@launch
                val startPage = if (chapter.isRead) 0 else chapter.lastPageRead.coerceIn(0, source.urls.lastIndex)
                val endPage = (startPage + warmPageCount - 1).coerceAtMost(source.urls.lastIndex)
                for (idx in startPage..endPage) {
                    if (cachedRemotePage(chapter.id, idx) == null) {
                        launch { runCatching { loadRemotePageToCache(chapter.id, idx, source.urls[idx]) } }
                    }
                }
            }
        }
    }

    suspend fun loadRemotePageToCache(chapterId: String, pageIndex: Int, url: String): File {
        val target = pageCacheFile(chapterId, pageIndex)
        if (target.isFile && target.length() > 0L) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        val key = "$chapterId:$pageIndex"
        val deferred = pageFetchesInFlight.computeIfAbsent(key) {
            scope.async(Dispatchers.IO) {
                try {
                    val chapter = dao.chapter(chapterId)
                    val series = chapter?.let { dao.series(it.seriesId) }
                    val downloadedBytes = if (chapter?.isLocalComicFile == true) {
                        extractLocalComicPageToCache(chapter, pageIndex, target)
                    } else if (series?.isLocalManga == true) {
                        var pages = localChapterPagesCache.get(chapterId)
                        if (pages == null || pageIndex !in pages.indices) {
                            pages = localEngine.fetchChapterPages(series.sourceId, chapter.remoteUrl, chapter.name)
                            if (pages.isNotEmpty()) localChapterPagesCache.put(chapterId, pages)
                        }
                        val localPage = pages.getOrNull(pageIndex)
                            ?: throw CatalogException("Page ${pageIndex + 1} not found.")
                        localEngine.downloadPageImage(series.sourceId, localPage, target)
                    } else {
                        val connection = store.connection.value ?: throw CatalogException("No Suwayomi server connected.")
                        withFailover(connection) { _, client ->
                            client.downloadMediaToFile(url, target)
                        }
                    }
                    schedulePageCacheTrimIfNeeded(downloadedBytes)
                    target
                } finally {
                    pageFetchesInFlight.remove(key)
                }
            }
        }
        return deferred.await()
    }

    private fun schedulePageCacheTrimIfNeeded(addedBytes: Long) {
        val written = pageCacheWrittenSinceTrim.addAndGet(addedBytes.coerceAtLeast(0L))
        val now = System.currentTimeMillis()
        val last = lastPageCacheTrimAt.get()
        if (written < PAGE_CACHE_TRIM_THRESHOLD_BYTES && now - last < PAGE_CACHE_TRIM_INTERVAL_MS) return
        if (lastPageCacheTrimAt.compareAndSet(last, now)) {
            pageCacheWrittenSinceTrim.set(0L)
            scope.launch(Dispatchers.IO) { trimPageCacheIfNeeded() }
        }
    }

    suspend fun loadBrowseThumbnail(remoteId: Int, thumbnailUrl: String?, sourceId: String? = null): File? {
        if (thumbnailUrl.isNullOrBlank()) return null
        val local = isLocalMode() || (thumbnailUrl.startsWith("http://", true) || thumbnailUrl.startsWith("https://", true)) && store.connection.value == null
        val scopeId = if (local) LOCAL_MANGA_SERVER_ID else (store.connection.value?.id ?: return null)
        val target = File(browseThumbDirectory, "${stableHash("$scopeId:$remoteId:$thumbnailUrl").take(20)}.img")
        if (target.isFile && target.length() > 0L) return target
        val key = target.name
        val deferred = browseThumbsInFlight.computeIfAbsent(key) {
            scope.async(Dispatchers.IO) {
                try {
                    runCatching {
                        if (local) {
                            localEngine.downloadImageForSource(sourceId, thumbnailUrl, target, maxBytes = 8L * 1024 * 1024)
                        } else {
                            val connection = store.connection.value ?: return@async null
                            withFailover(connection) { _, client ->
                                client.downloadMediaToFile(thumbnailUrl, target, maxBytes = 8L * 1024 * 1024)
                            }
                        }
                        trimBrowseThumbCacheIfNeeded()
                        target
                    }.getOrNull()
                } finally {
                    browseThumbsInFlight.remove(key)
                }
            }
        }
        return deferred.await()
    }

    fun pruneBrowseThumbCache() {
        scope.launch(Dispatchers.IO) { runCatching { trimBrowseThumbCacheIfNeeded(maxFiles = 40) } }
    }

    private fun trimBrowseThumbCacheIfNeeded(maxFiles: Int = 160) {
        val files = browseThumbDirectory.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - (maxFiles * 3 / 4))
            .forEach { runCatching { it.delete() } }
    }

    private suspend fun trimPageCacheIfNeeded() = pageCacheMutex.withLock {
        val dirs = pageCacheDirectory.listFiles() ?: return@withLock
        val files = dirs.flatMap { d -> d.listFiles()?.toList().orEmpty() }.filter { it.isFile }
        var total = files.sumOf { it.length() }
        if (total <= MAX_PAGE_CACHE_BYTES) return@withLock
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_PAGE_CACHE_BYTES * 3 / 4) break
            val len = file.length()
            if (file.delete()) total -= len
        }
        dirs.forEach { d -> if (d.isDirectory && d.listFiles().isNullOrEmpty()) d.delete() }
    }

    fun chapterDirectory(seriesId: String, chapterRemoteId: Int): File =
        File(File(chaptersDirectory, stableHash(seriesId).take(16)), chapterRemoteId.toString())

    fun localChapterPages(chapter: MangaChapterEntity): List<File> {
        val dir = chapter.localPath?.let(::File) ?: chapterDirectory(chapter.seriesId, chapter.remoteId)
        val marker = File(dir, COMPLETE_MARKER)
        if (!dir.isDirectory || !marker.isFile) return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".img") && it.length() > 0L }
            ?.sortedBy { it.name }
            .orEmpty()
    }

    suspend fun enqueueChapterDownload(chapterId: String) = withContext(Dispatchers.IO) {
        downloadMutation.withLock {
            val chapter = dao.chapter(chapterId) ?: return@withLock
            if (localChapterPages(chapter).isNotEmpty()) {
                val dir = chapterDirectory(chapter.seriesId, chapter.remoteId)
                val bytes = dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
                dao.updateChapterDownload(chapterId, MangaChapterEntity.READY, dir.path, bytes)
                recomputeSeriesCounts(chapter.seriesId)
                return@withLock
            }
            if (chapter.isDownloadActive) return@withLock
            dao.updateChapterDownload(chapterId, MangaChapterEntity.QUEUED, null, 0L)
            val request = OneTimeWorkRequestBuilder<MangaDownloadWorker>()
                .setInputData(workDataOf("chapterId" to chapterId))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .addTag(WORK_TAG)
                .build()
            work.enqueueUniqueWork(chapterWorkName(chapterId), ExistingWorkPolicy.KEEP, request).result.awaitFuture()
        }
    }

    suspend fun enqueueChaptersDownload(chapterIds: List<String>) {
        for (id in chapterIds) {
            enqueueChapterDownload(id)
        }
    }

    suspend fun cancelChapterDownload(chapterId: String) = withContext(Dispatchers.IO) {
        runCatching { work.cancelUniqueWork(chapterWorkName(chapterId)).result.awaitFuture() }
        downloadMutation.withLock {
            downloadOwners.remove(chapterId)
            clearDownloadProgress(chapterId)
            val chapter = dao.chapter(chapterId) ?: return@withLock
            val pages = localChapterPages(chapter)
            if (pages.isNotEmpty()) {
                val dir = chapterDirectory(chapter.seriesId, chapter.remoteId)
                val bytes = pages.sumOf { it.length() }
                dao.updateChapterDownload(chapterId, MangaChapterEntity.READY, dir.path, bytes)
            } else {
                chapterDirectory(chapter.seriesId, chapter.remoteId).deleteRecursively()
                dao.updateChapterDownload(chapterId, MangaChapterEntity.NONE, null, 0L)
            }
            recomputeSeriesCounts(chapter.seriesId)
        }
    }

    suspend fun cancelAllActiveDownloads() = withContext(Dispatchers.IO) {
        runCatching { work.cancelAllWorkByTag(WORK_TAG).result.awaitFuture() }
        val active = dao.allLocalChapters().filter { it.isDownloadActive }
        for (ch in active) {
            cancelChapterDownload(ch.id)
        }
    }

    suspend fun deleteChapterDownload(chapterId: String) = withContext(Dispatchers.IO) {
        cancelChapterDownload(chapterId)
        downloadMutation.withLock {
            val chapter = dao.chapter(chapterId) ?: return@withLock
            chapterDirectory(chapter.seriesId, chapter.remoteId).deleteRecursively()
            dao.updateChapterDownload(chapterId, MangaChapterEntity.NONE, null, 0L)
            recomputeSeriesCounts(chapter.seriesId)
        }
    }

    suspend fun deleteSeriesDownloads(seriesId: String) = withContext(Dispatchers.IO) {
        val chapters = dao.chapters(seriesId).filter { it.localState != MangaChapterEntity.NONE }
        for (ch in chapters) {
            deleteChapterDownload(ch.id)
        }
        File(chaptersDirectory, stableHash(seriesId).take(16)).deleteRecursively()
        recomputeSeriesCounts(seriesId)
    }

    suspend fun deleteAllLocalDownloads(): Int = withContext(Dispatchers.IO) {
        val scopeId = if (isLocalMode()) LOCAL_MANGA_SERVER_ID else (store.connection.value?.id ?: return@withContext 0)
        val seriesIds = dao.allSeriesForServer(scopeId).map { it.id }.toSet()
        if (seriesIds.isEmpty()) return@withContext 0
        val localChapters = dao.allLocalChapters().filter { it.seriesId in seriesIds }
        val touchedSeries = HashSet<String>()
        for (ch in localChapters) {
            deleteChapterDownload(ch.id)
            touchedSeries += ch.seriesId
        }
        for (sid in touchedSeries) {
            File(chaptersDirectory, stableHash(sid).take(16)).deleteRecursively()
            recomputeSeriesCounts(sid)
        }
        localChapters.size
    }

    suspend fun deleteAllServerDownloads(): Int = withContext(Dispatchers.IO) {
        if (isLocalMode()) return@withContext 0
        val connection = store.connection.value ?: throw CatalogException("No Suwayomi server connected.")
        val ids = withFailover(connection) { _, client ->
            val remoteIds = client.fetchAllServerDownloadedChapterIds()
            remoteIds.chunked(200).forEach { chunk ->
                client.deleteServerDownloads(chunk)
            }
            remoteIds
        }
        dao.clearAllServerDownloadedForServer(connection.id)
        ids.size
    }

    internal suspend fun beginChapterDownload(chapterId: String, owner: String) = downloadMutation.withLock {
        currentCoroutineContext().ensureActive()
        val ch = dao.chapter(chapterId) ?: throw CancellationException("Chapter missing")
        if (!ch.isDownloadActive) throw CancellationException("Download cancelled")
        downloadOwners[chapterId] = owner
        dao.updateChapterDownload(chapterId, MangaChapterEntity.RUNNING, null, 0L)
    }

    internal fun reportDownloadProgress(chapterId: String, completed: Int, total: Int) {
        mutableDownloadProgress.value = mutableDownloadProgress.value + (chapterId to MangaDownloadProgress(completed, total))
    }

    private fun clearDownloadProgress(chapterId: String) {
        if (chapterId in mutableDownloadProgress.value) {
            mutableDownloadProgress.value = mutableDownloadProgress.value - chapterId
        }
    }

    internal suspend fun commitChapterDownload(
        chapterId: String,
        owner: String,
        dir: File,
        totalBytes: Long,
    ) = downloadMutation.withLock {
        currentCoroutineContext().ensureActive()
        val ch = dao.chapter(chapterId)
        if (downloadOwners[chapterId] != owner || ch?.localState != MangaChapterEntity.RUNNING) {
            throw CancellationException("Download cancelled")
        }
        File(dir, COMPLETE_MARKER).writeText("ok")
        dao.updateChapterDownload(chapterId, MangaChapterEntity.READY, dir.path, totalBytes)
        downloadOwners.remove(chapterId)
        clearDownloadProgress(chapterId)
        recomputeSeriesCounts(ch.seriesId)
    }

    internal suspend fun failChapterDownload(chapterId: String, owner: String, retry: Boolean) = downloadMutation.withLock {
        if (downloadOwners[chapterId] == owner) {
            downloadOwners.remove(chapterId)
            clearDownloadProgress(chapterId)
            dao.updateChapterDownload(
                chapterId,
                if (retry) MangaChapterEntity.QUEUED else MangaChapterEntity.FAILED,
                null,
                0L,
            )
        }
    }

    internal suspend fun cleanupCancelledChapterDownload(chapterId: String, owner: String) = downloadMutation.withLock {
        if (downloadOwners[chapterId] != owner) return@withLock
        downloadOwners.remove(chapterId)
        clearDownloadProgress(chapterId)
        val ch = dao.chapter(chapterId) ?: return@withLock
        if (ch.isDownloadActive) {
            val pages = localChapterPages(ch)
            if (pages.isNotEmpty()) {
                val dir = chapterDirectory(ch.seriesId, ch.remoteId)
                dao.updateChapterDownload(chapterId, MangaChapterEntity.READY, dir.path, pages.sumOf { it.length() })
            } else {
                chapterDirectory(ch.seriesId, ch.remoteId).deleteRecursively()
                dao.updateChapterDownload(chapterId, MangaChapterEntity.NONE, null, 0L)
            }
            recomputeSeriesCounts(ch.seriesId)
        }
    }

    suspend fun reconcileDownloads(force: Boolean = false) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && lastReconcileAt > 0L && now - lastReconcileAt < 60_000L) return@withContext
        if (!reconcileMutex.tryLock()) return@withContext
        try {
            if (!force && lastReconcileAt > 0L && System.currentTimeMillis() - lastReconcileAt < 60_000L) return@withContext
            reconcileDownloadsInternal()
            lastReconcileAt = System.currentTimeMillis()
        } finally {
            reconcileMutex.unlock()
        }
    }

    private suspend fun reconcileDownloadsInternal() {
        coverDirectory.listFiles()?.filter { it.name.endsWith(".incoming") || it.name.endsWith(".part") }?.forEach { temp ->
            val sid = temp.name.substringBeforeLast('.')
            if (sid !in coversInFlight) temp.delete()
        }
        val chapters = dao.allLocalChapters()
        val affectedSeries = HashSet<String>()
        for (snapshot in chapters) {
            downloadMutation.withLock {
                val ch = dao.chapter(snapshot.id) ?: return@withLock
                if (ch.isLocalComicFile) {
                    val file = ch.localPath?.let(::File)
                    if (file == null || !file.isFile || file.length() < 16L) {
                        dao.updateChapterDownload(ch.id, MangaChapterEntity.FAILED, ch.localPath, 0L)
                        affectedSeries += ch.seriesId
                    }
                    return@withLock
                }
                val pages = localChapterPages(ch)
                if (ch.localState == MangaChapterEntity.READY) {
                    if (pages.isEmpty()) {
                        dao.updateChapterDownload(ch.id, MangaChapterEntity.NONE, null, 0L)
                        affectedSeries += ch.seriesId
                    }
                } else if (ch.isDownloadActive && ch.id !in downloadOwners) {
                    val infos = work.getWorkInfosForUniqueWork(chapterWorkName(ch.id)).awaitFuture()
                    if (infos.none { !it.state.isFinished }) {
                        if (pages.isNotEmpty()) {
                            val dir = chapterDirectory(ch.seriesId, ch.remoteId)
                            dao.updateChapterDownload(ch.id, MangaChapterEntity.READY, dir.path, pages.sumOf { it.length() })
                        } else {
                            chapterDirectory(ch.seriesId, ch.remoteId).deleteRecursively()
                            dao.updateChapterDownload(ch.id, MangaChapterEntity.FAILED, null, 0L)
                        }
                        affectedSeries += ch.seriesId
                    }
                }
            }
        }
        for (sid in affectedSeries) {
            recomputeSeriesCounts(sid)
        }
    }

    suspend fun saveReadingSession(session: ReadingSessionEntity): Long = withContext(Dispatchers.IO) {
        libraryDao.upsertSession(session)
    }

    internal suspend fun recomputeSeriesCounts(seriesId: String, touchLastReadAt: Long? = null) {
        val series = dao.series(seriesId) ?: return
        val chapters = dao.chapters(seriesId)
        if (chapters.isEmpty()) return
        val downloaded = chapters.count { it.localState == MangaChapterEntity.READY }
        val lastRead = maxOf(
            touchLastReadAt ?: 0L,
            series.lastReadAt,
            chapters.maxOfOrNull { it.lastReadAt } ?: 0L,
        )
        val latestChapter = maxOf(
            series.latestChapterAt,
            chapters.maxOfOrNull { maxOf(it.uploadDate, it.fetchedAt) } ?: 0L,
        )
        val isPartialCache = series.totalChapters > chapters.size
        val effectiveTotal = if (isPartialCache) series.totalChapters else chapters.size
        val effectiveUnread = if (isPartialCache) {
            series.unreadCount.coerceIn(0, effectiveTotal)
        } else {
            chapters.count { !it.isRead }
        }
        dao.updateSeriesCounts(seriesId, effectiveUnread, downloaded, effectiveTotal, lastRead, latestChapter)
    }

    private fun mergeChapterEntity(
        chapterId: String,
        seriesId: String,
        remote: RemoteMangaChapter,
        existing: MangaChapterEntity?,
        pending: PendingMangaSyncEntity?,
    ): MangaChapterEntity = MangaChapterEntity(
        id = chapterId,
        seriesId = seriesId,
        remoteId = remote.remoteId,
        name = remote.name,
        chapterNumber = remote.chapterNumber,
        scanlator = remote.scanlator,
        uploadDate = remote.uploadDate,
        fetchedAt = remote.fetchedAt,
        pageCount = maxOf(remote.pageCount, existing?.pageCount ?: 0),
        isRead = pending?.isRead ?: remote.isRead,
        isBookmarked = pending?.isBookmarked ?: remote.isBookmarked,
        lastPageRead = pending?.lastPageRead ?: remote.lastPageRead,
        lastReadAt = maxOf(remote.lastReadAt, existing?.lastReadAt ?: 0L, pending?.updatedAt ?: 0L),
        localState = existing?.localState ?: MangaChapterEntity.NONE,
        localPath = existing?.localPath,
        localBytes = existing?.localBytes ?: 0L,
        serverDownloaded = remote.isDownloaded,
        sourceOrder = if (remote.sourceOrder > 0) remote.sourceOrder else existing?.sourceOrder ?: 0,
    )

    private fun coverFile(series: MangaSeriesEntity): File {
        val urlHash = stableHash(series.thumbnailUrl.orEmpty()).take(10)
        return File(coverDirectory, "${stableHash(series.id).take(16)}-$urlHash.webp")
    }

    private fun scheduleCoverSync(client: SuwayomiClient, covers: List<MangaSeriesEntity>): Job? {
        if (covers.isEmpty()) return null
        val serverId = client.connection.id
        coverSyncJob?.cancel()
        return scope.launch(Dispatchers.IO) {
            val prioritized = covers.sortedBy { if (it.coverPath == null) 0 else 1 }
            val queue = Channel<MangaSeriesEntity>(12)
            coroutineScope {
                repeat(COVER_WORKERS) {
                    launch {
                        for (series in queue) {
                            if (store.connection.value?.id != serverId) break
                            cacheCover(client, series)
                        }
                    }
                }
                try {
                    for (series in prioritized) {
                        if (store.connection.value?.id != serverId) break
                        queue.send(series)
                    }
                } finally {
                    queue.close()
                }
            }
        }.also { coverSyncJob = it }
    }

    private suspend fun cacheCover(client: SuwayomiClient, series: MangaSeriesEntity) {
        val rawUrl = series.thumbnailUrl ?: return
        if (!coversInFlight.add(series.id)) return
        val target = coverFile(series)
        val raw = File(coverDirectory, "${stableHash(series.id).take(16)}.incoming")
        val partial = File(coverDirectory, "${stableHash(series.id).take(16)}.part")
        try {
            client.downloadMediaToFile(rawUrl, raw, maxBytes = 8L * 1024 * 1024)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(raw.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return
            var sample = 1
            while (maxOf(options.outWidth, options.outHeight) / sample > 800) sample *= 2
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
            val bitmap = BitmapFactory.decodeFile(raw.path, options) ?: return
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            try {
                partial.outputStream().use { bitmap.compress(format, 86, it) }
            } finally {
                bitmap.recycle()
            }
            if (partial.renameTo(target)) {
                dao.setSeriesCover(series.id, target.path)
                series.coverPath?.takeIf { it != target.path }?.let { File(it).delete() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Missing or oversized covers never block or crash the library; retried on next sync.
        } finally {
            raw.delete()
            partial.delete()
            coversInFlight.remove(series.id)
        }
    }

    private suspend fun cacheLocalCover(series: MangaSeriesEntity) {
        val rawUrl = series.thumbnailUrl ?: return
        if (!coversInFlight.add(series.id)) return
        val target = coverFile(series)
        val raw = File(coverDirectory, "${stableHash(series.id).take(16)}.incoming")
        val partial = File(coverDirectory, "${stableHash(series.id).take(16)}.part")
        try {
            localEngine.downloadImageForSource(series.sourceId.takeIf { it.isNotBlank() }, rawUrl, raw, maxBytes = 8L * 1024 * 1024)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(raw.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return
            var sample = 1
            while (maxOf(options.outWidth, options.outHeight) / sample > 800) sample *= 2
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
            val bitmap = BitmapFactory.decodeFile(raw.path, options) ?: return
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            try {
                partial.outputStream().use { bitmap.compress(format, 86, it) }
            } finally {
                bitmap.recycle()
            }
            if (partial.renameTo(target)) {
                dao.setSeriesCover(series.id, target.path)
                series.coverPath?.takeIf { it != target.path }?.let { File(it).delete() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        } finally {
            raw.delete()
            partial.delete()
            coversInFlight.remove(series.id)
        }
    }

    // -------------------------------------------------------------------------
    // Local Comics (CBZ, CBR, PDF, EPUB — Single File & Recursive Folders)
    // -------------------------------------------------------------------------

    private data class ScannedComicDoc(
        val sourceUri: String,
        val displayName: String,
        val relativePath: String,
        val fileSize: Long,
        val lastModified: Long,
        val openInput: () -> InputStream?,
    )

    suspend fun importLocalComic(uri: Uri): Pair<MangaSeriesEntity, MangaChapterEntity> = withContext(Dispatchers.IO) {
        val rawName = resolveComicDisplayName(uri)
        importLocalComicStream(
            rawFileName = rawName,
            folderId = null,
            relativePath = rawName,
            openInput = { context.contentResolver.openInputStream(uri) },
        )
    }

    suspend fun addLocalComicFolder(treeUri: Uri): Pair<LocalFolderEntity, LocalFolderScanSummary> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            if (treeUri.scheme.equals("content", ignoreCase = true)) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
            val normalizedUri = normalizeComicFolderUri(treeUri)
            val folderId = stableHash("$LOCAL_FOLDER_SCOPE_MANGA|$normalizedUri")
            val existing = libraryDao.localFolder(folderId)
            val queriedName = queryComicFolderDisplayName(treeUri)
            val (displayName, pathLabel) = LocalFolderSupport.describeTreeUri(normalizedUri, queriedName)
            val now = System.currentTimeMillis()
            val folder = LocalFolderEntity(
                id = folderId,
                uri = normalizedUri,
                displayName = displayName,
                pathLabel = pathLabel,
                addedAt = existing?.addedAt ?: now,
                lastScannedAt = existing?.lastScannedAt ?: 0L,
                bookCount = existing?.bookCount ?: 0,
                lastError = null,
                scope = LOCAL_FOLDER_SCOPE_MANGA,
            )
            libraryDao.upsertLocalFolder(folder)
            mutableSync.value = MangaSyncStatus(active = true)
            try {
                val summary = scanLocalComicFoldersLocked(listOf(folder))
                val updated = libraryDao.localFolder(folderId) ?: folder
                mutableSync.value = MangaSyncStatus(active = false, count = summary.totalMatchedFiles)
                updated to summary
            } catch (e: CancellationException) {
                mutableSync.value = MangaSyncStatus()
                throw e
            } catch (t: Throwable) {
                mutableSync.value = MangaSyncStatus(error = if (t is Exception) LibraryRepository.userMessage(t) else t.message)
                throw t
            }
        }
    }

    suspend fun scanLocalComicFolders(): LocalFolderScanSummary = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            val folders = libraryDao.localFolders(LOCAL_FOLDER_SCOPE_MANGA)
            if (folders.isEmpty()) return@withContext LocalFolderScanSummary()
            mutableSync.value = MangaSyncStatus(active = true)
            try {
                val summary = scanLocalComicFoldersLocked(folders)
                mutableSync.value = MangaSyncStatus(
                    active = false,
                    count = summary.totalMatchedFiles,
                    error = summary.folderErrors.firstOrNull(),
                )
                summary
            } catch (e: CancellationException) {
                mutableSync.value = MangaSyncStatus()
                throw e
            } catch (t: Throwable) {
                mutableSync.value = MangaSyncStatus(error = if (t is Exception) LibraryRepository.userMessage(t) else t.message)
                throw t
            }
        }
    }

    suspend fun removeLocalComicFolder(folderId: String) = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            val folder = libraryDao.localFolder(folderId) ?: return@withContext
            val entries = libraryDao.localFolderEntries(folderId)
            if (folder.uri.startsWith("content://", ignoreCase = true)) {
                runCatching {
                    context.contentResolver.releasePersistableUriPermission(
                        Uri.parse(folder.uri),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
            libraryDao.deleteLocalFolderEntries(folderId)
            libraryDao.deleteLocalFolder(folderId)
            val touchedSeries = HashSet<String>()
            for (entry in entries.distinctBy { it.bookId }) {
                if (libraryDao.localFolderEntryCountForBook(entry.bookId) == 0) {
                    removeOrphanLocalComicChapter(entry.bookId)?.let { touchedSeries += it }
                }
            }
            for (sid in touchedSeries) {
                cleanupOrUpdateLocalComicSeries(sid)
            }
        }
    }

    suspend fun removeLocalComicSeries(seriesId: String) = withContext(Dispatchers.IO) {
        val series = dao.series(seriesId) ?: return@withContext
        if (!series.isLocalComic) return@withContext
        val chapters = dao.chapters(seriesId)
        val affectedFolders = HashSet<String>()
        for (ch in chapters) {
            libraryDao.localFolderEntriesForBook(ch.id).forEach { affectedFolders += it.folderId }
            libraryDao.deleteLocalFolderEntriesForBook(ch.id)
        }
        series.coverPath?.let { File(it).delete() }
        dao.deleteCrossRefsForSeries(seriesId)
        dao.deleteChaptersForSeries(seriesId)
        dao.deleteSeries(seriesId)
        val remainingLocalPaths = dao.allSeriesForServer(LOCAL_COMIC_SERVER_ID)
            .flatMap { dao.chapters(it.id) }
            .mapNotNullTo(HashSet()) { it.localPath }
        for (ch in chapters) {
            cleanupComicChapterFiles(ch, stillReferenced = ch.localPath in remainingLocalPaths)
        }
        for (fid in affectedFolders) {
            val folder = libraryDao.localFolder(fid) ?: continue
            val remaining = libraryDao.localFolderEntries(fid).map { it.bookId }.distinct().size
            libraryDao.upsertLocalFolder(folder.copy(bookCount = remaining))
        }
    }

    private suspend fun scanLocalComicFoldersLocked(folders: List<LocalFolderEntity>): LocalFolderScanSummary {
        var total = LocalFolderScanSummary()
        for (folder in folders) {
            currentCoroutineContext().ensureActive()
            total += scanSingleComicFolder(folder)
        }
        return total
    }

    private suspend fun scanSingleComicFolder(folder: LocalFolderEntity): LocalFolderScanSummary {
        val scanGen = System.currentTimeMillis()
        val discovered = try {
            enumerateComicFolder(Uri.parse(folder.uri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = e.message?.takeIf { it.isNotBlank() }
                ?: tr("Could not read folder \"${folder.displayName}\".", "No se pudo leer la carpeta \"${folder.displayName}\".")
            libraryDao.upsertLocalFolder(folder.copy(lastError = errMsg))
            return LocalFolderScanSummary(foldersScanned = 1, folderErrors = listOf(errMsg))
        }

        val existingBySource = libraryDao.localFolderEntries(folder.id).associateBy { it.sourceUri }
        val existingChapterIds = dao.allSeriesForServer(LOCAL_COMIC_SERVER_ID)
            .flatMap { dao.chapters(it.id) }
            .mapTo(HashSet()) { it.id }
        val seenSources = HashSet<String>(discovered.size)
        val activeChapterIds = HashSet<String>(discovered.size)
        val touchedSeriesIds = HashSet<String>()
        var added = 0
        var updated = 0
        var skippedInvalid = 0

        for (doc in discovered) {
            currentCoroutineContext().ensureActive()
            seenSources += doc.sourceUri
            val prev = existingBySource[doc.sourceUri]
            val existingCh = prev?.let { dao.chapter(it.bookId) }
            val existingFile = existingCh?.localPath?.let(::File)
            val unchanged = prev != null &&
                existingCh != null &&
                existingFile != null &&
                existingFile.isFile &&
                doc.fileSize > 0L &&
                prev.fileSize == doc.fileSize &&
                prev.lastModified > 0L &&
                prev.lastModified == doc.lastModified
            if (unchanged) {
                if (prev.relativePath != doc.relativePath) {
                    libraryDao.upsertLocalFolderEntry(prev.copy(relativePath = doc.relativePath, scannedAt = scanGen))
                }
                activeChapterIds += existingCh.id
                continue
            }

            try {
                val (series, chapter) = importLocalComicStream(
                    rawFileName = doc.displayName,
                    folderId = folder.id,
                    relativePath = doc.relativePath,
                    openInput = doc.openInput,
                )
                if (existingChapterIds.add(chapter.id)) {
                    added++
                } else if (prev != null) {
                    updated++
                }
                touchedSeriesIds += series.id
                libraryDao.upsertLocalFolderEntry(
                    LocalFolderEntryEntity(
                        folderId = folder.id,
                        sourceUri = doc.sourceUri,
                        bookId = chapter.id,
                        relativePath = doc.relativePath,
                        fileSize = doc.fileSize,
                        lastModified = doc.lastModified,
                        scannedAt = scanGen,
                    ),
                )
                activeChapterIds += chapter.id
                if (prev != null && prev.bookId != chapter.id && libraryDao.localFolderEntryCountForBook(prev.bookId) == 0) {
                    removeOrphanLocalComicChapter(prev.bookId)?.let { touchedSeriesIds += it }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                skippedInvalid++
            }
        }

        var removed = 0
        for ((sourceUri, stale) in existingBySource) {
            if (sourceUri !in seenSources) {
                libraryDao.deleteLocalFolderEntry(folder.id, sourceUri)
                if (libraryDao.localFolderEntryCountForBook(stale.bookId) == 0) {
                    val sid = removeOrphanLocalComicChapter(stale.bookId)
                    if (sid != null) {
                        touchedSeriesIds += sid
                        removed++
                    }
                }
            }
        }

        for (sid in touchedSeriesIds) {
            cleanupOrUpdateLocalComicSeries(sid)
        }

        libraryDao.upsertLocalFolder(
            folder.copy(
                lastScannedAt = scanGen,
                bookCount = activeChapterIds.size,
                lastError = null,
            ),
        )
        return LocalFolderScanSummary(
            foldersScanned = 1,
            booksAdded = added,
            booksUpdated = updated,
            booksRemoved = removed,
            totalMatchedFiles = activeChapterIds.size,
            skippedInvalid = skippedInvalid,
        )
    }

    private suspend fun importLocalComicStream(
        rawFileName: String,
        folderId: String?,
        relativePath: String,
        openInput: () -> InputStream?,
    ): Pair<MangaSeriesEntity, MangaChapterEntity> {
        val temp = File(localComicsDirectory, "import-${java.util.UUID.randomUUID()}.part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            val input = openInput() ?: throw IOException("Could not read the selected comic file.")
            input.use { stream ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = stream.read(buffer)
                        if (n == -1) break
                        if (localComicsDirectory.usableSpace < 8L * 1024 * 1024) throw InsufficientStorageException()
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        copied += n
                    }
                    out.fd.sync()
                }
            }
            if (copied < 16L) throw IOException("The selected file is empty or damaged.")
            val format = LocalComicSupport.detectFormat(temp, rawFileName)
                ?: throw IOException(tr("Unsupported file format. Supported: CBZ, CBR, PDF, EPUB.", "Formato no compatible. Admitidos: CBZ, CBR, PDF y EPUB."))

            var pageCount = 0
            var comicInfo: ComicInfoMetadata? = null
            var epubInspection: EpubComicInspection? = null
            var firstImageEntry: String? = null
            var marker = format.marker

            when (format) {
                LocalComicFormat.CBZ -> {
                    val (images, info) = LocalComicSupport.listCbzImages(temp)
                    pageCount = images.size
                    comicInfo = info
                    firstImageEntry = images.firstOrNull()
                }
                LocalComicFormat.CBR -> {
                    val (images, info) = LocalComicSupport.listCbrImages(temp)
                    pageCount = images.size
                    comicInfo = info
                    firstImageEntry = images.firstOrNull()
                }
                LocalComicFormat.PDF -> {
                    PdfIntegrity.check(temp)
                    pageCount = countAndroidPdfPages(temp)
                    if (pageCount <= 0) throw IOException("This PDF has no pages.")
                }
                LocalComicFormat.EPUB -> {
                    EpubBook.validate(temp)
                    val insp = LocalComicSupport.inspectEpubForManga(temp, rawFileName)
                    epubInspection = insp
                    if (insp.isImageComic) {
                        pageCount = insp.spineImagePaths.size
                        firstImageEntry = insp.coverImagePath ?: insp.spineImagePaths.firstOrNull()
                        marker = LOCAL_COMIC_EPUB_IMAGES_MARKER
                    } else {
                        pageCount = EpubBook.open(temp).use { it.sectionCount.coerceAtLeast(1) }
                        firstImageEntry = insp.coverImagePath
                        marker = LOCAL_COMIC_EPUB_TEXT_MARKER
                    }
                }
            }

            val contentHash = digest.digest().joinToString("") { "%02x".format(it) }
            val destination = File(localComicsDirectory, "${contentHash.take(24)}.${format.extension}")
            if (destination.isFile && destination.length() == copied) {
                temp.delete()
            } else {
                destination.delete()
                if (!temp.renameTo(destination)) {
                    temp.copyTo(destination, overwrite = true)
                    temp.delete()
                }
            }

            val grouping = LocalComicSupport.groupComic(
                folderId = folderId,
                relativePath = relativePath,
                fileName = rawFileName,
                fileContentHash = contentHash,
                comicInfo = comicInfo,
            )
            val seriesRemoteId = LocalComicSupport.stableRemoteId(grouping.seriesKey)
            val seriesId = mangaSeriesId(LOCAL_COMIC_SERVER_ID, seriesRemoteId)
            val chapterKey = if (folderId != null) "$seriesId|$folderId|$relativePath" else "$seriesId|$contentHash"
            val chapterRemoteId = LocalComicSupport.stableRemoteId(chapterKey)
            val chapterId = mangaChapterId(LOCAL_COMIC_SERVER_ID, chapterRemoteId)

            val existingSeries = dao.series(seriesId)
            val existingChapter = dao.chapter(chapterId)
            val now = System.currentTimeMillis()

            val coverPath = existingSeries?.coverPath?.takeIf { File(it).isFile }
                ?: extractLocalComicCover(seriesId, destination, format, firstImageEntry)?.path

            val title = epubInspection?.title?.takeIf { folderId == null && it.isNotBlank() } ?: grouping.seriesTitle
            val author = comicInfo?.writer?.takeIf { it.isNotBlank() }
                ?: epubInspection?.author?.takeIf { it.isNotBlank() }
                ?: existingSeries?.author.orEmpty()
            val artist = comicInfo?.penciller?.takeIf { it.isNotBlank() } ?: existingSeries?.artist.orEmpty()
            val description = comicInfo?.summary?.takeIf { it.isNotBlank() }
                ?: epubInspection?.description?.takeIf { it.isNotBlank() }
                ?: existingSeries?.description.orEmpty()
            val genres = (comicInfo?.genres?.takeIf { it.isNotEmpty() }
                ?: epubInspection?.genres?.takeIf { it.isNotEmpty() }
                ?: existingSeries?.genres.orEmpty())
            val sourceLabel = "$LOCAL_COMIC_SOURCE_NAME · ${format.label}"
            val preferredMode = existingSeries?.preferredReaderMode ?: when (comicInfo?.isManga) {
                true -> MangaReaderMode.PAGED_RTL.name
                false -> MangaReaderMode.PAGED_LTR.name
                null -> null
            }

            val seriesEntity = MangaSeriesEntity(
                id = seriesId,
                serverId = LOCAL_COMIC_SERVER_ID,
                remoteId = seriesRemoteId,
                title = existingSeries?.title?.takeIf { it.isNotBlank() } ?: title,
                author = author,
                artist = artist,
                description = description,
                status = "COMPLETED",
                genresJson = encodeGenresJson(genres),
                sourceId = LOCAL_COMIC_SOURCE_ID,
                sourceName = sourceLabel,
                thumbnailUrl = null,
                coverPath = coverPath,
                inLibrary = true,
                unreadCount = existingSeries?.unreadCount ?: 1,
                downloadedCount = existingSeries?.downloadedCount ?: 1,
                totalChapters = existingSeries?.totalChapters ?: 1,
                lastReadAt = existingSeries?.lastReadAt ?: 0L,
                latestChapterAt = maxOf(existingSeries?.latestChapterAt ?: 0L, now),
                preferredReaderMode = preferredMode,
                searchText = buildMangaSearchText(title, author, artist, genres, sourceLabel),
                remoteUrl = grouping.seriesKey,
            )
            dao.upsertSingleSeries(seriesEntity)

            val chapterEntity = MangaChapterEntity(
                id = chapterId,
                seriesId = seriesId,
                remoteId = chapterRemoteId,
                name = grouping.chapterName,
                chapterNumber = grouping.chapterNumber,
                scanlator = format.label,
                uploadDate = existingChapter?.uploadDate?.takeIf { it > 0L } ?: now,
                fetchedAt = existingChapter?.fetchedAt?.takeIf { it > 0L } ?: now,
                pageCount = pageCount,
                isRead = existingChapter?.isRead ?: false,
                isBookmarked = existingChapter?.isBookmarked ?: false,
                lastPageRead = existingChapter?.lastPageRead ?: 0,
                lastReadAt = existingChapter?.lastReadAt ?: 0L,
                localState = MangaChapterEntity.READY,
                localPath = destination.path,
                localBytes = destination.length(),
                serverDownloaded = false,
                sourceOrder = existingChapter?.sourceOrder ?: 1,
                remoteUrl = marker,
            )
            dao.upsertChapters(listOf(chapterEntity))
            reindexLocalComicSeriesChapters(seriesId)
            recomputeSeriesCounts(seriesId)
            val savedSeries = dao.series(seriesId) ?: seriesEntity
            val savedChapter = dao.chapter(chapterId) ?: chapterEntity
            return savedSeries to savedChapter
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private suspend fun reindexLocalComicSeriesChapters(seriesId: String) {
        val chapters = dao.chapters(seriesId)
        if (chapters.size <= 1) return
        val ordered = chapters.sortedWith(Comparator { a, b ->
            LocalComicSupport.naturalCompare(a.name, b.name)
        })
        val updated = ordered.mapIndexed { idx, ch -> ch.copy(sourceOrder = idx + 1) }
        dao.upsertChapters(updated)
    }

    private suspend fun removeOrphanLocalComicChapter(chapterId: String): String? {
        val chapter = dao.chapter(chapterId) ?: return null
        val seriesId = chapter.seriesId
        dao.deleteChapter(chapterId)
        val remainingLocalPaths = dao.allSeriesForServer(LOCAL_COMIC_SERVER_ID)
            .flatMap { dao.chapters(it.id) }
            .mapNotNullTo(HashSet()) { it.localPath }
        cleanupComicChapterFiles(chapter, stillReferenced = chapter.localPath in remainingLocalPaths)
        return seriesId
    }

    private fun cleanupComicChapterFiles(chapter: MangaChapterEntity, stillReferenced: Boolean = false) {
        localComicImageEntriesCache.remove(chapter.id)
        File(pageCacheDirectory, stableHash(chapter.id).take(16)).deleteRecursively()
        if (stillReferenced) return
        val path = chapter.localPath ?: return
        val file = File(path)
        val comicsRoot = runCatching { localComicsDirectory.canonicalPath }.getOrNull() ?: return
        val targetPath = runCatching { file.canonicalPath }.getOrNull() ?: return
        if (targetPath.startsWith(comicsRoot + File.separator)) {
            file.delete()
        }
    }

    private suspend fun cleanupOrUpdateLocalComicSeries(seriesId: String) {
        val remaining = dao.chapters(seriesId)
        if (remaining.isEmpty()) {
            val series = dao.series(seriesId)
            series?.coverPath?.let { File(it).delete() }
            dao.deleteCrossRefsForSeries(seriesId)
            dao.deleteSeries(seriesId)
        } else {
            reindexLocalComicSeriesChapters(seriesId)
            recomputeSeriesCounts(seriesId)
        }
    }

    private suspend fun resolveLocalComicChapterPages(chapter: MangaChapterEntity, forceRefresh: Boolean): MangaPageSource {
        val path = chapter.localPath ?: throw CatalogException("Comic file is missing.")
        val file = File(path)
        if (!file.isFile) throw CatalogException("Comic file could not be found on this device.")
        val marker = chapter.remoteUrl
        return when (marker) {
            LOCAL_COMIC_CBZ_MARKER -> {
                val entries = if (!forceRefresh) localComicImageEntriesCache.get(chapter.id) else null
                val resolved = entries ?: LocalComicSupport.listCbzImages(file).first.also {
                    localComicImageEntriesCache.put(chapter.id, it)
                }
                MangaPageSource.Remote(resolved.mapIndexed { i, _ -> "local-comic:cbz:$i" })
            }
            LOCAL_COMIC_CBR_MARKER -> {
                val cacheDir = File(pageCacheDirectory, stableHash(chapter.id).take(16))
                val lock = comicExtractLocks.computeIfAbsent(chapter.id) { Mutex() }
                val files = lock.withLock {
                    if (forceRefresh) cacheDir.deleteRecursively()
                    LocalComicSupport.extractAllCbrImages(file, cacheDir)
                }
                MangaPageSource.Local(files)
            }
            LOCAL_COMIC_PDF_MARKER -> {
                val count = countAndroidPdfPages(file)
                if (count <= 0) throw CatalogException("This PDF has no pages.")
                MangaPageSource.Remote(List(count) { i -> "local-comic:pdf:$i" })
            }
            LOCAL_COMIC_EPUB_IMAGES_MARKER -> {
                val entries = if (!forceRefresh) localComicImageEntriesCache.get(chapter.id) else null
                val resolved = entries ?: LocalComicSupport.inspectEpubForManga(file).spineImagePaths.also {
                    localComicImageEntriesCache.put(chapter.id, it)
                }
                if (resolved.isEmpty()) throw CatalogException("No comic images found in this EPUB.")
                MangaPageSource.Remote(resolved.mapIndexed { i, _ -> "local-comic:epub:$i" })
            }
            else -> throw CatalogException("Unsupported local comic format.")
        }
    }

    private suspend fun extractLocalComicPageToCache(chapter: MangaChapterEntity, pageIndex: Int, target: File): Long {
        val file = chapter.localPath?.let(::File)?.takeIf { it.isFile }
            ?: throw CatalogException("Comic file is missing.")
        when (chapter.remoteUrl) {
            LOCAL_COMIC_CBZ_MARKER -> {
                val entries = localComicImageEntriesCache.get(chapter.id)
                    ?: LocalComicSupport.listCbzImages(file).first.also { localComicImageEntriesCache.put(chapter.id, it) }
                val entryName = entries.getOrNull(pageIndex)
                    ?: throw CatalogException("Page ${pageIndex + 1} not found.")
                LocalComicSupport.extractCbzEntry(file, entryName, target)
            }
            LOCAL_COMIC_EPUB_IMAGES_MARKER -> {
                val entries = localComicImageEntriesCache.get(chapter.id)
                    ?: LocalComicSupport.inspectEpubForManga(file).spineImagePaths.also { localComicImageEntriesCache.put(chapter.id, it) }
                val entryName = entries.getOrNull(pageIndex)
                    ?: throw CatalogException("Page ${pageIndex + 1} not found.")
                LocalComicSupport.extractCbzEntry(file, entryName, target)
            }
            LOCAL_COMIC_PDF_MARKER -> {
                val lock = comicPdfRenderLocks.computeIfAbsent(file.path) { Mutex() }
                lock.withLock {
                    renderAndroidPdfPageToFile(file, pageIndex, target, maxSide = 1800f)
                }
            }
            else -> throw CatalogException("Unsupported local comic format.")
        }
        return target.length()
    }

    private fun countAndroidPdfPages(pdf: File): Int {
        val nativeCount = runCatching {
            val descriptor = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
            renderer.use { it.pageCount }
        }.getOrNull()
        if (nativeCount != null && nativeCount > 0) return nativeCount
        return com.tom_roush.pdfbox.pdmodel.PDDocument.load(pdf).use { it.numberOfPages }
    }

    private fun renderAndroidPdfPageToFile(pdf: File, pageIndex: Int, target: File, maxSide: Float): File {
        target.parentFile?.mkdirs()
        val partial = File(target.parentFile, "${target.name}.part")
        val descriptor = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
        try {
            renderer.use { r ->
                if (pageIndex !in 0 until r.pageCount) throw IOException("Page ${pageIndex + 1} out of range.")
                r.openPage(pageIndex).use { page ->
                    val scale = (maxSide / max(page.width, page.height).coerceAtLeast(1)).coerceIn(0.3f, 3.0f)
                    val w = (page.width * scale).roundToInt().coerceAtLeast(1)
                    val h = (page.height * scale).roundToInt().coerceAtLeast(1)
                    val bmp = createBitmap(w, h)
                    try {
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val fmt = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                        partial.outputStream().use { bmp.compress(fmt, 88, it) }
                    } finally {
                        bmp.recycle()
                    }
                }
            }
            if (!partial.renameTo(target)) {
                partial.copyTo(target, overwrite = true)
                partial.delete()
            }
            return target
        } catch (t: Throwable) {
            partial.delete()
            throw t
        }
    }

    private fun extractLocalComicCover(
        seriesId: String,
        sourceFile: File,
        format: LocalComicFormat,
        firstImageEntry: String?,
    ): File? = runCatching {
        val target = File(coverDirectory, "comic-${stableHash(seriesId).take(16)}.webp")
        val raw = File(coverDirectory, "comic-${stableHash(seriesId).take(16)}.raw")
        val partial = File(coverDirectory, "comic-${stableHash(seriesId).take(16)}.part")
        try {
            when (format) {
                LocalComicFormat.PDF -> {
                    renderAndroidPdfPageToFile(sourceFile, 0, target, maxSide = 760f)
                    return@runCatching target.takeIf { it.isFile }
                }
                LocalComicFormat.CBZ, LocalComicFormat.EPUB -> {
                    val entry = firstImageEntry ?: return@runCatching null
                    LocalComicSupport.extractCbzEntry(sourceFile, entry, raw)
                }
                LocalComicFormat.CBR -> {
                    val entry = firstImageEntry ?: return@runCatching null
                    LocalComicSupport.extractCbrSingleImage(sourceFile, entry, raw)
                }
            }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(raw.path, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
            var sample = 1
            while (maxOf(opts.outWidth, opts.outHeight) / sample > 800) sample *= 2
            opts.inJustDecodeBounds = false
            opts.inSampleSize = sample
            val bitmap = BitmapFactory.decodeFile(raw.path, opts) ?: return@runCatching null
            val fmt = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            try {
                partial.outputStream().use { bitmap.compress(fmt, 86, it) }
            } finally {
                bitmap.recycle()
            }
            if (partial.renameTo(target)) target else null
        } finally {
            raw.delete()
            partial.delete()
        }
    }.getOrNull()

    private fun resolveComicDisplayName(uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Comic"
    }

    private fun normalizeComicFolderUri(uri: Uri): String {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: return uri.toString()
            val canonical = runCatching { File(path).canonicalFile }.getOrDefault(File(path))
            return Uri.fromFile(canonical).toString()
        }
        return uri.toString()
    }

    private fun queryComicFolderDisplayName(treeUri: Uri): String? {
        if (treeUri.scheme.equals("file", ignoreCase = true)) {
            return treeUri.path?.let { File(it).name }?.takeIf { it.isNotBlank() }
        }
        return runCatching {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
            context.contentResolver.query(
                rootDocUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun enumerateComicFolder(treeUri: Uri): List<ScannedComicDoc> {
        if (treeUri.scheme.equals("file", ignoreCase = true)) {
            val rootPath = treeUri.path ?: throw IOException(tr("Invalid folder path.", "Ruta de carpeta no válida."))
            return enumerateFilesystemComicFolder(File(rootPath))
        }
        return enumerateSafComicTree(treeUri)
    }

    private fun enumerateFilesystemComicFolder(rootDir: File): List<ScannedComicDoc> {
        if (!rootDir.isDirectory || !rootDir.canRead()) {
            throw IOException(tr("Folder is no longer accessible.", "La carpeta ya no está accesible."))
        }
        val results = ArrayList<ScannedComicDoc>()
        val visitedDirs = HashSet<String>()
        val queue = ArrayDeque<Triple<File, String, Int>>()
        val canonicalRoot = runCatching { rootDir.canonicalFile }.getOrDefault(rootDir)
        visitedDirs += canonicalRoot.path
        queue.addLast(Triple(canonicalRoot, "", 0))

        while (queue.isNotEmpty() && results.size < LocalFolderSupport.MAX_FILES_PER_FOLDER) {
            val (dir, relPrefix, depth) = queue.removeFirst()
            val children = dir.listFiles()?.sortedWith(Comparator { a, b -> LocalComicSupport.naturalCompare(a.name, b.name) }) ?: continue
            for (child in children) {
                if (results.size >= LocalFolderSupport.MAX_FILES_PER_FOLDER) break
                if (child.isDirectory) {
                    if (depth >= LocalFolderSupport.MAX_SCAN_DEPTH) continue
                    if (LocalFolderSupport.shouldSkipDirectoryName(child.name)) continue
                    val canonicalChild = runCatching { child.canonicalFile }.getOrNull() ?: continue
                    if (visitedDirs.add(canonicalChild.path)) {
                        val childRel = LocalFolderSupport.normalizeRelativePath(relPrefix, child.name)
                        queue.addLast(Triple(canonicalChild, childRel, depth + 1))
                    }
                } else if (child.isFile) {
                    if (!LocalComicSupport.isSupportedComicFileName(child.name)) continue
                    val canonicalFile = runCatching { child.canonicalFile }.getOrDefault(child)
                    val childRel = LocalFolderSupport.normalizeRelativePath(relPrefix, child.name)
                    results += ScannedComicDoc(
                        sourceUri = Uri.fromFile(canonicalFile).toString(),
                        displayName = child.name,
                        relativePath = childRel,
                        fileSize = canonicalFile.length(),
                        lastModified = canonicalFile.lastModified(),
                        openInput = { canonicalFile.inputStream() },
                    )
                }
            }
        }
        return results
    }

    private fun enumerateSafComicTree(treeUri: Uri): List<ScannedComicDoc> {
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            throw IOException(tr("Invalid folder permission.", "Permiso de carpeta no válido."))
        }
        val resolver = context.contentResolver
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        try {
            val probe = resolver.query(
                rootDocUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null,
                null,
                null,
            ) ?: throw IOException(tr("Folder is no longer accessible.", "La carpeta ya no está accesible."))
            probe.use { cursor ->
                if (!cursor.moveToFirst()) {
                    throw IOException(tr("Folder is no longer accessible.", "La carpeta ya no está accesible."))
                }
            }
        } catch (se: SecurityException) {
            throw IOException(
                tr(
                    "Folder permission expired. Remove and re-add the folder.",
                    "El permiso de la carpeta ha caducado. Quita la carpeta y vuelve a añadirla.",
                ),
                se,
            )
        }

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val results = ArrayList<ScannedComicDoc>()
        val visitedIds = HashSet<String>().apply { add(rootDocId) }
        val queue = ArrayDeque<Triple<String, String, Int>>()
        queue.addLast(Triple(rootDocId, "", 0))

        while (queue.isNotEmpty() && results.size < LocalFolderSupport.MAX_FILES_PER_FOLDER) {
            val (dirDocId, relPrefix, depth) = queue.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
            val cursor = try {
                resolver.query(childrenUri, projection, null, null, null)
            } catch (se: SecurityException) {
                if (dirDocId == rootDocId) {
                    throw IOException(
                        tr(
                            "Folder permission expired. Remove and re-add the folder.",
                            "El permiso de la carpeta ha caducado. Quita la carpeta y vuelve a añadirla.",
                        ),
                        se,
                    )
                }
                null
            } catch (_: Exception) {
                null
            } ?: continue

            cursor.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                while (c.moveToNext() && results.size < LocalFolderSupport.MAX_FILES_PER_FOLDER) {
                    val childId = if (idIdx >= 0) c.getString(idIdx) else null
                    val childName = if (nameIdx >= 0) c.getString(nameIdx) else null
                    val mime = if (mimeIdx >= 0) c.getString(mimeIdx) else null
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L
                    val lastMod = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                    if (childId.isNullOrBlank() || childName.isNullOrBlank()) continue
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth >= LocalFolderSupport.MAX_SCAN_DEPTH) continue
                        if (LocalFolderSupport.shouldSkipDirectoryName(childName)) continue
                        if (visitedIds.add(childId)) {
                            val childRel = LocalFolderSupport.normalizeRelativePath(relPrefix, childName)
                            queue.addLast(Triple(childId, childRel, depth + 1))
                        }
                    } else if (LocalComicSupport.isSupportedComicFileName(childName, mime)) {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val childRel = LocalFolderSupport.normalizeRelativePath(relPrefix, childName)
                        results += ScannedComicDoc(
                            sourceUri = docUri.toString(),
                            displayName = childName,
                            relativePath = childRel,
                            fileSize = size,
                            lastModified = lastMod,
                            openInput = { resolver.openInputStream(docUri) },
                        )
                    }
                }
            }
        }
        results.sortWith(Comparator { a, b -> LocalComicSupport.naturalCompare(a.relativePath, b.relativePath) })
        return results
    }

    companion object {
        private const val COVER_WORKERS = 3
        private const val COMPLETE_MARKER = ".complete"
        private const val MAX_PAGE_CACHE_BYTES = 250L * 1024 * 1024
        private const val PAGE_CACHE_TRIM_THRESHOLD_BYTES = 16L * 1024 * 1024
        private const val PAGE_CACHE_TRIM_INTERVAL_MS = 60_000L
        const val WORK_TAG = "manga-chapter-download"
        fun chapterWorkName(chapterId: String) = "manga-ch-${stableHash(chapterId).take(24)}"
    }
}

private suspend fun <T> com.google.common.util.concurrent.ListenableFuture<T>.awaitFuture(): T =
    suspendCancellableCoroutine { continuation ->
        addListener({
            if (!continuation.isActive) return@addListener
            try {
                continuation.resumeWith(Result.success(get()))
            } catch (e: ExecutionException) {
                continuation.resumeWith(Result.failure(e.cause ?: e))
            } catch (e: Exception) {
                continuation.resumeWith(Result.failure(e))
            }
        }, java.util.concurrent.Executor { it.run() })
    }
