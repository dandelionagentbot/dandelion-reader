package app.dandelion.reader.desktop

import app.dandelion.reader.data.BookFormat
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
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter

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
    val localMangaDir: File get() = File(appDataDir, "local-manga").apply { mkdirs() }
    val fontsDir: File get() = File(appDataDir, "fonts").apply { mkdirs() }
    val ttsModelsDir: File get() = File(appDataDir, "tts").apply { mkdirs() }

    /** `<Documents>\DandelionReader\Books` */
    val booksDownloadDir: File get() = File(downloadsRootDir, "Books").apply { mkdirs() }

    /** `<Documents>\DandelionReader\Manga` */
    val mangaDownloadDir: File get() = File(downloadsRootDir, "Manga").apply { mkdirs() }

    /** `<Documents>\DandelionReader\Manga\Local` for individually imported comic files */
    val localComicsDir: File get() = File(mangaDownloadDir, "Local").apply { mkdirs() }

    fun ensureDirectories() {
        appDataDir.mkdirs()
        downloadsRootDir.mkdirs()
        booksDownloadDir.mkdirs()
        mangaDownloadDir.mkdirs()
        localComicsDir.mkdirs()
        secretsDir.mkdirs()
        coversDir.mkdirs()
        renderCacheDir.mkdirs()
        mangaTempCacheDir.mkdirs()
        localMangaDir.mkdirs()
        fontsDir.mkdirs()
        ttsModelsDir.mkdirs()
    }

    /**
     * Produces a human-readable destination path inside `<Documents>\DandelionReader\Books\`.
     * Uses `<Title>.pdf` when available, appending a short stable suffix only on collision with another book.
     */
    fun bookDownloadFile(bookId: String, title: String, existingPath: String? = null, format: BookFormat = BookFormat.PDF): File {
        if (!existingPath.isNullOrBlank()) {
            val existing = File(existingPath)
            if (existing.parentFile?.canonicalFile == booksDownloadDir.canonicalFile) {
                return existing
            }
        }
        val cleanName = sanitizePdfFileName(title).removeSuffix(".pdf") + ".${format.extension}"
        val primary = File(booksDownloadDir, cleanName)
        if (!primary.exists()) return primary
        val stem = primary.nameWithoutExtension
        return File(booksDownloadDir, "${stem} (${stableHash(bookId).take(6)}).${format.extension}")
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
        val isLinux: Boolean = !isWindows && !isMac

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

    internal fun sanitizedLinuxProcessBuilder(vararg command: String): ProcessBuilder =
        ProcessBuilder(*command).apply {
            val env = environment()
            val injectedPreload = env.remove("DANDELION_APPIMAGE_PRELOAD")
            val origPreload = env.remove("DANDELION_ORIG_LD_PRELOAD")
            if (!injectedPreload.isNullOrBlank()) {
                if (origPreload.isNullOrBlank()) {
                    env.remove("LD_PRELOAD")
                } else {
                    env["LD_PRELOAD"] = origPreload
                }
            }
        }

    internal fun findExecutableOnPath(name: String, pathEnv: String? = System.getenv("PATH")): File? {
        if (pathEnv.isNullOrBlank()) return null
        for (dir in pathEnv.split(File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            val candidate = File(dir, name)
            if (candidate.isFile && candidate.canExecute()) return candidate
        }
        return null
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
            } else if (DesktopPaths.isLinux) {
                val dir = if (target.isDirectory) target else target.parentFile ?: target
                dir.mkdirs()
                val xdgOpen = findExecutableOnPath("xdg-open")
                if (xdgOpen != null) {
                    sanitizedLinuxProcessBuilder(xdgOpen.absolutePath, dir.absolutePath).start()
                } else if (Desktop.isDesktopSupported()) {
                    Desktop.getDesktop().open(dir)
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
            if (DesktopPaths.isLinux) {
                val xdgOpen = findExecutableOnPath("xdg-open")
                if (xdgOpen != null) {
                    sanitizedLinuxProcessBuilder(xdgOpen.absolutePath, uri.trim()).start()
                    return@runCatching true
                }
            }
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(uri.trim()))
                true
            } else false
        }.getOrDefault(false)
    }

    /**
     * Picks one or more local PDF files.
     *
     * On Linux, avoids OpenJDK's in-process GTK3 `java.awt.FileDialog` because Skiko's native
     * library exports statically linked FreeType (`FT_*`) symbols that collide with system
     * GTK/Cairo/Pango and break `GtkFileChooserDialog` rendering. Instead, uses out-of-process
     * native desktop pickers (`zenity` / `kdialog` / `qarma`, which also work cleanly on Wayland)
     * with a Swing `JFileChooser` (Java2D) fallback when none is installed.
     */
    fun pickPdfFiles(parent: Frame? = null): List<File> {
        if (DesktopPaths.isLinux) {
            tryLinuxExternalOpenPdfPicker()?.let { return it }
            return pickPdfFilesWithSwing(parent)
        }
        return runCatching {
            val dialog = FileDialog(parent, "Import PDF or EPUB Books", FileDialog.LOAD).apply {
                isMultipleMode = true
                setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in setOf("pdf", "epub") }
                file = "*.pdf;*.epub"
                isVisible = true
            }
            dialog.files.filter { it.isFile && it.name.substringAfterLast('.').lowercase() in setOf("pdf", "epub") }
        }.getOrDefault(emptyList())
    }

    /**
     * Picks a local folder containing PDF/EPUB books (scanned recursively including subfolders).
     *
     * On Linux, uses out-of-process `zenity` / `kdialog` / `qarma` directory dialogs to avoid
     * Skiko FreeType/GTK3 symbol collisions, falling back to Swing `JFileChooser(DIRECTORIES_ONLY)`.
     */
    fun pickFolder(parent: Frame? = null): File? {
        if (DesktopPaths.isLinux) {
            val (handled, picked) = tryLinuxExternalFolderPicker()
            if (handled) return picked
            return pickFolderWithSwing(parent)
        }
        if (DesktopPaths.isMac) {
            return runCatching {
                val prev = System.getProperty("apple.awt.fileDialogForDirectories")
                System.setProperty("apple.awt.fileDialogForDirectories", "true")
                try {
                    val dialog = FileDialog(parent, "Add Local Book Folder", FileDialog.LOAD).apply {
                        isVisible = true
                    }
                    val dir = dialog.directory ?: return@runCatching null
                    val file = dialog.file ?: return@runCatching null
                    File(dir, file).takeIf { it.isDirectory }
                } finally {
                    if (prev == null) System.clearProperty("apple.awt.fileDialogForDirectories")
                    else System.setProperty("apple.awt.fileDialogForDirectories", prev)
                }
            }.getOrNull()
        }
        return pickFolderWithSwing(parent)
    }

    /** Picks one or more local comic/manga files (CBZ, CBR, PDF, EPUB). */
    fun pickComicFiles(parent: Frame? = null): List<File> {
        val allowed = setOf("cbz", "cbr", "pdf", "epub")
        if (DesktopPaths.isLinux) {
            tryLinuxExternalOpenComicPicker()?.let { return it }
            return pickComicFilesWithSwing(parent)
        }
        return runCatching {
            val dialog = FileDialog(parent, "Import Local Comics (CBZ, CBR, PDF, EPUB)", FileDialog.LOAD).apply {
                isMultipleMode = true
                setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase(Locale.ROOT) in allowed }
                file = "*.cbz;*.cbr;*.pdf;*.epub"
                isVisible = true
            }
            dialog.files.filter { it.isFile && it.name.substringAfterLast('.').lowercase(Locale.ROOT) in allowed }
        }.getOrDefault(emptyList())
    }

    /** Picks one or more local `.ttf` (or `.otf`) font files for custom EPUB typography. */
    fun pickFontFiles(parent: Frame? = null): List<File> {
        val allowed = setOf("ttf", "otf")
        if (DesktopPaths.isLinux) {
            tryLinuxExternalOpenFontPicker()?.let { return it }
            return pickFontFilesWithSwing(parent)
        }
        return runCatching {
            val dialog = FileDialog(parent, "Import Custom Font (.ttf)", FileDialog.LOAD).apply {
                isMultipleMode = true
                setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase(Locale.ROOT) in allowed }
                file = "*.ttf;*.otf"
                isVisible = true
            }
            dialog.files.filter { it.isFile && it.name.substringAfterLast('.').lowercase(Locale.ROOT) in allowed }
        }.getOrDefault(emptyList())
    }

    fun pickExportPdfFile(defaultName: String, initialDir: File, parent: Frame? = null): File? =
        pickExportBookFile(defaultName, BookFormat.PDF, initialDir, parent)

    fun pickExportBookFile(
        defaultName: String,
        format: BookFormat,
        initialDir: File,
        parent: Frame? = null,
    ): File? {
        if (DesktopPaths.isLinux) {
            val (handled, picked) = tryLinuxExternalSaveBookPicker(defaultName, format, initialDir)
            if (handled) return picked
            return pickExportBookWithSwing(defaultName, format, initialDir, parent)
        }
        return runCatching {
            val dialog = FileDialog(parent, "Save ${format.name} Copy", FileDialog.SAVE).apply {
                directory = initialDir.absolutePath
                file = defaultName
                isVisible = true
            }
            val dir = dialog.directory ?: return@runCatching null
            val name = dialog.file ?: return@runCatching null
            ensureBookExtension(File(dir, name), format)
        }.getOrNull()
    }

    private fun ensureBookExtension(file: File, format: BookFormat): File {
        val ext = ".${format.extension}"
        return if (file.name.endsWith(ext, ignoreCase = true)) file
        else File(file.parentFile, "${file.name}$ext")
    }

    private fun tryLinuxExternalFolderPicker(): Pair<Boolean, File?> {
        val homeDir = File(System.getProperty("user.home", ".")).absolutePath
        val candidates = listOf(
            "zenity" to listOf(
                "--file-selection",
                "--directory",
                "--title=Add Local Book Folder",
            ),
            "kdialog" to listOf(
                "--title", "Add Local Book Folder",
                "--getexistingdirectory", homeDir,
            ),
            "qarma" to listOf(
                "--file-selection",
                "--directory",
                "--title=Add Local Book Folder",
            ),
        )
        for ((tool, args) in candidates) {
            val bin = findExecutableOnPath(tool) ?: continue
            val result = runExternalPicker(bin.absolutePath, args) ?: continue
            val (exitCode, stdout) = result
            if (exitCode == 0) {
                val chosen = parsePickerOutputPaths(stdout).firstOrNull()?.takeIf { it.isDirectory }
                return true to chosen
            }
            if (exitCode == 1 || exitCode == 5) {
                return true to null
            }
        }
        return false to null
    }

    private fun pickFolderWithSwing(parent: Frame?): File? {
        var result: File? = null
        val task = Runnable {
            runCatching {
                if (DesktopPaths.isWindows) {
                    runCatching {
                        javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName())
                    }
                }
                val chooser = JFileChooser(DesktopPaths.resolveUserDocumentsDir()).apply {
                    dialogTitle = "Add Local Book Folder"
                    isMultiSelectionEnabled = false
                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    isAcceptAllFileFilterUsed = false
                }
                if (chooser.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION) {
                    chooser.selectedFile?.takeIf { it.isDirectory }?.let { result = it }
                }
            }
        }
        runOnEdtAndWait(task)
        return result
    }

    private fun tryLinuxExternalOpenComicPicker(): List<File>? {
        val allowed = setOf("cbz", "cbr", "pdf", "epub")
        val homeDir = File(System.getProperty("user.home", ".")).absolutePath
        val candidates = listOf(
            "zenity" to listOf(
                "--file-selection",
                "--multiple",
                "--separator=\n",
                "--title=Import Local Comics",
                "--file-filter=Comics & Manga | *.cbz *.cbr *.pdf *.epub *.CBZ *.CBR *.PDF *.EPUB",
                "--file-filter=All files | *",
            ),
            "kdialog" to listOf(
                "--title", "Import Local Comics",
                "--multiple",
                "--separate-output",
                "--getopenfilename", homeDir,
                "*.cbz *.cbr *.pdf *.epub",
            ),
            "qarma" to listOf(
                "--file-selection",
                "--multiple",
                "--separator=\n",
                "--title=Import Local Comics",
                "--file-filter=Comics & Manga | *.cbz *.cbr *.pdf *.epub *.CBZ *.CBR *.PDF *.EPUB",
                "--file-filter=All files | *",
            ),
        )
        for ((tool, args) in candidates) {
            val bin = findExecutableOnPath(tool) ?: continue
            val result = runExternalPicker(bin.absolutePath, args) ?: continue
            val (exitCode, stdout) = result
            if (exitCode == 0) {
                return parsePickerOutputPaths(stdout)
                    .filter { it.isFile && it.name.substringAfterLast('.').lowercase(Locale.ROOT) in allowed }
            }
            if (exitCode == 1 || exitCode == 5) {
                return emptyList()
            }
        }
        return null
    }

    private fun pickComicFilesWithSwing(parent: Frame?): List<File> {
        val allowed = setOf("cbz", "cbr", "pdf", "epub")
        var result: List<File> = emptyList()
        val task = Runnable {
            runCatching {
                val chooser = JFileChooser(DesktopPaths.resolveUserDocumentsDir()).apply {
                    dialogTitle = "Import Local Comics (CBZ, CBR, PDF, EPUB)"
                    isMultiSelectionEnabled = true
                    fileSelectionMode = JFileChooser.FILES_ONLY
                    fileFilter = FileNameExtensionFilter("Comics & Manga (*.cbz, *.cbr, *.pdf, *.epub)", "cbz", "cbr", "pdf", "epub")
                    isAcceptAllFileFilterUsed = true
                }
                if (chooser.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION) {
                    val selected = chooser.selectedFiles.takeIf { it.isNotEmpty() }
                        ?: chooser.selectedFile?.let { arrayOf(it) }
                        ?: emptyArray()
                    result = selected.filter { it.isFile && it.name.substringAfterLast('.').lowercase(Locale.ROOT) in allowed }
                }
            }
        }
        runOnEdtAndWait(task)
        return result
    }

    private fun tryLinuxExternalOpenPdfPicker(): List<File>? {
        val homeDir = File(System.getProperty("user.home", ".")).absolutePath
        val candidates = listOf(
            "zenity" to listOf(
                "--file-selection",
                "--multiple",
                "--separator=\n",
                "--title=Import PDF or EPUB Books",
                "--file-filter=Books | *.pdf *.epub *.PDF *.EPUB",
                "--file-filter=All files | *",
            ),
            "kdialog" to listOf(
                "--title", "Import PDF or EPUB Books",
                "--multiple",
                "--separate-output",
                "--getopenfilename", homeDir,
                "*.pdf *.epub",
            ),
            "qarma" to listOf(
                "--file-selection",
                "--multiple",
                "--separator=\n",
                "--title=Import PDF or EPUB Books",
                "--file-filter=Books | *.pdf *.epub *.PDF *.EPUB",
                "--file-filter=All files | *",
            ),
        )
        for ((tool, args) in candidates) {
            val bin = findExecutableOnPath(tool) ?: continue
            val result = runExternalPicker(bin.absolutePath, args) ?: continue
            val (exitCode, stdout) = result
            if (exitCode == 0) {
                return parsePickerOutputPaths(stdout)
                    .filter { it.isFile && it.name.substringAfterLast('.').lowercase() in setOf("pdf", "epub") }
            }
            if (exitCode == 1 || exitCode == 5) {
                // User cancelled or closed the dialog cleanly
                return emptyList()
            }
        }
        return null
    }

    private fun tryLinuxExternalOpenFontPicker(): List<File>? {
        val allowed = setOf("ttf", "otf")
        val homeDir = File(System.getProperty("user.home", ".")).absolutePath
        val candidates = listOf(
            "zenity" to listOf(
                "--file-selection",
                "--multiple",
                "--separator=\n",
                "--title=Import Custom Font (.ttf)",
                "--file-filter=TrueType / OpenType Fonts | *.ttf *.otf *.TTF *.OTF",
                "--file-filter=All files | *",
            ),
            "kdialog" to listOf(
                "--title", "Import Custom Font (.ttf)",
                "--multiple",
                "--separate-output",
                "--getopenfilename", homeDir,
                "*.ttf *.otf",
            ),
            "qarma" to listOf(
                "--file-selection",
                "--multiple",
                "--separator=\n",
                "--title=Import Custom Font (.ttf)",
                "--file-filter=TrueType / OpenType Fonts | *.ttf *.otf *.TTF *.OTF",
                "--file-filter=All files | *",
            ),
        )
        for ((tool, args) in candidates) {
            val bin = findExecutableOnPath(tool) ?: continue
            val result = runExternalPicker(bin.absolutePath, args) ?: continue
            val (exitCode, stdout) = result
            if (exitCode == 0) {
                return parsePickerOutputPaths(stdout)
                    .filter { it.isFile && it.name.substringAfterLast('.').lowercase(Locale.ROOT) in allowed }
            }
            if (exitCode == 1 || exitCode == 5) {
                return emptyList()
            }
        }
        return null
    }

    private fun pickFontFilesWithSwing(parent: Frame?): List<File> {
        val allowed = setOf("ttf", "otf")
        var result: List<File> = emptyList()
        val task = Runnable {
            runCatching {
                val chooser = JFileChooser(DesktopPaths.resolveUserDocumentsDir()).apply {
                    dialogTitle = "Import Custom Font (.ttf)"
                    isMultiSelectionEnabled = true
                    fileSelectionMode = JFileChooser.FILES_ONLY
                    fileFilter = FileNameExtensionFilter("TrueType / OpenType Fonts (*.ttf, *.otf)", "ttf", "otf")
                    isAcceptAllFileFilterUsed = true
                }
                if (chooser.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION) {
                    val selected = chooser.selectedFiles.takeIf { it.isNotEmpty() }
                        ?: chooser.selectedFile?.let { arrayOf(it) }
                        ?: emptyArray()
                    result = selected.filter { it.isFile && it.name.substringAfterLast('.').lowercase(Locale.ROOT) in allowed }
                }
            }
        }
        runOnEdtAndWait(task)
        return result
    }

    private fun tryLinuxExternalSaveBookPicker(defaultName: String, format: BookFormat, initialDir: File): Pair<Boolean, File?> {
        val initialPath = File(initialDir, defaultName).absolutePath
        val ext = format.extension
        val filterLabel = if (format == BookFormat.EPUB) "EPUB books (*.epub) | *.epub" else "PDF documents (*.pdf) | *.pdf"
        val title = "Save ${format.name} Copy"
        val candidates = listOf(
            "zenity" to listOf(
                "--file-selection",
                "--save",
                "--confirm-overwrite",
                "--title=$title",
                "--filename=$initialPath",
                "--file-filter=$filterLabel",
            ),
            "kdialog" to listOf(
                "--title", title,
                "--getsavefilename", initialPath,
                "*.$ext",
            ),
            "qarma" to listOf(
                "--file-selection",
                "--save",
                "--confirm-overwrite",
                "--title=$title",
                "--filename=$initialPath",
                "--file-filter=$filterLabel",
            ),
        )
        for ((tool, args) in candidates) {
            val bin = findExecutableOnPath(tool) ?: continue
            val result = runExternalPicker(bin.absolutePath, args) ?: continue
            val (exitCode, stdout) = result
            if (exitCode == 0) {
                val chosen = parsePickerOutputPaths(stdout).firstOrNull()
                return true to chosen?.let { ensureBookExtension(it, format) }
            }
            if (exitCode == 1 || exitCode == 5) {
                return true to null
            }
        }
        return false to null
    }

    internal fun parsePickerOutputPaths(stdout: String): List<File> =
        stdout.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map(::File)
            .toList()

    private fun runExternalPicker(executable: String, args: List<String>): Pair<Int, String>? {
        return runCatching {
            val cmd = ArrayList<String>(args.size + 1).apply {
                add(executable)
                addAll(args)
            }
            val proc = sanitizedLinuxProcessBuilder(*cmd.toTypedArray())
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            val stdout = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val code = proc.waitFor()
            code to stdout
        }.getOrNull()
    }

    private fun pickPdfFilesWithSwing(parent: Frame?): List<File> {
        var result: List<File> = emptyList()
        val task = Runnable {
            runCatching {
                val chooser = JFileChooser(DesktopPaths.resolveUserDocumentsDir()).apply {
                    dialogTitle = "Import PDF or EPUB Books"
                    isMultiSelectionEnabled = true
                    fileSelectionMode = JFileChooser.FILES_ONLY
                    fileFilter = FileNameExtensionFilter("Books (*.pdf, *.epub)", "pdf", "epub")
                    isAcceptAllFileFilterUsed = true
                }
                if (chooser.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION) {
                    val selected = chooser.selectedFiles.takeIf { it.isNotEmpty() }
                        ?: chooser.selectedFile?.let { arrayOf(it) }
                        ?: emptyArray()
                    result = selected.filter { it.isFile && it.name.substringAfterLast('.').lowercase() in setOf("pdf", "epub") }
                }
            }
        }
        runOnEdtAndWait(task)
        return result
    }

    private fun pickExportBookWithSwing(defaultName: String, format: BookFormat, initialDir: File, parent: Frame?): File? {
        var result: File? = null
        val task = Runnable {
            runCatching {
                val chooser = JFileChooser(initialDir).apply {
                    dialogTitle = "Save ${format.name} Copy"
                    selectedFile = File(initialDir, defaultName)
                    fileFilter = if (format == BookFormat.EPUB) {
                        FileNameExtensionFilter("EPUB books (*.epub)", "epub")
                    } else {
                        FileNameExtensionFilter("PDF documents (*.pdf)", "pdf")
                    }
                }
                if (chooser.showSaveDialog(parent) == JFileChooser.APPROVE_OPTION) {
                    chooser.selectedFile?.let { result = ensureBookExtension(it, format) }
                }
            }
        }
        runOnEdtAndWait(task)
        return result
    }

    private fun runOnEdtAndWait(task: Runnable) {
        if (SwingUtilities.isEventDispatchThread()) {
            task.run()
        } else {
            runCatching { SwingUtilities.invokeAndWait(task) }
        }
    }

    private var trayIcon: TrayIcon? = null

    fun showNotification(title: String, body: String) {
        runCatching {
            if (!SystemTray.isSupported()) return
            val icon = trayIcon ?: run {
                val img = runCatching {
                    WindowsPlatform::class.java.getResourceAsStream("/dandelion-reader.png")?.use { ImageIO.read(it) }
                }.getOrNull() ?: BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).apply {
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
