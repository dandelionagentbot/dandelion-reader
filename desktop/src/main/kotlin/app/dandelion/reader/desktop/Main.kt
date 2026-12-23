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
import java.time.Instant
import javax.swing.JOptionPane
import kotlin.system.exitProcess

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

    val cliPdfs = args
        .map(::File)
        .filter { it.isFile && it.extension.lowercase() in setOf("pdf", "epub") }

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

    try {
        application {
            val scope = rememberCoroutineScope()
            val windowState = rememberWindowState(size = DpSize(1360.dp, 860.dp))

            Window(
                onCloseRequest = {
                    container.close()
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
                                val pdfs = dropped.orEmpty().filter { it.isFile && it.extension.lowercase() in setOf("pdf", "epub") }
                                scope.launch {
                                    for (pdf in pdfs) {
                                        container.libraryRepo.importLocalPdf(pdf)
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
                    onToggleFullscreen = {
                        windowState.placement = if (windowState.placement == WindowPlacement.Fullscreen) {
                            WindowPlacement.Floating
                        } else {
                            WindowPlacement.Fullscreen
                        }
                    },
                    onRequestAppExit = {
                        container.close()
                        exitApplication()
                        exitProcess(0)
                    },
                )
            }
        }
    } catch (t: Throwable) {
        t.printStackTrace()
        val logFile = recordStartupCrash(t)
        runCatching { container.close() }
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
        exitProcess(1)
    }
}
