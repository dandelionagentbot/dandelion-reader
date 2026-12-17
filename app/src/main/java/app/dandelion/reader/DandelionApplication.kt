package app.dandelion.reader

import android.app.Application
import android.content.Context
import androidx.room.Room
import app.dandelion.reader.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache

class DandelionApplication : Application(), SingletonImageLoader.Factory {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val database by lazy {
        Room.databaseBuilder(this, LibraryDatabase::class.java, "library.db")
            .addMigrations(
                LibraryDatabase.MIGRATION_1_2,
                LibraryDatabase.MIGRATION_2_3,
                LibraryDatabase.MIGRATION_3_4,
                LibraryDatabase.MIGRATION_4_5,
            )
            .build()
    }
    val connections by lazy { SecureConnectionStore(this) }
    val suwayomiConnections by lazy { SecureSuwayomiStore(this) }
    val preferences by lazy { Preferences(this) }
    val appThemeFlow: StateFlow<AppTheme> by lazy {
        preferences.values
            .map { it.appTheme }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, AppTheme.GREEN)
    }
    val repository by lazy { LibraryRepository(this, database.library(), connections, preferences, applicationScope) }
    val mangaRepository by lazy {
        MangaRepository(this, database.manga(), database.library(), suwayomiConnections, preferences, applicationScope)
    }
    val initialized = CompletableDeferred<Unit>()

    override fun newImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.10).build() }.build()

    override fun onCreate() {
        super.onCreate()
        applicationScope.launch {
            appThemeFlow.collect { theme ->
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    getSystemService(android.app.UiModeManager::class.java)
                        .setApplicationNightMode(
                            if (theme.isLight) android.app.UiModeManager.MODE_NIGHT_NO
                            else android.app.UiModeManager.MODE_NIGHT_YES,
                        )
                }
            }
        }
        applicationScope.launch {
            connections.load()
            suwayomiConnections.load()
            initialized.complete(Unit)
            repository.reconcileDownloads()
            mangaRepository.reconcileDownloads()
            val prefs = preferences.values.first()
            MangaUpdateScheduler.syncSchedule(this@DandelionApplication, prefs.mangaNotifyNewChapters)
        }
    }
}
