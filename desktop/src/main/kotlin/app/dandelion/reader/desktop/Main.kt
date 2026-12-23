package app.dandelion.reader.desktop

import androidx.compose.runtime.*
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.launch
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetDropEvent
import java.io.File

fun main(args: Array<String>) {
    val cliPdfs = args
        .map(::File)
        .filter { it.isFile && it.name.endsWith(".pdf", ignoreCase = true) }

    val container = DesktopAppContainer()

    application {
        val scope = rememberCoroutineScope()
        val windowState = rememberWindowState(size = DpSize(1360.dp, 860.dp))

        Window(
            onCloseRequest = {
                container.close()
                exitApplication()
            },
            title = "Dandelion Reader",
            state = windowState,
        ) {
            // Enable native Windows Explorer drag-and-drop PDF import onto the window
            DisposableEffect(window) {
                val dropTarget = object : DropTarget() {
                    @Synchronized
                    override fun drop(evt: DropTargetDropEvent) {
                        runCatching {
                            evt.acceptDrop(DnDConstants.ACTION_COPY)
                            @Suppress("UNCHECKED_CAST")
                            val dropped = evt.transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                            val pdfs = dropped.orEmpty().filter { it.isFile && it.name.endsWith(".pdf", ignoreCase = true) }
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
                    kotlin.system.exitProcess(0)
                },
            )
        }
    }
}
