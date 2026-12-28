package app.dandelion.reader.desktop

import androidx.compose.ui.ImageComposeScene
import app.dandelion.reader.data.BookEntity
import app.dandelion.reader.data.DesktopDatabase
import app.dandelion.reader.data.DownloadEntity
import app.dandelion.reader.data.LOCAL_LIBRARY_KEY
import app.dandelion.reader.data.MangaCategoryEntity
import app.dandelion.reader.data.MangaChapterEntity
import app.dandelion.reader.data.MangaSeriesEntity
import app.dandelion.reader.data.PdfBookmarkEntity
import app.dandelion.reader.data.PdfDrawingEntity
import app.dandelion.reader.data.PdfHighlightEntity
import app.dandelion.reader.data.ReadingMode
import app.dandelion.reader.data.ReadingProgress
import app.dandelion.reader.data.ReadingSessionEntity
import app.dandelion.reader.reader.DesktopPdfReader
import app.dandelion.reader.ui.DesktopDandelionTheme
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class DesktopV3121Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun createSamplePdf(file: File, pages: Int = 3): File {
        PDDocument().use { doc ->
            val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
            repeat(pages) { idx ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(font, 12f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Dandelion Reader test page ${idx + 1}")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    @Test
    fun databaseOperationsAndReactiveObserversStayCrashFreeAfterClose() = runBlocking {
        val dbFile = File(tmp.root, "close-safe.db")
        val db = DesktopDatabase(dbFile)
        val book = BookEntity(
            id = "local:test-close",
            libraryKey = LOCAL_LIBRARY_KEY,
            remoteId = "sample.pdf",
            title = "Sample Book",
            authors = listOf("Author"),
        )
        db.upsertBooks(listOf(book))
        db.putDownload(DownloadEntity(book.id, DownloadEntity.READY, 100L, 100L, "/tmp/sample.pdf"))
        db.replaceMangaCategories("srv", listOf(MangaCategoryEntity("srv", 1, "Default", 0, true)))
        db.upsertMangaSeries(listOf(MangaSeriesEntity("srv:1", "srv", 1, "Series", inLibrary = true)))
        db.upsertMangaChapters(listOf(MangaChapterEntity("srv:ch1", "srv:1", 1, "Ch 1")))

        assertEquals(1, db.observeBooks(null).first().size)

        val collectorError = AtomicReference<Throwable?>(null)
        val collectJob = launch(Dispatchers.IO) {
            try {
                db.observeBooks(null).collect { }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                collectorError.set(t)
            }
        }
        val sessionCollectJob = launch(Dispatchers.IO) {
            try {
                db.observeAllSessions().collect { }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                collectorError.set(t)
            }
        }
        delay(50L)

        // Rapidly trigger signals right around closing the database
        db.notifyBooksChanged()
        db.close()
        db.close() // idempotent
        assertTrue(db.isClosed)

        // None of these post-close reads/writes/notifications may throw SQLException
        db.saveProgress(ReadingProgress(book.id, page = 2, pageCount = 10, lastRead = 1000L))
        assertEquals(0L, db.recordSession(ReadingSessionEntity(0, book.id, book.title, 0L, 10_000L, 10_000L, 1, 0, 1, "2026-12-28")))
        db.putDownload(DownloadEntity(book.id, DownloadEntity.RUNNING, 10L, 100L))
        db.deleteDownload(book.id)
        db.putBookmark(PdfBookmarkEntity(book.id, 1, "B1"))
        db.putHighlight(PdfHighlightEntity("h1", book.id, 1, 0xFFFFFF00.toInt(), "hi", "", "[]"))
        db.putDrawing(PdfDrawingEntity("d1", book.id, 1, 0xFFFF0000.toInt(), 0.004f, "[]"))
        db.updateMangaChapterLocalDownload("srv:ch1", MangaChapterEntity.NONE, null, 0L)
        db.notifyBooksChanged()
        db.notifyMangaChanged()

        assertTrue(db.queryLibraryBooks(null).isEmpty())
        assertNull(db.getLibraryBook(book.id))
        assertNull(db.getDownload(book.id))
        assertTrue(db.queryAllSessions().isEmpty())
        assertTrue(db.queryMangaLibrary("srv").isEmpty())
        assertFalse(db.queryAnnotationSummary(book.id).hasAny)

        delay(80L)
        collectJob.cancel()
        sessionCollectJob.cancel()
        assertNull("Reactive observer threw during/after db.close(): ${collectorError.get()}", collectorError.get())
    }

    @Test
    fun containerCloseDrainsBackgroundWorkAndIsIdempotent() = runBlocking {
        val paths = DesktopPaths(
            appDataDir = File(tmp.root, "appdata"),
            downloadsRootDir = File(tmp.root, "downloads"),
        )
        val container = DesktopAppContainer(paths)
        val cleanupRanBeforeDbClosed = AtomicBoolean(false)
        val cleanupError = AtomicReference<Throwable?>(null)

        container.scope.launch(Dispatchers.IO) {
            try {
                delay(60_000L)
            } catch (ce: CancellationException) {
                try {
                    cleanupRanBeforeDbClosed.set(!container.db.isClosed)
                    container.db.deleteDownload("missing-book")
                } catch (t: Throwable) {
                    cleanupError.set(t)
                }
                throw ce
            }
        }
        delay(50L)

        container.close()
        container.close() // second call must be a safe no-op

        assertTrue(container.db.isClosed)
        assertTrue("Expected cancelled coroutine cleanup to run before DB closed", cleanupRanBeforeDbClosed.get())
        assertNull("Cancelled coroutine hit DB error: ${cleanupError.get()}", cleanupError.get())
    }

    @Test
    fun closingPdfReaderBeforeContainerClosePersistsProgressWithoutDatabaseCrash() = runBlocking {
        val paths = DesktopPaths(
            appDataDir = File(tmp.root, "reader-appdata"),
            downloadsRootDir = File(tmp.root, "reader-downloads"),
        )
        val pdfFile = createSamplePdf(File(tmp.root, "Document nume\u0301rise\u0301.pdf"), pages = 4)
        val container = DesktopAppContainer(paths)
        val imported = container.libraryRepo.importLocalPdf(pdfFile).getOrThrow()
        val initialProgress = ReadingProgress(
            bookId = imported.book.id,
            page = 2,
            pageCount = 4,
            mode = ReadingMode.CONTINUOUS,
            started = true,
            finished = false,
            lastRead = System.currentTimeMillis() - 10_000L,
        )
        container.db.saveProgress(initialProgress)

        val scene = ImageComposeScene(width = 960, height = 640) {
            DesktopDandelionTheme(theme = container.preferences.current.appTheme, language = container.preferences.current.appLanguage) {
                DesktopPdfReader(
                    book = imported.book,
                    pdfFile = File(requireNotNull(imported.download?.path)),
                    initialProgress = initialProgress,
                    preferences = container.preferences.current,
                    db = container.db,
                    openRouterConfig = container.openRouterStore.config.value,
                    onSaveOpenRouter = container.openRouterStore::save,
                    onClearOpenRouter = container.openRouterStore::clear,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = container.libraryRepo::saveProgress,
                    onRecordSession = container.libraryRepo::recordSession,
                    onToggleFullscreen = {},
                    onClose = {},
                    ttsModelManager = container.ttsModelManager,
                )
            }
        }

        // Render frames while PDF engine opens
        repeat(8) {
            scene.render(System.nanoTime()).close()
            delay(40L)
        }

        // Mirror fixed Main.kt lifecycle: dispose Compose UI FIRST (while DB is still open),
        // then close the container cleanly.
        scene.close()
        container.close()

        // Reopen database and verify progress was persisted cleanly with no corruption or crash
        DesktopDatabase(paths.databaseFile).use { reopened ->
            val persisted = reopened.getLibraryBook(imported.book.id)?.progress
            assertNotNull("Expected reading progress to be persisted on reader close", persisted)
            assertEquals(2, persisted!!.page)
            assertEquals(4, persisted.pageCount)
        }
    }

    private fun createSampleEpub(file: File): File {
        ZipOutputStream(file.outputStream()).use { zos ->
            fun add(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            add("mimetype", "application/epub+zip")
            add(
                "META-INF/container.xml",
                """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent(),
            )
            add(
                "OEBPS/content.opf",
                """
                <?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid" version="2.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Shutdown Safety EPUB</dc:title>
                    <dc:creator>Test Author</dc:creator>
                    <dc:identifier id="uid">urn:uuid:shutdown-safety-epub</dc:identifier>
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>
                """.trimIndent(),
            )
            add("OEBPS/ch1.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><h1>Chapter 1</h1><p>First chapter paragraph.</p></body></html>")
            add("OEBPS/ch2.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><h1>Chapter 2</h1><p>Second chapter paragraph.</p></body></html>")
        }
        return file
    }

    @Test
    fun closingFullDesktopAppAndEpubReaderLeavesZeroDatabaseErrors() = runBlocking {
        val paths = DesktopPaths(
            appDataDir = File(tmp.root, "fullapp-appdata"),
            downloadsRootDir = File(tmp.root, "fullapp-downloads"),
        )
        val epubFile = createSampleEpub(File(tmp.root, "shutdown-test.epub"))
        val container = DesktopAppContainer(paths)
        val imported = container.libraryRepo.importLocalPdf(epubFile).getOrThrow()
        val initialProgress = ReadingProgress(
            bookId = imported.book.id,
            page = 1,
            pageCount = 2,
            offset = 0.25f,
            mode = ReadingMode.CONTINUOUS,
            started = true,
            finished = false,
            lastRead = System.currentTimeMillis() - 10_000L,
        )
        container.db.saveProgress(initialProgress)

        val scene = ImageComposeScene(width = 1100, height = 720) {
            DandelionDesktopApp(
                container = container,
                initialActiveReader = ActiveReaderSession.Epub(
                    book = imported.book,
                    file = File(requireNotNull(imported.download?.path)),
                    progress = initialProgress,
                ),
            )
        }
        repeat(8) {
            scene.render(System.nanoTime()).close()
            delay(40L)
        }

        // Fixed close sequence: dispose Compose UI first while DB is open, then close container
        scene.close()
        container.close()

        DesktopDatabase(paths.databaseFile).use { reopened ->
            val persisted = reopened.getLibraryBook(imported.book.id)?.progress
            assertNotNull("Expected EPUB reading progress persisted on full app close", persisted)
            assertEquals(1, persisted!!.page)
            assertEquals(2, persisted.pageCount)
        }

        // Worst-case race safety: even if container.close() runs while DandelionDesktopApp is
        // still mounted (all Flow observers + active reader), disposing the scene must NOT throw.
        val racePaths = DesktopPaths(
            appDataDir = File(tmp.root, "race-appdata"),
            downloadsRootDir = File(tmp.root, "race-downloads"),
        )
        val raceContainer = DesktopAppContainer(racePaths)
        val raceBook = raceContainer.libraryRepo.importLocalPdf(epubFile).getOrThrow()
        val raceScene = ImageComposeScene(width = 1100, height = 720) {
            DandelionDesktopApp(
                container = raceContainer,
                initialActiveReader = ActiveReaderSession.Epub(
                    book = raceBook.book,
                    file = File(requireNotNull(raceBook.download?.path)),
                    progress = null,
                ),
            )
        }
        repeat(6) {
            raceScene.render(System.nanoTime()).close()
            delay(35L)
        }
        raceContainer.close()
        raceScene.close() // must not throw SQLException: The database has been closed
    }

    @Test
    fun resolveCliBookFileHandlesUnicodePathsAndFileUris() {
        val unicodeFile = File(tmp.root, "Document nume\u0301rise\u0301.pdf").apply { writeText("test") }
        assertEquals(unicodeFile.absolutePath, resolveCliBookFile(unicodeFile.absolutePath)?.absolutePath)
        assertEquals(unicodeFile.absolutePath, resolveCliBookFile(unicodeFile.toURI().toString())?.absolutePath)
        val tripleSlashUri = unicodeFile.toURI().toString().replaceFirst("file:/", "file:///")
        assertEquals(unicodeFile.absolutePath, resolveCliBookFile(tripleSlashUri)?.absolutePath)
        assertNull(resolveCliBookFile("   "))
    }

    @Test
    fun linuxAppRunMovesWorkingDirToLogsAndPreservesRelativeUnicodeArgs() {
        val os = System.getProperty("os.name", "").lowercase()
        if (!os.contains("linux")) return

        val repoRoot = File(System.getProperty("user.dir")).let { cwd ->
            if (File(cwd, "desktop/packaging/linux/AppRun").isFile) cwd else cwd.parentFile
        }
        val appRunSrc = File(repoRoot, "desktop/packaging/linux/AppRun")
        assertTrue("AppRun not found at ${appRunSrc.absolutePath}", appRunSrc.isFile)

        // Stage a minimal AppDir with a stub binary that prints PWD and each argument
        val fakeAppDir = File(tmp.root, "FakeAppDir").apply { mkdirs() }
        val appRunDst = File(fakeAppDir, "AppRun")
        appRunSrc.copyTo(appRunDst, overwrite = true)
        appRunDst.setExecutable(true)

        val stubBin = File(fakeAppDir, "usr/bin/Dandelion Reader").apply {
            parentFile.mkdirs()
            writeText(
                "#!/bin/sh\n" +
                    "printf 'PWD=%s\\n' \"\$(pwd)\"\n" +
                    "for a in \"\$@\"; do\n" +
                    "    printf 'ARG=%s\\n' \"\$a\"\n" +
                    "done\n",
            )
            setExecutable(true)
        }

        val docsDir = File(tmp.root, "Documents/probabilidad").apply { mkdirs() }
        val relPdf = File(docsDir, "Document nume\u0301rise\u0301.pdf").apply { writeText("pdf") }
        val absPdf = File(tmp.root, "other/Notes 2026.pdf").apply { parentFile.mkdirs(); writeText("pdf") }
        val xdgDataHome = File(tmp.root, "xdg-data").apply { mkdirs() }

        val proc = ProcessBuilder(
            appRunDst.absolutePath,
            relPdf.name,
            absPdf.absolutePath,
            "file:///tmp/already-uri.pdf",
        ).apply {
            directory(docsDir)
            environment()["XDG_DATA_HOME"] = xdgDataHome.absolutePath
            redirectErrorStream(true)
        }.start()

        val output = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val exitCode = proc.waitFor()
        assertEquals("AppRun failed:\n$output", 0, exitCode)

        val lines = output.lines().filter { it.isNotBlank() }
        val expectedLogDir = File(xdgDataHome, "DandelionReader/logs").canonicalPath
        assertTrue("Expected PWD=$expectedLogDir in output:\n$output", lines.contains("PWD=$expectedLogDir"))
        assertTrue("Expected resolved relative Unicode PDF path in output:\n$output", lines.contains("ARG=${relPdf.absolutePath}"))
        assertTrue("Expected preserved absolute PDF path in output:\n$output", lines.contains("ARG=${absPdf.absolutePath}"))
        assertTrue("Expected preserved file:// URI in output:\n$output", lines.contains("ARG=file:///tmp/already-uri.pdf"))
        assertEquals("Documents folder must remain untouched", setOf(relPdf.name), docsDir.list()?.toSet())
    }
}
