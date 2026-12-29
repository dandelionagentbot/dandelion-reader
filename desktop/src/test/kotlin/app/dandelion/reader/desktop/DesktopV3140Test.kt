package app.dandelion.reader.desktop

import app.dandelion.reader.data.*
import app.dandelion.reader.network.Connection
import app.dandelion.reader.network.SuwayomiAuthMode
import app.dandelion.reader.network.SuwayomiConnection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DesktopV3140Test {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun booksLocalFoldersDirectLinkRecursivelySurviveSymlinkLoopsAndNeverDeleteUserFiles() = runBlocking {
        val appDir = temp.newFolder("app")
        val docsDir = temp.newFolder("docs")
        val paths = DesktopPaths(appDir, docsDir)

        val userBooks = temp.newFolder("UserBooks")
        val sub = File(userBooks, "Mathematics/Analysis").apply { mkdirs() }
        val hidden = File(userBooks, ".cache").apply { mkdirs() }

        val pdf1 = createPdf(File(userBooks, "Calculus Notes.pdf"), "Calculus Notes", "E. Noether", 2)
        val epub1 = createTextEpub(File(sub, "Real Analysis.epub"), "Real Analysis", "W. Rudin", "Sequences and series.")
        createPdf(File(hidden, "Hidden.pdf"), "Skip Me", "Nobody", 1)
        File(sub, "bad.pdf").writeText("corrupted")

        // Create a symlink cycle pointing back to the root directory
        val loopLink = File(sub, "loop-back").toPath()
        runCatching { Files.createSymbolicLink(loopLink, userBooks.toPath()) }

        var calculusId: String
        DesktopAppContainer(paths).use { container ->
            val (folder, summary) = container.libraryRepo.addLocalFolder(userBooks).getOrThrow()
            assertEquals("UserBooks", folder.displayName)
            assertEquals(2, summary.booksAdded)
            assertEquals(1, summary.skippedInvalid)

            // Direct-linking: zero copies created inside Documents/DandelionReader/Books
            assertEquals(0, paths.booksDownloadDir.listFiles().orEmpty().size)

            val books = container.db.queryLibraryBooks(null)
            assertEquals(2, books.size)
            val calc = books.first { it.book.title == "Calculus Notes" }
            calculusId = calc.book.id
            assertEquals(pdf1.canonicalPath, File(calc.download!!.path!!).canonicalPath)

            // Save progress
            container.libraryRepo.saveProgress(ReadingProgress(calculusId, page = 1, pageCount = 2, started = true, lastRead = 5000L))
        }

        // Cross-restart persistence: reopen container on the same paths
        DesktopAppContainer(paths).use { container ->
            val folders = container.db.queryLocalFolders(LOCAL_FOLDER_SCOPE_BOOKS)
            assertEquals(1, folders.size)
            assertEquals(2, container.db.queryLibraryBooks(null).size)
            assertEquals(1, container.db.getProgress(calculusId)?.page)

            // Add a new file & delete epub1, then rescan
            val pdf2 = createPdf(File(userBooks, "Topology.pdf"), "Topology", "H. Poincare", 3)
            assertTrue(epub1.delete())
            val rescan = container.libraryRepo.scanLocalFolders().getOrThrow()
            assertEquals(1, rescan.booksAdded)
            assertEquals(1, rescan.booksRemoved)
            assertEquals(2, container.db.queryLibraryBooks(null).size)

            // Removing a book or removing the folder NEVER deletes user files on disk!
            val topo = container.db.queryLibraryBooks(null).first { it.book.title == "Topology" }
            container.libraryRepo.removeDownload(topo.book)
            assertTrue("User file must NEVER be deleted when removing book", pdf2.isFile)

            container.libraryRepo.removeLocalFolder(folders.single().id)
            assertTrue(container.db.queryLocalFolders(LOCAL_FOLDER_SCOPE_BOOKS).isEmpty())
            assertTrue(container.db.queryLibraryBooks(null).isEmpty())
            assertTrue("User file must NEVER be deleted when removing folder", pdf1.isFile)
            assertEquals("Progress must survive folder removal", 1, container.db.getProgress(calculusId)?.page)
        }
    }

    @Test
    fun booksUnifiedRefreshUpdatesBothCalibreAndLocalFoldersAndSurvivesCalibreFailure() = runBlocking {
        var failCalibre = false
        var calibreBooks = listOf("1" to "Calibre Alpha")
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (failCalibre) return MockResponse().setResponseCode(503)
                val entries = calibreBooks.joinToString("\n") { (id, title) ->
                    """
                    <entry>
                      <id>urn:uuid:10000000-0000-0000-0000-00000000000$id</id>
                      <title>$title</title>
                      <author><name>Calibre Author</name></author>
                      <updated>2026-01-0${id}T00:00:00Z</updated>
                      <link rel="http://opds-spec.org/acquisition" href="/opds/download/$id/pdf" type="application/pdf" length="2048"/>
                    </entry>
                    """.trimIndent()
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/atom+xml")
                    .setBody(
                        """<?xml version="1.0" encoding="utf-8"?><feed xmlns="http://www.w3.org/2005/Atom"><title>OPDS</title>$entries</feed>""",
                    )
            }
        }
        server.start()
        try {
            val paths = DesktopPaths(temp.newFolder("app2"), temp.newFolder("docs2"))
            val folderDir = temp.newFolder("DesktopBooksFolder")
            createPdf(File(folderDir, "Local Book 1.pdf"), "Local Book 1", "Author A", 1)

            DesktopAppContainer(paths).use { container ->
                val conn = Connection(server.url("/opds").toString(), "", "", allowHttp = true, name = "Test Calibre")
                container.calibreStore.save(conn, makeActive = true)
                container.libraryRepo.addLocalFolder(folderDir).getOrThrow()
                container.libraryRepo.refresh(forceFull = true).getOrThrow()

                assertEquals(1, container.db.getBooksForLibrary(conn.libraryKey).size)
                assertEquals(1, container.db.getBooksForLibrary(LOCAL_LIBRARY_KEY).size)

                // Add both a server book and a local book -> single refresh() updates both
                calibreBooks = listOf("1" to "Calibre Alpha", "2" to "Calibre Beta")
                createPdf(File(folderDir, "Local Book 2.pdf"), "Local Book 2", "Author B", 1)
                container.libraryRepo.refresh(forceFull = true).getOrThrow()

                assertEquals(2, container.db.getBooksForLibrary(conn.libraryKey).size)
                assertEquals(2, container.db.getBooksForLibrary(LOCAL_LIBRARY_KEY).size)

                // Calibre returns 503 -> local folder still rescans
                failCalibre = true
                createPdf(File(folderDir, "Local Book 3.pdf"), "Local Book 3", "Author C", 1)
                container.libraryRepo.refresh(forceFull = true)
                assertEquals(3, container.db.getBooksForLibrary(LOCAL_LIBRARY_KEY).size)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun mangaLocalComicsSupportAllFormatsDirectLinkFoldersAndUnifiedSync() = runBlocking {
        val paths = DesktopPaths(temp.newFolder("app3"), temp.newFolder("docs3"))
        val png1 = tinyPng(0xD4, 0x45, 0x45)
        val png2 = tinyPng(0x45, 0xB8, 0x6A)
        val png3 = tinyPng(0x45, 0x7A, 0xD4)

        DesktopAppContainer(paths).use { container ->
            // 1. Single-file imports: CBZ, real RAR4 CBR, PDF comic, Image-EPUB, Text-EPUB
            val cbzFile = createCbz(
                File(temp.root, "SoloCbz.cbz"),
                mapOf(
                    "p2.png" to png2,
                    "p1.png" to png1,
                    "ComicInfo.xml" to "<ComicInfo><Series>Cloud Runners</Series><Writer>M. Sato</Writer><Manga>Yes</Manga></ComicInfo>".toByteArray(),
                ),
            )
            val cbrFile = createRar4Cbr(
                File(temp.root, "SoloRar.cbr"),
                linkedMapOf("02.png" to png2, "01.png" to png1),
            )
            val pdfFile = createPdf(File(temp.root, "ComicPages.pdf"), "Comic PDF", "Artist", 2)
            val imgEpub = createImageComicEpub(File(temp.root, "FixedManga.epub"), "Fixed Manga", listOf(png1, png2, png3))
            val textEpub = createTextEpub(File(temp.root, "LightNovel.epub"), "Light Novel", "Novelist", List(140) { "chapter" }.joinToString(" "))

            val sCbz = container.mangaRepo.importLocalComic(cbzFile).getOrThrow()
            val sCbr = container.mangaRepo.importLocalComic(cbrFile).getOrThrow()
            val sPdf = container.mangaRepo.importLocalComic(pdfFile).getOrThrow()
            val sImgEpub = container.mangaRepo.importLocalComic(imgEpub).getOrThrow()
            val sTextEpub = container.mangaRepo.importLocalComic(textEpub).getOrThrow()

            assertEquals("Cloud Runners", sCbz.title)
            assertEquals(MangaReaderMode.PAGED_RTL, sCbz.readerModeOverride)
            assertNotNull("CBZ cover should be extracted", sCbz.coverPath?.let(::File)?.takeIf { it.isFile })
            assertNotNull("CBR cover should be extracted", sCbr.coverPath?.let(::File)?.takeIf { it.isFile })
            assertNotNull("PDF comic cover should be rendered", sPdf.coverPath?.let(::File)?.takeIf { it.isFile })
            assertNotNull("Image EPUB cover should be extracted", sImgEpub.coverPath?.let(::File)?.takeIf { it.isFile })

            // Verify actual page loading + Skia decoding for CBZ, CBR, PDF, and Image-EPUB
            for ((label, series, expectedCount) in listOf(
                Triple("CBZ", sCbz, 2),
                Triple("CBR", sCbr, 2),
                Triple("PDF", sPdf, 2),
                Triple("ImageEPUB", sImgEpub, 3),
            )) {
                val ch = container.db.queryMangaChapters(series.id).single()
                val pages = container.mangaRepo.loadChapterPages(ch).getOrThrow()
                assertEquals("$label page count mismatch", expectedCount, pages.count)
                val pageFile = pages.fileAt(0)
                assertTrue("$label page 0 file must exist", pageFile.isFile && pageFile.length() > 32L)
                pageFile.openImage().use { img ->
                    assertTrue("$label page 0 must decode in Skia", img.width > 0 && img.height > 0)
                }
            }

            // Text EPUB is tagged for reflowable EPUB reader
            val novelCh = container.db.queryMangaChapters(sTextEpub.id).single()
            assertTrue(novelCh.isLocalComicEpubText)

            // 2. Watched Comic Folder with subfolders -> direct-linked (no extra copies in localComicsDir)
            val managedBefore = paths.localComicsDir.listFiles().orEmpty().size
            val comicRoot = temp.newFolder("DesktopComics")
            val arcDir = File(comicRoot, "Wind Valley").apply { mkdirs() }
            val ch10File = createCbz(File(arcDir, "Ch 10.cbz"), mapOf("01.png" to png3))
            val ch2File = createRar4Cbr(File(arcDir, "Ch 2.cbr"), linkedMapOf("01.png" to png2))
            val ch1File = createPdf(File(arcDir, "Ch 1.pdf"), "Ch 1", "Author", 1)

            val (folder, summary) = container.mangaRepo.addLocalComicFolder(comicRoot).getOrThrow()
            assertEquals(3, summary.booksAdded)
            assertEquals("Watched comic folder must direct-link without copying", managedBefore, paths.localComicsDir.listFiles().orEmpty().size)

            val lib = container.mangaRepo.library.first { list -> list.any { it.series.title == "Wind Valley" } }
            val valley = lib.first { it.series.title == "Wind Valley" }.series
            val ordered = container.db.queryMangaChapters(valley.id).sortedBy { it.sourceOrder }
            assertEquals(listOf("Ch 1", "Ch 2", "Ch 10"), ordered.map { it.name })

            // 3. Add a new chapter & trigger unified syncLibrary() in Server Mode with failing Suwayomi -> comic folder STILL rescans!
            val ch11File = createCbz(File(arcDir, "Ch 11.cbz"), mapOf("01.png" to png1))
            val downServer = MockWebServer()
            downServer.enqueue(MockResponse().setResponseCode(503))
            downServer.start()
            try {
                container.preferences.update { it.copy(mangaLocalMode = false) }
                container.suwayomiStore.save(
                    SuwayomiConnection(downServer.url("/").toString(), SuwayomiAuthMode.NONE, allowHttp = true, id = "down-suw", name = "Down"),
                    makeActive = true,
                )
                container.mangaRepo.syncLibrary()
                val updatedChapters = container.db.queryMangaChapters(valley.id).sortedBy { it.sourceOrder }
                assertEquals(listOf("Ch 1", "Ch 2", "Ch 10", "Ch 11"), updatedChapters.map { it.name })
            } finally {
                downServer.shutdown()
            }

            // 4. Removing watched comic folder or series NEVER deletes user files on disk
            container.mangaRepo.removeLocalComicFolder(folder.id)
            assertNull(container.db.getMangaSeries(valley.id))
            assertTrue(ch1File.isFile && ch2File.isFile && ch10File.isFile && ch11File.isFile)
            assertNotNull("Standalone single-file comic remains intact", container.db.getMangaSeries(sCbz.id))
        }
    }

    @Test
    fun sidebarPreferencesPreserveActionSyncAndFiltersOrderAndIncludeNewLocalActions() {
        val prefs = DesktopAppPreferences()
        val booksActions = prefs.sidebarItems
            .filter { it.id.section == SidebarSection.ACTIONS && !it.id.mangaOnly }
            .map { it.id }
        val mangaActions = prefs.sidebarItems
            .filter { it.id.section == SidebarSection.ACTIONS && !it.id.booksOnly }
            .map { it.id }

        assertEquals(SidebarItemId.ACTION_SYNC, booksActions[0])
        assertEquals(SidebarItemId.ACTION_FILTERS, booksActions[1])
        assertTrue(SidebarItemId.ACTION_ADD_FOLDER in booksActions)

        assertEquals(SidebarItemId.ACTION_SYNC, mangaActions[0])
        assertEquals(SidebarItemId.ACTION_FILTERS, mangaActions[1])
        assertTrue(SidebarItemId.ACTION_IMPORT_COMIC in mangaActions)
        assertTrue(SidebarItemId.ACTION_ADD_COMIC_FOLDER in mangaActions)
    }

    // ── Helpers ──

    private fun createPdf(target: File, title: String, author: String, pages: Int): File {
        target.parentFile?.mkdirs()
        PDDocument().use { doc ->
            doc.documentInformation.title = title
            doc.documentInformation.author = author
            repeat(pages) { i ->
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 14f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("$title - Page ${i + 1}")
                    cs.endText()
                }
            }
            doc.save(target)
        }
        return target
    }

    private fun createTextEpub(target: File, title: String, author: String, bodyText: String): File {
        target.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            zos.putNextEntry(ZipEntry("mimetype"))
            zos.write("application/epub+zip".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write("""<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zos.write("""<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>$title</dc:title><dc:creator>$author</dc:creator></metadata><manifest><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="ch1"/></spine></package>""".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zos.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>$title</h1><p>$bodyText</p></body></html>""".toByteArray())
            zos.closeEntry()
        }
        return target
    }

    private fun createImageComicEpub(target: File, title: String, pages: List<ByteArray>): File {
        target.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            zos.putNextEntry(ZipEntry("mimetype"))
            zos.write("application/epub+zip".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write("""<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
            zos.closeEntry()
            val manifest = buildString {
                pages.forEachIndexed { i, _ ->
                    append("""<item id="p$i" href="p$i.xhtml" media-type="application/xhtml+xml"/>""")
                    append("""<item id="img$i" href="images/p$i.png" media-type="image/png"${if (i == 0) " properties=\"cover-image\"" else ""}/>""")
                }
            }
            val spine = pages.indices.joinToString("") { """<itemref idref="p$it"/>""" }
            zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zos.write("""<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>$title</dc:title></metadata><manifest>$manifest</manifest><spine>$spine</spine></package>""".toByteArray())
            zos.closeEntry()
            pages.forEachIndexed { i, bytes ->
                zos.putNextEntry(ZipEntry("OEBPS/images/p$i.png"))
                zos.write(bytes)
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("OEBPS/p$i.xhtml"))
                zos.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><img src="images/p$i.png"/></body></html>""".toByteArray())
                zos.closeEntry()
            }
        }
        return target
    }

    private fun createCbz(target: File, entries: Map<String, ByteArray>): File {
        target.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return target
    }

    private fun createRar4Cbr(target: File, entries: Map<String, ByteArray>): File {
        target.parentFile?.mkdirs()
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00))
        val arch = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0); put(0x73.toByte()); putShort(0); putShort(13); putShort(0); putInt(0)
        }.array()
        writeHeaderCrc(arch)
        out.write(arch)
        for ((name, data) in entries) {
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val headSize = 32 + nameBytes.size
            val crc32 = CRC32().apply { update(data) }.value.toInt()
            val fh = ByteBuffer.allocate(headSize).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0); put(0x74.toByte()); putShort(0x8000.toShort()); putShort(headSize.toShort())
                putInt(data.size); putInt(data.size); put(3.toByte()); putInt(crc32); putInt(0)
                put(20.toByte()); put(0x30.toByte()); putShort(nameBytes.size.toShort()); putInt(0x20)
                put(nameBytes)
            }.array()
            writeHeaderCrc(fh)
            out.write(fh)
            out.write(data)
        }
        val end = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0); put(0x7B.toByte()); putShort(0x4000.toShort()); putShort(7)
        }.array()
        writeHeaderCrc(end)
        out.write(end)
        target.writeBytes(out.toByteArray())
        return target
    }

    private fun writeHeaderCrc(header: ByteArray) {
        val crc = CRC32().apply { update(header, 2, header.size - 2) }.value.toInt() and 0xFFFF
        header[0] = (crc and 0xFF).toByte()
        header[1] = ((crc ushr 8) and 0xFF).toByte()
    }

    private fun tinyPng(r: Int, g: Int, b: Int): ByteArray {
        val img = java.awt.image.BufferedImage(32, 48, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val rgb = (r shl 16) or (g shl 8) or b
        for (y in 0 until 48) for (x in 0 until 32) img.setRGB(x, y, rgb)
        val baos = ByteArrayOutputStream()
        javax.imageio.ImageIO.write(img, "png", baos)
        return baos.toByteArray()
    }
}
