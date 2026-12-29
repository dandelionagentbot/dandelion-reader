package app.dandelion.reader

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import androidx.room.Room
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.localmanga.AndroidExtensionLoader
import app.dandelion.reader.localmanga.LocalMangaEngine
import app.dandelion.reader.localmanga.MihonInjektBootstrap
import app.dandelion.reader.reader.PdfDocumentTools
import app.dandelion.reader.reader.PdfPrewarmer
import app.dandelion.reader.reader.PdfRenderDiskCache
import app.dandelion.reader.tts.SupertonicModelManager
import eu.kanade.tachiyomi.network.NetworkHelper
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache

class DandelionApplication : Application(), SingletonImageLoader.Factory {
    private val backgroundExceptionHandler = CoroutineExceptionHandler { _, _ -> }
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + backgroundExceptionHandler)
    val database by lazy {
        Room.databaseBuilder(this, LibraryDatabase::class.java, "library.db")
            .addMigrations(
                LibraryDatabase.MIGRATION_1_2,
                LibraryDatabase.MIGRATION_2_3,
                LibraryDatabase.MIGRATION_3_4,
                LibraryDatabase.MIGRATION_4_5,
                LibraryDatabase.MIGRATION_5_6,
                LibraryDatabase.MIGRATION_6_7,
                LibraryDatabase.MIGRATION_7_8,
                LibraryDatabase.MIGRATION_8_9,
                LibraryDatabase.MIGRATION_9_10,
                LibraryDatabase.MIGRATION_10_11,
                LibraryDatabase.MIGRATION_11_12,
                LibraryDatabase.MIGRATION_12_13,
            )
            .build()
    }
    val connections by lazy { SecureConnectionStore(this) }
    val suwayomiConnections by lazy { SecureSuwayomiStore(this) }
    val shelfmarkConnections by lazy { SecureShelfmarkStore(this) }
    val openRouterStore by lazy { SecureOpenRouterStore(this) }
    val preferences by lazy { Preferences(this) }
    val appThemeFlow: StateFlow<AppTheme> by lazy {
        preferences.values
            .map { it.appTheme }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, AppTheme.GREEN)
    }
    val appLanguageFlow: StateFlow<AppLanguage> by lazy {
        preferences.values
            .map { it.appLanguage }
            .distinctUntilChanged()
            .onEach { AppI18n.currentLanguage = it }
            .stateIn(applicationScope, SharingStarted.Eagerly, AppLanguage.ENGLISH)
    }
    val pdfDiskCache by lazy { PdfRenderDiskCache(this) }
    val repository by lazy {
        LibraryRepository(
            context = this,
            dao = database.library(),
            connections = connections,
            preferences = preferences,
            scope = applicationScope,
            onPdfRemoved = { bookId, file ->
                pdfPrewarmer.evict(bookId)
                pdfDiskCache.evictFile(file)
            },
        )
    }
    val shelfmarkRepository by lazy {
        ShelfmarkRepository(
            context = this,
            store = shelfmarkConnections,
            scope = applicationScope,
            onDownloadCompleted = { repository.refresh(forceFull = true) },
        )
    }
    val localMangaEngine by lazy {
        val networkHelper = NetworkHelper(this)
        MihonInjektBootstrap.ensureInitialized(this, this, networkHelper)
        LocalMangaEngine(
            rootDir = File(filesDir, "local_manga"),
            networkHelper = networkHelper,
            loader = AndroidExtensionLoader(this),
        )
    }
    val mangaRepository by lazy {
        MangaRepository(this, database.manga(), database.library(), suwayomiConnections, preferences, applicationScope, localMangaEngine)
    }
    val pdfPrewarmer by lazy { PdfPrewarmer(this) }
    val ttsModelManager by lazy { SupertonicModelManager(File(filesDir, "tts/supertonic3")) }
    val appUpdater by lazy { AndroidAppUpdater(this, applicationScope) }
    val initialized = CompletableDeferred<Unit>()
    private val memoryTrimListeners = CopyOnWriteArrayList<(Int) -> Unit>()

    fun registerMemoryTrimListener(listener: (Int) -> Unit): () -> Unit {
        memoryTrimListeners.add(listener)
        return { memoryTrimListeners.remove(listener) }
    }

    override fun newImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.15).build() }.build()

    override fun onCreate() {
        super.onCreate()
        // Touch eager state flows so language and theme start loading immediately.
        appLanguageFlow
        applicationScope.launch {
            try {
                connections.load()
                suwayomiConnections.load()
                shelfmarkConnections.load()
                openRouterStore.load()
            } finally {
                initialized.complete(Unit)
            }
            runCatching { repository.reconcileDownloads() }
            runCatching { mangaRepository.reconcileDownloads() }
            runCatching {
                val prefs = preferences.values.first()
                MangaUpdateScheduler.syncSchedule(this@DandelionApplication, prefs.mangaNotifyNewChapters)
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        val shouldClear = level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (shouldClear) {
            pdfPrewarmer.clear()
            PdfDocumentTools.clearSearchCaches()
        }
        for (listener in memoryTrimListeners) {
            runCatching { listener(level) }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        @Suppress("DEPRECATION")
        super.onLowMemory()
        pdfPrewarmer.clear()
        PdfDocumentTools.clearSearchCaches()
        @Suppress("DEPRECATION")
        for (listener in memoryTrimListeners) {
            runCatching { listener(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) }
        }
    }
}
