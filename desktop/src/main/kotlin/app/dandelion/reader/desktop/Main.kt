package app.dandelion.reader.desktop

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.launch
import org.jetbrains.skia.Image as SkiaImage
import java.awt.GraphicsEnvironment
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URI
import java.time.Instant
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import kotlin.system.exitProcess

internal fun resolveCliBookFile(rawArg: String): File? {
    val trimmed = rawArg.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("file:", ignoreCase = true)) {
        runCatching { File(URI(trimmed)) }.getOrNull()?.let { return it }
    }
    return File(trimmed)
}

private fun recordStartupCrash(throwable: Throwable): File? {
    return runCatching {
        val dir = DesktopPaths.defaultAppDataDir().apply { mkdirs() }
        val logFile = File(dir, "crash.log")
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        logFile.appendText("\n=== ${Instant.now()} ===\n$sw\n")
        logFile
    }.getOrNull()
}

private fun loadAppWindowIcon(): BitmapPainter? = runCatching {
    val bytes = DesktopAppContainer::class.java.getResourceAsStream("/dandelion-reader.png")
        ?.use { it.readBytes() } ?: return@runCatching null
    BitmapPainter(SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap())
}.getOrNull()

fun main(args: Array<String>) {
    // Keep ImageIO decoding in memory so scanned/JPEG PDF pages never thrash temp disk cache.
    javax.imageio.ImageIO.setUseCache(false)

    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
        System.err.println("Uncaught exception on thread ${thread.name}:")
        throwable.printStackTrace()
        recordStartupCrash(throwable)
    }

    val cliFiles = args.mapNotNull(::resolveCliBookFile).filter { it.isFile }
    val cliPdfs = cliFiles.filter { it.extension.lowercase() in setOf("pdf", "epub") }
    val cliComics = cliFiles.filter { it.extension.lowercase() in setOf("cbz", "cbr") }

    val container = try {
        DesktopAppContainer()
    } catch (t: Throwable) {
        t.printStackTrace()
        val logFile = recordStartupCrash(t)
        if (!GraphicsEnvironment.isHeadless()) {
            runCatching {
                val logNote = logFile?.let { "\n\nDetails were saved to:\n${it.absolutePath}" }.orEmpty()
                JOptionPane.showMessageDialog(
                    null,
                    "Dandelion Reader could not start:\n${t.message ?: t::class.java.simpleName}$logNote",
                    "Dandelion Reader",
                    JOptionPane.ERROR_MESSAGE,
                )
            }
        }
        exitProcess(1)
    }

    val appIcon = loadAppWindowIcon()
    var exitCode = 0

    try {
        application(exitProcessOnExit = false) {
            val scope = rememberCoroutineScope()
            val windowState = rememberWindowState(size = DpSize(1360.dp, 860.dp))

            Window(
                onCloseRequest = {
                    exitApplication()
                },
                title = "Dandelion Reader",
                icon = appIcon,
                state = windowState,
            ) {
                // Enable native Windows Explorer / desktop drag-and-drop PDF import onto the window
                DisposableEffect(window) {
                    val dropTarget = object : DropTarget() {
                        @Synchronized
                        override fun drop(evt: DropTargetDropEvent) {
                            runCatching {
                                evt.acceptDrop(DnDConstants.ACTION_COPY)
                                @Suppress("UNCHECKED_CAST")
                                val dropped = evt.transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                                val items = dropped.orEmpty()
                                val inManga = container.preferences.current.appMode == app.dandelion.reader.data.AppMode.MANGA
                                scope.launch {
                                    for (item in items) {
                                        when {
                                            item.isDirectory -> {
                                                if (inManga) container.mangaRepo.addLocalComicFolder(item)
                                                else container.libraryRepo.addLocalFolder(item)
                                            }
                                            item.isFile -> {
                                                val ext = item.extension.lowercase()
                                                when {
                                                    ext in setOf("cbz", "cbr") -> container.mangaRepo.importLocalComic(item)
                                                    ext in setOf("pdf", "epub") && inManga -> container.mangaRepo.importLocalComic(item)
                                                    ext in setOf("pdf", "epub") -> container.libraryRepo.importLocalPdf(item)
                                                }
                                            }
                                        }
                                    }
                                }
                                evt.dropComplete(true)
                            }.onFailure { evt.dropComplete(false) }
                        }
                    }
                    window.dropTarget = dropTarget
                    onDispose { window.dropTarget = null }
                }

                DandelionDesktopApp(
                    container = container,
                    initialPdfFiles = cliPdfs,
                    initialComicFiles = cliComics,
                    onToggleFullscreen = {
                        windowState.placement = if (windowState.placement == WindowPlacement.Fullscreen) {
                            WindowPlacement.Floating
                        } else {
                            WindowPlacement.Fullscreen
                        }
                    },
                    onRequestAppExit = {
                        if (SwingUtilities.isEventDispatchThread()) {
                            exitApplication()
                        } else {
                            SwingUtilities.invokeLater { exitApplication() }
                        }
                    },
                )
            }
        }
    } catch (t: Throwable) {
        exitCode = 1
        t.printStackTrace()
        val logFile = recordStartupCrash(t)
        if (!GraphicsEnvironment.isHeadless()) {
            runCatching {
                val logNote = logFile?.let { "\n\nDetails were saved to:\n${it.absolutePath}" }.orEmpty()
                JOptionPane.showMessageDialog(
                    null,
                    "Dandelion Reader encountered an unexpected error:\n${t.message ?: t::class.java.simpleName}$logNote",
                    "Dandelion Reader",
                    JOptionPane.ERROR_MESSAGE,
                )
            }
        }
    } finally {
        runCatching { container.close() }
    }
    exitProcess(exitCode)
}
