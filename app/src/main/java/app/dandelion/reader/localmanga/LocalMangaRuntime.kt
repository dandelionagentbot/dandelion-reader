package app.dandelion.reader.localmanga

import android.app.Application
import android.content.Context
import app.dandelion.reader.network.RemoteMangaChapter
import app.dandelion.reader.network.RemoteMangaExtension
import app.dandelion.reader.network.RemoteMangaSeries
import app.dandelion.reader.network.RemoteMangaSource
import app.dandelion.reader.network.RemoteSourcePage
import app.dandelion.reader.network.SourceFetchType
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.StringFormat
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektModule
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.TypeReference
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.lang.reflect.Type
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

const val LOCAL_MANGA_SERVER_ID = "__local_manga__"

data class InstalledLocalExtension(
    val pkgName: String,
    val name: String,
    val lang: String,
    val versionName: String,
    val versionCode: Long,
    val libVersion: String = "1.6",
    val iconUrl: String? = null,
    val isNsfw: Boolean = false,
    val repoUrl: String = "",
    val repoName: String = "",
    val artifactPath: String,
    val installedAt: Long = System.currentTimeMillis(),
)

data class LoadedLocalExtension(
    val pkgName: String,
    val sources: List<Source>,
    val classLoader: ClassLoader,
) {
    fun closeQuietly() {
        (classLoader as? Closeable)?.let { runCatching { it.close() } }
    }
}

data class LoadedLocalSource(
    val source: Source,
    val pkgName: String,
    val iconUrl: String?,
) {
    val idString: String get() = source.id.toString()

    @Suppress("DEPRECATION")
    val langCode: String
        get() = source.lang.ifBlank { source.language }.let { raw ->
            when (raw.lowercase(Locale.ROOT)) {
                "mul" -> "all"
                "und" -> "other"
                else -> raw
            }
        }

    fun toRemoteMangaSource(): RemoteMangaSource = RemoteMangaSource(
        id = idString,
        name = source.name,
        displayName = "${source.name} (${langCode.uppercase(Locale.ROOT)})",
        lang = langCode,
        iconUrl = iconUrl,
        supportsLatest = source.supportsLatest,
    )
}

data class LocalChapterPage(
    val index: Int,
    val page: Page,
    val imageUrl: String?,
)

interface LocalExtensionLoader {
    val preferJarArtifact: Boolean

    @Throws(Exception::class)
    fun loadExtension(
        pkgName: String,
        artifactFile: File,
        workDir: File,
    ): LoadedLocalExtension
}

object LocalExtensionInstantiator {
    fun instantiateSources(classLoader: ClassLoader, classNames: List<String>): List<Source> {
        require(classNames.isNotEmpty()) { "Extension manifest does not declare tachiyomi.extension.class." }
        val sources = ArrayList<Source>()
        for (clsName in classNames) {
            val clazz = Class.forName(clsName, false, classLoader)
            val instance = clazz.getDeclaredConstructor().newInstance()
            when (instance) {
                is Source -> sources += instance
                is SourceFactory -> sources += instance.createSources()
                else -> throw IllegalStateException("Unsupported extension class type: ${clazz.name}")
            }
        }
        return sources
    }
}

object MihonInjektBootstrap {
    private val initialized = AtomicBoolean(false)

    private class ExplicitTypeReference<T : Any>(override val type: Type) : TypeReference<T>

    @OptIn(ExperimentalSerializationApi::class)
    fun ensureInitialized(application: Application, context: Context, networkHelper: NetworkHelper) {
        if (!initialized.compareAndSet(false, true)) return
        val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            isLenient = true
        }
        val jsEngine = JavaScriptEngine(context)
        Injekt.importModule(object : InjektModule {
            override fun InjektRegistrar.registerInjectables() {
                // Explicit Class-backed TypeReferences avoid genericSuperclass reflection,
                // staying immune to R8 full-mode horizontal merging and Signature stripping.
                addSingleton(ExplicitTypeReference(Application::class.java), application)
                addSingleton(ExplicitTypeReference(Context::class.java), context)
                addSingleton(ExplicitTypeReference(NetworkHelper::class.java), networkHelper)
                addSingleton(ExplicitTypeReference(Json::class.java), json)
                addSingleton(ExplicitTypeReference(StringFormat::class.java), json)
                addSingleton(ExplicitTypeReference(JavaScriptEngine::class.java), jsEngine)
            }
        })
    }
}

