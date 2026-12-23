package app.dandelion.reader.desktop

import app.dandelion.reader.data.sanitizeFileName
import app.dandelion.reader.data.sanitizePdfFileName
import app.dandelion.reader.data.stableHash
import com.sun.jna.Native
import com.sun.jna.Structure
import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Shell32Util
import com.sun.jna.win32.StdCallLibrary
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.io.File
import java.net.URI
import java.util.Locale

/**
 * Resolves standard Windows / desktop directories for Dandelion Reader:
 * - User downloads (Books PDFs & Manga chapters): `<User Documents>\DandelionReader\`
 * - Internal app data (SQLite DB, DPAPI credentials, preferences, caches): `%LOCALAPPDATA%\DandelionReader\`
 */
class DesktopPaths(
    val appDataDir: File = defaultAppDataDir(),
    val downloadsRootDir: File = defaultDownloadsRootDir(),
) {
    val databaseFile: File get() = File(appDataDir, "library.db")
    val preferencesFile: File get() = File(appDataDir, "preferences.json")
    val secretsDir: File get() = File(appDataDir, "secrets").apply { mkdirs() }
    val coversDir: File get() = File(appDataDir, "covers").apply { mkdirs() }
    val renderCacheDir: File get() = File(appDataDir, "render-cache").apply { mkdirs() }
    val mangaTempCacheDir: File get() = File(appDataDir, "manga-cache").apply { mkdirs() }

    /** `<Documents>\DandelionReader\Books` */
    val booksDownloadDir: File get() = File(downloadsRootDir, "Books").apply { mkdirs() }

    /** `<Documents>\DandelionReader\Manga` */
    val mangaDownloadDir: File get() = File(downloadsRootDir, "Manga").apply { mkdirs() }

    fun ensureDirectories() {
        appDataDir.mkdirs()
        downloadsRootDir.mkdirs()
        booksDownloadDir.mkdirs()
        mangaDownloadDir.mkdirs()
        secretsDir.mkdirs()
        coversDir.mkdirs()
        renderCacheDir.mkdirs()
        mangaTempCacheDir.mkdirs()
    }

    /**
     * Produces a human-readable destination path inside `<Documents>\DandelionReader\Books\`.
     * Uses `<Title>.pdf` when available, appending a short stable suffix only on collision with another book.
     */
    fun bookDownloadFile(bookId: String, title: String, existingPath: String? = null): File {
        if (!existingPath.isNullOrBlank()) {
            val existing = File(existingPath)
            if (existing.parentFile?.canonicalFile == booksDownloadDir.canonicalFile) {
                return existing
            }
        }
        val cleanName = sanitizePdfFileName(title)
        val primary = File(booksDownloadDir, cleanName)
        if (!primary.exists()) return primary
        val stem = cleanName.removeSuffix(".pdf")
        return File(booksDownloadDir, "${stem} (${stableHash(bookId).take(6)}).pdf")
    }

    /**
     * Produces `<Documents>\DandelionReader\Manga\<Series Title>\<Chapter Name>\`.
     */
    fun mangaChapterDownloadDir(seriesTitle: String, chapterName: String, chapterRemoteId: Int): File {
        val seriesFolder = sanitizeFileName(seriesTitle, maxLen = 72, fallback = "Manga")
        val chapterFolder = sanitizeFileName(chapterName, maxLen = 72, fallback = "Chapter $chapterRemoteId")
        return File(File(mangaDownloadDir, seriesFolder), chapterFolder).apply { mkdirs() }
    }

    companion object {
        val isWindows: Boolean = System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("win")
        val isMac: Boolean = System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("mac")

        fun resolveUserDocumentsDir(): File {
            if (isWindows) {
                // Uses Win32 KnownFolders (handles OneDrive / redirected Documents folders accurately)
                val known = runCatching { Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Documents) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::File)
                if (known != null && (known.isDirectory || known.parentFile?.isDirectory == true)) {
                    return known
                }
                val userProfile = System.getenv("USERPROFILE")?.takeIf { it.isNotBlank() }
                if (userProfile != null) {
                    return File(userProfile, "Documents")
                }
            }
            val home = File(System.getProperty("user.home", "."))
            return File(home, "Documents")
        }

        fun defaultDownloadsRootDir(): File = File(resolveUserDocumentsDir(), "DandelionReader")

        fun defaultAppDataDir(): File = when {
            isWindows -> {
                val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                    ?: File(System.getProperty("user.home", "."), "AppData/Local").path
                File(localAppData, "DandelionReader")
            }
            isMac -> File(System.getProperty("user.home", "."), "Library/Application Support/DandelionReader")
            else -> {
                val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
                    ?: File(System.getProperty("user.home", "."), ".local/share").path
                File(xdg, "DandelionReader")
            }
        }
    }
}

object WindowsPlatform {
    private const val ES_CONTINUOUS = 0x80000000.toInt()
    private const val ES_DISPLAY_REQUIRED = 0x00000002

    private interface WinKernel32 : StdCallLibrary {
        fun SetThreadExecutionState(esFlags: Int): Int
        fun GetSystemPowerStatus(result: SystemPowerStatus): Boolean
    }

    @Structure.FieldOrder("acLineStatus", "batteryFlag", "batteryLifePercent", "systemStatusFlag", "batteryLifeTime", "batteryFullLifeTime")
    class SystemPowerStatus : Structure() {
        @JvmField var acLineStatus: Byte = 0
        @JvmField var batteryFlag: Byte = 0
        @JvmField var batteryLifePercent: Byte = 0
        @JvmField var systemStatusFlag: Byte = 0
        @JvmField var batteryLifeTime: Int = 0
        @JvmField var batteryFullLifeTime: Int = 0
    }

    private val kernel32: WinKernel32? by lazy {
        if (!DesktopPaths.isWindows) null
        else runCatching { Native.load("kernel32", WinKernel32::class.java) }.getOrNull()
    }

    fun setKeepAwake(enabled: Boolean) {
        val k = kernel32 ?: return
        runCatching {
            val flags = if (enabled) ES_CONTINUOUS or ES_DISPLAY_REQUIRED else ES_CONTINUOUS
            k.SetThreadExecutionState(flags)
        }
    }

    /** Returns laptop battery percentage (0..100), or null on desktop PCs without a battery. */
    fun getBatteryPercent(): Int? {
        val k = kernel32 ?: return null
        return runCatching {
            val status = SystemPowerStatus()
            if (!k.GetSystemPowerStatus(status)) return@runCatching null
            val flag = status.batteryFlag.toInt() and 0xFF
            val pct = status.batteryLifePercent.toInt() and 0xFF
            if (flag == 128 || pct > 100) null else pct
        }.getOrNull()
    }

    fun openInFileManager(target: File) {
        runCatching {
            if (DesktopPaths.isWindows) {
                if (target.isFile) {
                    ProcessBuilder("explorer.exe", "/select,${target.absolutePath}").start()
                } else {
                    target.mkdirs()
                    ProcessBuilder("explorer.exe", target.absolutePath).start()
                }
            } else if (Desktop.isDesktopSupported()) {
                val dir = if (target.isDirectory) target else target.parentFile ?: target
                dir.mkdirs()
                Desktop.getDesktop().open(dir)
            }
        }
    }

    fun openExternalUri(uri: String): Boolean {
        val lower = uri.trim().lowercase(Locale.ROOT)
        if (!lower.startsWith("https://") && !lower.startsWith("http://") && !lower.startsWith("mailto:")) {
            return false
        }
        return runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(uri.trim()))
                true
            } else false
        }.getOrDefault(false)
    }

    fun pickPdfFiles(parent: Frame? = null): List<File> {
        return runCatching {
            val dialog = FileDialog(parent, "Import PDF Books", FileDialog.LOAD).apply {
                isMultipleMode = true
                setFilenameFilter { _, name -> name.endsWith(".pdf", ignoreCase = true) }
                file = "*.pdf"
                isVisible = true
            }
            dialog.files.filter { it.isFile && it.name.endsWith(".pdf", ignoreCase = true) }
        }.getOrDefault(emptyList())
    }

    fun pickExportPdfFile(defaultName: String, initialDir: File, parent: Frame? = null): File? {
        return runCatching {
            val dialog = FileDialog(parent, "Save PDF Copy", FileDialog.SAVE).apply {
                directory = initialDir.absolutePath
                file = defaultName
                isVisible = true
            }
            val dir = dialog.directory ?: return@runCatching null
            val name = dialog.file ?: return@runCatching null
            File(dir, if (name.endsWith(".pdf", ignoreCase = true)) name else "$name.pdf")
        }.getOrNull()
    }

    private var trayIcon: TrayIcon? = null

    fun showNotification(title: String, body: String) {
        runCatching {
            if (!SystemTray.isSupported()) return
            val icon = trayIcon ?: run {
                val img = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).apply {
                    val g = createGraphics()
                    g.color = java.awt.Color(0xC8, 0xD9, 0xC1)
                    g.fillOval(2, 2, 12, 12)
                    g.dispose()
                }
                TrayIcon(img, "Dandelion Reader").apply {
                    isImageAutoSize = true
                    SystemTray.getSystemTray().add(this)
                    trayIcon = this
                }
            }
            icon.displayMessage(title, body, TrayIcon.MessageType.INFO)
        }
    }
}