fun localMangaRemoteId(sourceId: String, url: String): Int {
    val digest = MessageDigest.getInstance("SHA-256").digest("$sourceId|$url".toByteArray(Charsets.UTF_8))
    val raw = ((digest[0].toInt() and 0x7F) shl 24) or
        ((digest[1].toInt() and 0xFF) shl 16) or
        ((digest[2].toInt() and 0xFF) shl 8) or
        (digest[3].toInt() and 0xFF)
    return if (raw == 0) 1 else raw
}

fun sMangaStatusToString(status: Int): String = when (status) {
    SManga.ONGOING -> "ONGOING"
    SManga.COMPLETED -> "COMPLETED"
    SManga.LICENSED -> "LICENSED"
    SManga.PUBLISHING_FINISHED -> "PUBLISHING_FINISHED"
    SManga.CANCELLED -> "CANCELLED"
    SManga.ON_HIATUS -> "ON_HIATUS"
    else -> "UNKNOWN"
}

/**
 * Shared local Mihon-compatible extension repository, installer, classloader host,
 * and source runner used identically on Android and Desktop (Linux & Windows).
 */
class LocalMangaEngine(
    val rootDir: File,
    val networkHelper: NetworkHelper,
    private val loader: LocalExtensionLoader,
) {
    private val extensionsDir = File(rootDir, "extensions").apply { mkdirs() }
    private val reposFile = File(rootDir, "repos.json")
    private val installedFile = File(rootDir, "installed.json")
    private val catalogFile = File(rootDir, "catalog.json")

    private val stateMutex = Mutex()
    private val loadedByPkg = ConcurrentHashMap<String, LoadedLocalExtension>()
    private val sourcesById = ConcurrentHashMap<String, LoadedLocalSource>()

    private val _repos = MutableStateFlow<List<LocalExtensionRepo>>(emptyList())
    val repos: StateFlow<List<LocalExtensionRepo>> = _repos.asStateFlow()

    private val _installed = MutableStateFlow<List<InstalledLocalExtension>>(emptyList())
    val installed: StateFlow<List<InstalledLocalExtension>> = _installed.asStateFlow()

    private val _available = MutableStateFlow<List<LocalRepoExtension>>(emptyList())
    val available: StateFlow<List<LocalRepoExtension>> = _available.asStateFlow()

    private val _sources = MutableStateFlow<List<LoadedLocalSource>>(emptyList())
    val sources: StateFlow<List<LoadedLocalSource>> = _sources.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    val httpClient: OkHttpClient get() = networkHelper.client

    suspend fun ensureLoaded() {
        if (loadedFromDisk) return
        stateMutex.withLock {
            if (loadedFromDisk) return
            withContext(Dispatchers.IO) {
                rootDir.mkdirs()
                extensionsDir.mkdirs()
                _repos.value = readReposFromDisk()
                _installed.value = readInstalledFromDisk()
                _available.value = readCatalogFromDisk()
                reloadAllInstalledLocked()
                loadedFromDisk = true
            }
        }
    }

    suspend fun addRepository(rawUrl: String): LocalExtensionRepo = withContext(Dispatchers.IO) {
        ensureLoaded()
        val (repo, exts) = ExtensionRepoParser.fetchRepository(rawUrl, httpClient)
        stateMutex.withLock {
            val nextRepos = _repos.value.filterNot { it.url.equals(repo.url, ignoreCase = true) } + repo
            val nextAvail = _available.value.filterNot { it.repoUrl.equals(repo.url, ignoreCase = true) } + exts
            _repos.value = nextRepos
            _available.value = nextAvail
            writeReposToDisk(nextRepos)
            writeCatalogToDisk(nextAvail)
        }
        repo
    }

    suspend fun removeRepository(repoUrl: String) = withContext(Dispatchers.IO) {
        ensureLoaded()
        stateMutex.withLock {
            val nextRepos = _repos.value.filterNot { it.url.equals(repoUrl, ignoreCase = true) }
            val nextAvail = _available.value.filterNot { it.repoUrl.equals(repoUrl, ignoreCase = true) }
            _repos.value = nextRepos
            _available.value = nextAvail
            writeReposToDisk(nextRepos)
            writeCatalogToDisk(nextAvail)
        }
    }

    suspend fun fetchExtensions(refreshOnline: Boolean = false): List<RemoteMangaExtension> = withContext(Dispatchers.IO) {
        ensureLoaded()
        if (refreshOnline && _repos.value.isNotEmpty()) {
            val refreshedRepos = ArrayList<LocalExtensionRepo>()
            val refreshedAvail = ArrayList<LocalRepoExtension>()
            var lastError: Throwable? = null
            var anySucceeded = false
            for (repo in _repos.value) {
                try {
                    val (updatedRepo, exts) = ExtensionRepoParser.fetchRepository(repo.url, httpClient)
                    refreshedRepos += updatedRepo.copy(addedAt = repo.addedAt)
                    refreshedAvail += exts
                    anySucceeded = true
                } catch (e: Throwable) {
                    lastError = e
                    refreshedRepos += repo
                    refreshedAvail += _available.value.filter { it.repoUrl.equals(repo.url, ignoreCase = true) }
                }
            }
            if (!anySucceeded && lastError != null) {
                throw lastError
            }
            stateMutex.withLock {
                _repos.value = refreshedRepos
                _available.value = refreshedAvail
                writeReposToDisk(refreshedRepos)
                writeCatalogToDisk(refreshedAvail)
            }
        }
        buildMergedExtensionList()
    }

    fun buildMergedExtensionList(): List<RemoteMangaExtension> {
        val installedByPkg = _installed.value.associateBy { it.pkgName }
        val availableByPkg = LinkedHashMap<String, LocalRepoExtension>()
        for (ext in _available.value) {
            val prev = availableByPkg[ext.pkgName]
            if (prev == null || ext.versionCode > prev.versionCode) {
                availableByPkg[ext.pkgName] = ext
            }
        }

        val out = ArrayList<RemoteMangaExtension>(installedByPkg.size + availableByPkg.size)
        val seen = HashSet<String>()

        for ((pkg, inst) in installedByPkg) {
            seen += pkg
            val avail = availableByPkg[pkg]
            val hasUpdate = avail != null && avail.versionCode > inst.versionCode
            out += RemoteMangaExtension(
                pkgName = pkg,
                name = inst.name,
                lang = inst.lang,
                versionName = if (hasUpdate) "${inst.versionName} → ${avail!!.versionName}" else inst.versionName,
                versionCode = inst.versionCode,
                iconUrl = avail?.iconUrl ?: inst.iconUrl,
                isInstalled = true,
                hasUpdate = hasUpdate,
                isObsolete = avail == null && _available.value.isNotEmpty(),
                isNsfw = inst.isNsfw,
                repo = avail?.repoName?.ifBlank { avail.repoUrl } ?: inst.repoName.ifBlank { inst.repoUrl },
            )
        }

        for ((pkg, avail) in availableByPkg) {
            if (!seen.add(pkg)) continue
            out += RemoteMangaExtension(
                pkgName = pkg,
                name = avail.name,
                lang = avail.lang,
                versionName = avail.versionName,
                versionCode = avail.versionCode,
                iconUrl = avail.iconUrl,
                isInstalled = false,
                hasUpdate = false,
                isObsolete = false,
                isNsfw = avail.isNsfw,
                repo = avail.repoName.ifBlank { avail.repoUrl },
            )
        }
        return out
    }

    suspend fun installOrUpdateExtension(pkgName: String): RemoteMangaExtension = withContext(Dispatchers.IO) {
        ensureLoaded()
        val candidate = _available.value
            .filter { it.pkgName == pkgName }
            .maxByOrNull { it.versionCode }
            ?: throw IOException("Extension $pkgName was not found in any added repository.")

        val downloadUrl = if (loader.preferJarArtifact && !candidate.jarUrl.isNullOrBlank()) {
            candidate.jarUrl
        } else {
            candidate.apkUrl.ifBlank { candidate.jarUrl.orEmpty() }
        }
        if (downloadUrl.isBlank()) {
            throw IOException("Repository entry for ${candidate.name} has no downloadable package URL.")
        }

        val extDir = File(extensionsDir, sanitizePkgDir(pkgName)).apply { mkdirs() }
        val isJar = downloadUrl.substringBefore('?').endsWith(".jar", ignoreCase = true)
        val tmpFile = File(extDir, if (isJar) "download.jar.part" else "download.apk.part")
        downloadFile(downloadUrl, tmpFile, maxBytes = 64L * 1024 * 1024)

        val finalArtifact = File(extDir, if (isJar) "ext.jar" else "ext.apk")
        // Unload previous classloader before swapping artifact on disk (Windows locks open JARs!)
        stateMutex.withLock {
            loadedByPkg.remove(pkgName)?.closeQuietly()
            File(extDir, "ext.jar").delete()
            File(extDir, "ext.apk").delete()
            if (!tmpFile.renameTo(finalArtifact)) {
                tmpFile.copyTo(finalArtifact, overwrite = true)
                tmpFile.delete()
            }

            val loaded = try {
                loader.loadExtension(pkgName, finalArtifact, extDir)
            } catch (e: Throwable) {
                finalArtifact.delete()
                throw IOException("Could not load ${candidate.name}: ${e.message ?: e.javaClass.simpleName}", e)
            }

            loadedByPkg[pkgName] = loaded
            val installedRecord = InstalledLocalExtension(
                pkgName = pkgName,
                name = candidate.name,
                lang = candidate.lang,
                versionName = candidate.versionName,
                versionCode = candidate.versionCode,
                libVersion = candidate.libVersion,
                iconUrl = candidate.iconUrl,
                isNsfw = candidate.isNsfw,
                repoUrl = candidate.repoUrl,
                repoName = candidate.repoName,
                artifactPath = finalArtifact.absolutePath,
            )
            val nextInstalled = _installed.value.filterNot { it.pkgName == pkgName } + installedRecord
            _installed.value = nextInstalled
            writeInstalledToDisk(nextInstalled)
            rebuildSourcesSnapshotLocked()
        }

        buildMergedExtensionList().first { it.pkgName == pkgName }
    }

    suspend fun uninstallExtension(pkgName: String): RemoteMangaExtension? = withContext(Dispatchers.IO) {
        ensureLoaded()
        stateMutex.withLock {
            loadedByPkg.remove(pkgName)?.closeQuietly()
            val extDir = File(extensionsDir, sanitizePkgDir(pkgName))
            extDir.deleteRecursively()
            val nextInstalled = _installed.value.filterNot { it.pkgName == pkgName }
            _installed.value = nextInstalled
            writeInstalledToDisk(nextInstalled)
            rebuildSourcesSnapshotLocked()
        }
        buildMergedExtensionList().firstOrNull { it.pkgName == pkgName }
    }

    suspend fun fetchSources(): List<RemoteMangaSource> = withContext(Dispatchers.IO) {
        ensureLoaded()
        _sources.value.map { it.toRemoteMangaSource() }.sortedBy { it.displayName.lowercase(Locale.ROOT) }
    }

    fun sourceById(sourceId: String): LoadedLocalSource? = sourcesById[sourceId]

    suspend fun fetchSourceManga(
        sourceId: String,
        type: SourceFetchType,
        page: Int = 1,
        query: String? = null,
    ): RemoteSourcePage = withContext(Dispatchers.IO) {
        ensureLoaded()
        val entry = sourcesById[sourceId]
            ?: throw IOException("Source is not installed. Install its extension first.")
        val src = entry.source
        val safePage = page.coerceAtLeast(1)
        val result = when (type) {
            SourceFetchType.POPULAR -> src.getPopularManga(safePage)
            SourceFetchType.LATEST -> if (src.supportsLatest) src.getLatestUpdates(safePage) else src.getPopularManga(safePage)
            SourceFetchType.SEARCH -> src.getSearchManga(safePage, query.orEmpty(), src.getFilterList())
        }
        val mangas = result.mangas.map { sManga -> sMangaToRemoteSeries(entry, sManga) }
        RemoteSourcePage(hasNextPage = result.hasNextPage, mangas = mangas)
    }

    suspend fun fetchMangaDetailAndChapters(
        sourceId: String,
        mangaUrl: String,
        fallbackTitle: String = "",
    ): Pair<RemoteMangaSeries, List<RemoteMangaChapter>> = withContext(Dispatchers.IO) {
        ensureLoaded()
        val entry = sourcesById[sourceId]
            ?: throw IOException("Source is not installed. Install or reinstall its extension.")
        val src = entry.source
        val seedManga = SManga.create().apply {
            url = mangaUrl
            title = fallbackTitle
        }
        val update = src.getMangaUpdate(
            manga = seedManga,
            chapters = emptyList(),
            fetchDetails = true,
            fetchChapters = true,
        )
        val detailManga = runCatching { update.manga() }.getOrDefault(seedManga)
        if (detailManga.url.isBlank()) detailManga.url = mangaUrl
        if (detailManga.title.isBlank()) detailManga.title = fallbackTitle
        val sChapters = runCatching { update.chapters() }.getOrElse { emptyList() }
        val mangaRemoteId = localMangaRemoteId(sourceId, mangaUrl)
        val now = System.currentTimeMillis()
        // Mihon sources return chapters newest-first (index 0 = latest); sourceOrder is ascending (1 = oldest).
        val total = sChapters.size
        val chapters = sChapters.mapIndexed { idx, ch ->
            @Suppress("DEPRECATION")
            val chNum = ch.chapter_number
            @Suppress("DEPRECATION")
            val scanlator = ch.scanlators.joinToString(", ").ifBlank { ch.scanlator.orEmpty() }
            val chUrl = runCatching { ch.url }.getOrDefault("")
            val chName = runCatching { ch.name }.getOrDefault("Chapter ${total - idx}")
            RemoteMangaChapter(
                remoteId = localMangaRemoteId(sourceId, "$mangaUrl|$chUrl"),
                mangaRemoteId = mangaRemoteId,
                name = chName,
                chapterNumber = chNum,
                scanlator = scanlator,
                uploadDate = ch.date_upload,
                fetchedAt = now,
                pageCount = 0,
                isRead = false,
                isBookmarked = false,
                lastPageRead = 0,
                lastReadAt = 0L,
                isDownloaded = false,
                sourceOrder = total - idx,
                url = chUrl,
            )
        }
        val remoteSeries = sMangaToRemoteSeries(entry, detailManga).copy(
            remoteId = mangaRemoteId,
            url = mangaUrl,
            totalChapters = chapters.size,
            latestChapterAt = chapters.maxOfOrNull { maxOf(it.uploadDate, it.fetchedAt) } ?: 0L,
        )
        remoteSeries to chapters
    }

    suspend fun fetchChapterPages(
        sourceId: String,
        chapterUrl: String,
        chapterName: String = "",
    ): List<LocalChapterPage> = withContext(Dispatchers.IO) {
        ensureLoaded()
        val entry = sourcesById[sourceId]
            ?: throw IOException("Source is not installed.")
        val src = entry.source
        val sChapter = SChapter.create().apply {
            url = chapterUrl
            name = chapterName
        }
        val rawPages = src.getPageList(sChapter)
        rawPages.mapIndexed { idx, page ->
            val resolvedUrl = page.imageUrl?.takeIf { it.isNotBlank() }
                ?: if (src is HttpSource && page.url.isNotBlank()) {
                    runCatching { src.getImageUrl(page) }.getOrNull()?.also { page.imageUrl = it }
                } else null
            LocalChapterPage(index = idx, page = page, imageUrl = resolvedUrl)
        }
    }

    suspend fun downloadPageImage(
        sourceId: String,
        localPage: LocalChapterPage,
        destination: File,
        maxBytes: Long = 32L * 1024 * 1024,
    ): Long = withContext(Dispatchers.IO) {
        ensureLoaded()
        val entry = sourcesById[sourceId]
            ?: throw IOException("Source is not installed.")
        val src = entry.source
        val page = localPage.page
        if (page.imageUrl.isNullOrBlank()) {
            val resolved = if (src is HttpSource && page.url.isNotBlank()) {
                src.getImageUrl(page)
            } else {
                localPage.imageUrl.orEmpty()
            }
            if (resolved.isBlank()) throw IOException("Page has no image URL.")
            page.imageUrl = resolved
        }
        if (src is HttpSource) {
            src.getImage(page).use { resp ->
                writeResponseBodyAtomically(resp.body, destination, maxBytes)
            }
        } else {
            val url = page.imageUrl ?: throw IOException("Page has no image URL.")
            downloadFile(url, destination, maxBytes = maxBytes)
        }
    }

    suspend fun downloadImageForSource(
        sourceId: String?,
        imageUrl: String,
        destination: File,
        maxBytes: Long = 16L * 1024 * 1024,
    ): Long = withContext(Dispatchers.IO) {
        ensureLoaded()
        val httpSrc = sourceId?.let { sourcesById[it]?.source as? HttpSource }
        val client = httpSrc?.client ?: httpClient
        val request = if (httpSrc != null) {
            GET(imageUrl, httpSrc.headers)
        } else {
            Request.Builder().url(imageUrl).header("Accept", "image/*").build()
        }
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Image request failed with HTTP ${resp.code}.")
            writeResponseBodyAtomically(resp.body, destination, maxBytes)
        }
    }

    private fun sMangaToRemoteSeries(entry: LoadedLocalSource, sManga: SManga): RemoteMangaSeries {
        val url = runCatching { sManga.url }.getOrDefault("")
        val title = runCatching { sManga.title }.getOrDefault("").ifBlank { url }
        @Suppress("DEPRECATION")
        val genres = sManga.genres.ifEmpty {
            sManga.genre.orEmpty().split(',').map { it.trim() }.filter { it.isNotBlank() }
        }
        return RemoteMangaSeries(
            remoteId = localMangaRemoteId(entry.idString, url),
            title = title,
            author = sManga.author.orEmpty(),
            artist = sManga.artist.orEmpty(),
            description = sManga.description.orEmpty(),
            status = sMangaStatusToString(sManga.status),
            genres = genres,
            sourceId = entry.idString,
            sourceName = entry.source.name,
            thumbnailUrl = sManga.thumbnail_url?.takeIf { it.isNotBlank() },
            inLibrary = false,
            url = url,
        )
    }

    private fun reloadAllInstalledLocked() {
        loadedByPkg.values.forEach { it.closeQuietly() }
        loadedByPkg.clear()
        val validInstalled = ArrayList<InstalledLocalExtension>()
        for (ext in _installed.value) {
            val file = File(ext.artifactPath)
            if (!file.isFile) continue
            val extDir = file.parentFile ?: continue
            val loaded = runCatching { loader.loadExtension(ext.pkgName, file, extDir) }.getOrNull()
            if (loaded != null) {
                loadedByPkg[ext.pkgName] = loaded
                validInstalled += ext
            }
        }
        if (validInstalled.size != _installed.value.size) {
            _installed.value = validInstalled
            writeInstalledToDisk(validInstalled)
        }
        rebuildSourcesSnapshotLocked()
    }

    private fun rebuildSourcesSnapshotLocked() {
        sourcesById.clear()
        val instMap = _installed.value.associateBy { it.pkgName }
        val availMap = _available.value.associateBy { it.pkgName }
        val list = ArrayList<LoadedLocalSource>()
        for ((pkg, loaded) in loadedByPkg) {
            val icon = availMap[pkg]?.iconUrl ?: instMap[pkg]?.iconUrl
            for (src in loaded.sources) {
                val entry = LoadedLocalSource(source = src, pkgName = pkg, iconUrl = icon)
                sourcesById[entry.idString] = entry
                list += entry
            }
        }
        _sources.value = list
    }

    private fun downloadFile(url: String, destination: File, maxBytes: Long): Long {
        val req = Request.Builder().url(url).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Download failed with HTTP ${resp.code} for $url")
            return writeResponseBodyAtomically(resp.body, destination, maxBytes)
        }
    }

    private fun writeResponseBodyAtomically(
        body: okhttp3.ResponseBody,
        destination: File,
        maxBytes: Long,
    ): Long {
        if (body.contentLength() > maxBytes) throw IOException("File exceeds maximum allowed size.")
        destination.parentFile?.mkdirs()
        val temp = File(destination.parentFile, "${destination.name}.${System.nanoTime()}.part")
        try {
            var total = 0L
            body.byteStream().use { input ->
                temp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        total += n
                        if (total > maxBytes) throw IOException("File exceeds maximum allowed size.")
                        output.write(buf, 0, n)
                    }
                    output.flush()
                }
            }
            if (total <= 0L) throw IOException("Empty download response.")
            if (destination.exists()) destination.delete()
            if (!temp.renameTo(destination)) {
                temp.copyTo(destination, overwrite = true)
                temp.delete()
            }
            return total
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private fun sanitizePkgDir(pkgName: String): String =
        pkgName.replace(Regex("[^A-Za-z0-9._-]"), "_")

    // -------------------------------------------------------------------------
    // JSON Persistence (repos.json, installed.json, catalog.json)
    // -------------------------------------------------------------------------

    private fun readReposFromDisk(): List<LocalExtensionRepo> {
        if (!reposFile.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(reposFile.readText(Charsets.UTF_8))
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                LocalExtensionRepo(
                    url = o.getString("url"),
                    name = o.optString("name", o.getString("url")),
                    badgeLabel = o.optString("badgeLabel"),
                    website = o.optString("website"),
                    iconUrl = o.optString("iconUrl").takeIf { it.isNotBlank() },
                    signingKey = o.optString("signingKey"),
                    extensionCount = o.optInt("extensionCount", 0),
                    addedAt = o.optLong("addedAt", 0L),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writeReposToDisk(list: List<LocalExtensionRepo>) {
        val arr = JSONArray()
        for (r in list) {
            arr.put(
                JSONObject()
                    .put("url", r.url)
                    .put("name", r.name)
                    .put("badgeLabel", r.badgeLabel)
                    .put("website", r.website)
                    .put("iconUrl", r.iconUrl.orEmpty())
                    .put("signingKey", r.signingKey)
                    .put("extensionCount", r.extensionCount)
                    .put("addedAt", r.addedAt),
            )
        }
        atomicWriteText(reposFile, arr.toString(2))
    }

    private fun readInstalledFromDisk(): List<InstalledLocalExtension> {
        if (!installedFile.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(installedFile.readText(Charsets.UTF_8))
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                InstalledLocalExtension(
                    pkgName = o.getString("pkgName"),
                    name = o.optString("name"),
                    lang = o.optString("lang", "all"),
                    versionName = o.optString("versionName"),
                    versionCode = o.optLong("versionCode", 0L),
                    libVersion = o.optString("libVersion", "1.6"),
                    iconUrl = o.optString("iconUrl").takeIf { it.isNotBlank() },
                    isNsfw = o.optBoolean("isNsfw", false),
                    repoUrl = o.optString("repoUrl"),
                    repoName = o.optString("repoName"),
                    artifactPath = o.getString("artifactPath"),
                    installedAt = o.optLong("installedAt", 0L),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writeInstalledToDisk(list: List<InstalledLocalExtension>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(
                JSONObject()
                    .put("pkgName", e.pkgName)
                    .put("name", e.name)
                    .put("lang", e.lang)
                    .put("versionName", e.versionName)
                    .put("versionCode", e.versionCode)
                    .put("libVersion", e.libVersion)
                    .put("iconUrl", e.iconUrl.orEmpty())
                    .put("isNsfw", e.isNsfw)
                    .put("repoUrl", e.repoUrl)
                    .put("repoName", e.repoName)
                    .put("artifactPath", e.artifactPath)
                    .put("installedAt", e.installedAt),
            )
        }
        atomicWriteText(installedFile, arr.toString(2))
    }

    private fun readCatalogFromDisk(): List<LocalRepoExtension> {
        if (!catalogFile.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(catalogFile.readText(Charsets.UTF_8))
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                LocalRepoExtension(
                    pkgName = o.getString("pkgName"),
                    name = o.optString("name"),
                    lang = o.optString("lang", "all"),
                    versionName = o.optString("versionName"),
                    versionCode = o.optLong("versionCode", 0L),
                    libVersion = o.optString("libVersion", "1.6"),
                    apkUrl = o.optString("apkUrl"),
                    jarUrl = o.optString("jarUrl").takeIf { it.isNotBlank() },
                    iconUrl = o.optString("iconUrl").takeIf { it.isNotBlank() },
                    isNsfw = o.optBoolean("isNsfw", false),
                    repoUrl = o.optString("repoUrl"),
                    repoName = o.optString("repoName"),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writeCatalogToDisk(list: List<LocalRepoExtension>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(
                JSONObject()
                    .put("pkgName", e.pkgName)
                    .put("name", e.name)
                    .put("lang", e.lang)
                    .put("versionName", e.versionName)
                    .put("versionCode", e.versionCode)
                    .put("libVersion", e.libVersion)
                    .put("apkUrl", e.apkUrl)
                    .put("jarUrl", e.jarUrl.orEmpty())
                    .put("iconUrl", e.iconUrl.orEmpty())
                    .put("isNsfw", e.isNsfw)
                    .put("repoUrl", e.repoUrl)
                    .put("repoName", e.repoName),
            )
        }
        atomicWriteText(catalogFile, arr.toString())
    }

    private fun atomicWriteText(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }
}
