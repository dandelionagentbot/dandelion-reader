package app.dandelion.reader

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID
import app.dandelion.reader.network.RouteDraft
import app.dandelion.reader.reader.PdfDocumentTools
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class V3140LocalFoldersAndComicsTest {
    @get:Rule val temp = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: LibraryDatabase
    private lateinit var scope: CoroutineScope

    private val pdfBoxValidator = object : PdfValidator {
        override fun validate(file: File): Int = PDDocument.load(file).use { doc ->
            require(doc.numberOfPages > 0) { "Empty PDF" }
            doc.numberOfPages
        }
    }

    @Before fun setUp() {
        PdfDocumentTools.ensureInitialized(context)
        context.deleteDatabase("v3140-test.db")
        database = Room.databaseBuilder(context, LibraryDatabase::class.java, "v3140-test.db")
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        File(context.filesDir, "pdfs").deleteRecursively()
        File(context.filesDir, "covers").deleteRecursively()
        File(context.filesDir, "local_comics").deleteRecursively()
        File(context.filesDir, "manga_page_cache").deleteRecursively()
    }

    @After fun tearDown() {
        scope.cancel()
        database.close()
        context.deleteDatabase("v3140-test.db")
    }

    // -------------------------------------------------------------------------
    // 1. Books Local Folders & Unified Pull-to-Refresh (Calibre + Local Folders)
    // -------------------------------------------------------------------------

    @Test fun `books local folder scans subfolders recursively, updates incrementally, preserves progress, and removes cleanly`() = runBlocking {
        val prefs = Preferences(context)
        val store = SecureConnectionStore(context)
        val repo = LibraryRepository(
            context = context,
            dao = database.library(),
            connections = store,
            preferences = prefs,
            scope = scope,
            pdfValidator = pdfBoxValidator,
        )

        val rootDir = temp.newFolder("MyBooks")
        val subDir = File(rootDir, "SciFi/Classics").apply { mkdirs() }
        val hiddenDir = File(rootDir, ".hidden").apply { mkdirs() }

        val pdf1 = createTestPdf(File(rootDir, "Field Notes.pdf"), "Field Notes", "Ada Writer", 2)
        val epub1 = createTestTextEpub(File(subDir, "Alpine Essays.epub"), "Alpine Essays", "Clara Author", "Deep mountain flora prose.")
        createTestPdf(File(hiddenDir, "Secret.pdf"), "Should Skip", "Hidden", 1)
        File(rootDir, "readme.txt").writeText("ignored")
        File(subDir, "broken.pdf").writeText("not a valid pdf")
        File(subDir, "download.pdf.part").writeText("partial")

        // 1. Add folder -> scans subfolders recursively and skips hidden/invalid files
        val (folder, addSummary) = repo.addLocalFolder(Uri.fromFile(rootDir))
        assertEquals(LOCAL_FOLDER_SCOPE_BOOKS, folder.scope)
        assertEquals("MyBooks", folder.displayName)
        assertEquals(2, addSummary.booksAdded)
        assertEquals(2, addSummary.totalMatchedFiles)
        assertEquals(1, addSummary.skippedInvalid)

        val booksAfterAdd = database.library().books(LOCAL_LIBRARY_KEY)
        assertEquals(2, booksAfterAdd.size)
        val fieldBook = booksAfterAdd.first { it.title == "Field Notes" }
        val alpineBook = booksAfterAdd.first { it.title == "Alpine Essays" }

        // Save reading progress & user-edited metadata on Field Notes
        database.library().saveProgress(
            ReadingProgress(
                bookId = fieldBook.id,
                page = 1,
                pageCount = 2,
                offset = 0.5f,
                mode = ReadingMode.BOOK,
                started = true,
                finished = false,
                lastRead = 123_456L,
            ),
        )
        database.library().updateLocalBookFullMetadata(
            id = fieldBook.id,
            title = "Custom Field Notes",
            authors = listOf("Ada Writer"),
            series = "Botany #1",
            tags = listOf("Edited"),
            description = "User curated",
            publisher = "",
            language = "en",
            isbn = "",
            publishedAt = fieldBook.publishedAt,
            revision = "edited:1",
            searchText = "custom field notes",
        )

        // 2. Add a new book in another subfolder & remove Alpine Essays, then rescan
        val sub2 = File(rootDir, "Papers").apply { mkdirs() }
        createTestPdf(File(sub2, "New Paper.pdf"), "New Paper", "Prof. North", 3)
        assertTrue(epub1.delete())
        // Ensure unchanged pdf1 stays skipped incrementally
        assertTrue(pdf1.isFile)

        val rescanSummary = repo.scanLocalFolders()
        assertEquals(1, rescanSummary.booksAdded)
        assertEquals(1, rescanSummary.booksRemoved)
        assertEquals(2, rescanSummary.totalMatchedFiles)

        val booksAfterRescan = database.library().books(LOCAL_LIBRARY_KEY)
        assertEquals(2, booksAfterRescan.size)
        assertTrue(booksAfterRescan.any { it.title == "New Paper" })
        assertTrue(booksAfterRescan.any { it.id == fieldBook.id && it.title == "Custom Field Notes" })
        assertFalse(booksAfterRescan.any { it.id == alpineBook.id })

        // Progress was preserved on Field Notes
        assertEquals(1, database.library().progress(fieldBook.id)?.page)

        // 3. Remove folder -> removes folder books from library while preserving progress & original files on disk
        repo.removeLocalFolder(folder.id)
        assertTrue(database.library().localFolders(LOCAL_FOLDER_SCOPE_BOOKS).isEmpty())
        assertTrue(database.library().books(LOCAL_LIBRARY_KEY).isEmpty())
        assertEquals(1, database.library().progress(fieldBook.id)?.page)
        assertTrue("Original file in user folder must never be deleted", pdf1.isFile)
    }

    @Test fun `unified pull-to-refresh updates BOTH Calibre-Web OPDS and local folders together and survives server failure`() = runBlocking {
        var failCalibre = false
        var calibreBooks = listOf(
            "1" to "Calibre Book One",
        )

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (failCalibre) return MockResponse().setResponseCode(503).setBody("Service unavailable")
                val entries = calibreBooks.joinToString("\n") { (id, title) ->
                    """
                    <entry>
                      <id>urn:uuid:00000000-0000-0000-0000-00000000000$id</id>
                      <title>$title</title>
                      <author><name>Server Author</name></author>
                      <updated>2026-01-0${id}T00:00:00Z</updated>
                      <link rel="http://opds-spec.org/acquisition" href="/opds/download/$id/pdf" type="application/pdf" length="4096"/>
                    </entry>
                    """.trimIndent()
                }
                val xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                    "<feed xmlns=\"http://www.w3.org/2005/Atom\">\n" +
                    "  <title>Calibre Test</title>\n" +
                    entries + "\n</feed>"
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/atom+xml")
                    .setBody(xml)
            }
        }
        server.start()
        try {
            val prefs = Preferences(context)
            val store = SecureConnectionStore(context)
            val repo = LibraryRepository(
                context = context,
                dao = database.library(),
                connections = store,
                preferences = prefs,
                scope = scope,
                pdfValidator = pdfBoxValidator,
            )

            val endpoint = server.url("/opds").toString()
            val conn = app.dandelion.reader.network.Connection(
                endpoint = endpoint,
                username = "",
                password = "",
                allowHttp = true,
                name = "Test Calibre",
            )
            store.setActiveForTest(conn)
            val folderDir = temp.newFolder("SyncedBooks")
            createTestPdf(File(folderDir, "Local One.pdf"), "Local One", "Local Author", 1)
            repo.addLocalFolder(Uri.fromFile(folderDir))

            // Initial unified synchronize updates both Calibre and Local folder
            repo.synchronize(forceFull = true)
            assertEquals(1, database.library().books(conn.libraryKey).size)
            assertEquals(1, database.library().books(LOCAL_LIBRARY_KEY).size)

            // Now add BOTH a new Calibre book AND a new local folder book, and pull down once!
            calibreBooks = listOf("1" to "Calibre Book One", "2" to "Calibre Book Two")
            createTestPdf(File(folderDir, "Local Two.pdf"), "Local Two", "Local Author", 1)
            repo.synchronize(forceFull = true)

            assertEquals(2, database.library().books(conn.libraryKey).size)
            assertEquals(2, database.library().books(LOCAL_LIBRARY_KEY).size)

            // Now simulate Calibre offline (503) + add a third local book -> local folder MUST still update!
            failCalibre = true
            createTestPdf(File(folderDir, "Local Three.pdf"), "Local Three", "Local Author", 1)
            runCatching { repo.synchronize(forceFull = true) }

            val localsAfterOffline = database.library().books(LOCAL_LIBRARY_KEY)
            assertEquals(3, localsAfterOffline.size)
            assertTrue(localsAfterOffline.any { it.title == "Local Three" })
        } finally {
            server.shutdown()
        }
    }

    @Test fun `Room MIGRATION_12_13 adds scoped local_folders and local_folder_entries tables cleanly`() = runBlocking {
        val migName = "v12-to-v13-mig.db"
        context.deleteDatabase(migName)
        val dbPath = context.getDatabasePath(migName)
        dbPath.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbPath, null).use { raw ->
            raw.version = 12
            raw.execSQL("CREATE TABLE `books` (`id` TEXT NOT NULL, `libraryKey` TEXT NOT NULL, `remoteId` TEXT NOT NULL, `title` TEXT NOT NULL, `authors` TEXT NOT NULL, `description` TEXT NOT NULL, `tags` TEXT NOT NULL, `series` TEXT NOT NULL, `coverUrl` TEXT, `coverPath` TEXT, `pdfUrl` TEXT, `pdfBytes` INTEGER NOT NULL, `revision` TEXT NOT NULL, `searchText` TEXT NOT NULL, `seenAt` INTEGER NOT NULL, `available` INTEGER NOT NULL, `publishedAt` INTEGER NOT NULL, `language` TEXT NOT NULL, `publisher` TEXT NOT NULL, `isbn` TEXT NOT NULL, `formats` TEXT NOT NULL, `epubUrl` TEXT, `epubBytes` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            raw.execSQL("CREATE INDEX `index_books_libraryKey` ON `books` (`libraryKey`)")
            raw.execSQL("CREATE TABLE `progress` (`bookId` TEXT NOT NULL, `page` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `offset` REAL NOT NULL, `mode` TEXT NOT NULL, `started` INTEGER NOT NULL, `finished` INTEGER NOT NULL, `lastRead` INTEGER NOT NULL, PRIMARY KEY(`bookId`))")
            raw.execSQL("CREATE TABLE `downloads` (`bookId` TEXT NOT NULL, `state` TEXT NOT NULL, `bytes` INTEGER NOT NULL, `total` INTEGER NOT NULL, `path` TEXT, `error` TEXT, PRIMARY KEY(`bookId`))")
            raw.execSQL("CREATE TABLE `reading_sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL, `bookTitle` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `pagesRead` INTEGER NOT NULL, `startPage` INTEGER NOT NULL, `endPage` INTEGER NOT NULL, `dayKey` TEXT NOT NULL)")
            raw.execSQL("CREATE INDEX `index_reading_sessions_bookId` ON `reading_sessions` (`bookId`)")
            raw.execSQL("CREATE INDEX `index_reading_sessions_endedAt` ON `reading_sessions` (`endedAt`)")
            raw.execSQL("CREATE INDEX `index_reading_sessions_dayKey` ON `reading_sessions` (`dayKey`)")
            raw.execSQL("CREATE TABLE `pdf_page_cache` (`bookId` TEXT NOT NULL, `fileLength` INTEGER NOT NULL, `lastModified` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `dimensionsJson` TEXT NOT NULL, PRIMARY KEY(`bookId`))")
            raw.execSQL("CREATE TABLE `pdf_crop_cache` (`bookId` TEXT NOT NULL, `fileLength` INTEGER NOT NULL, `lastModified` INTEGER NOT NULL, `cropsJson` TEXT NOT NULL, PRIMARY KEY(`bookId`))")
            raw.execSQL("CREATE TABLE `pdf_bookmarks` (`bookId` TEXT NOT NULL, `page` INTEGER NOT NULL, `label` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`bookId`, `page`))")
            raw.execSQL("CREATE INDEX `index_pdf_bookmarks_bookId` ON `pdf_bookmarks` (`bookId`)")
            raw.execSQL("CREATE TABLE `pdf_highlights` (`id` TEXT NOT NULL, `bookId` TEXT NOT NULL, `page` INTEGER NOT NULL, `colorArgb` INTEGER NOT NULL, `text` TEXT NOT NULL, `comment` TEXT NOT NULL DEFAULT '', `rectsJson` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            raw.execSQL("CREATE INDEX `index_pdf_highlights_bookId` ON `pdf_highlights` (`bookId`)")
            raw.execSQL("CREATE INDEX `index_pdf_highlights_bookId_page` ON `pdf_highlights` (`bookId`, `page`)")
            raw.execSQL("CREATE TABLE `pdf_drawings` (`id` TEXT NOT NULL, `bookId` TEXT NOT NULL, `page` INTEGER NOT NULL, `colorArgb` INTEGER NOT NULL, `strokeWidth` REAL NOT NULL, `pointsJson` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `anchorFraction` REAL NOT NULL DEFAULT 0, PRIMARY KEY(`id`))")
            raw.execSQL("CREATE INDEX `index_pdf_drawings_bookId` ON `pdf_drawings` (`bookId`)")
            raw.execSQL("CREATE INDEX `index_pdf_drawings_bookId_page` ON `pdf_drawings` (`bookId`, `page`)")
            raw.execSQL("CREATE TABLE `book_shelves` (`libraryKey` TEXT NOT NULL, `id` TEXT NOT NULL, `name` TEXT NOT NULL, `isMagic` INTEGER NOT NULL, `sortOrder` INTEGER NOT NULL, PRIMARY KEY(`libraryKey`, `id`))")
            raw.execSQL("CREATE INDEX `index_book_shelves_libraryKey` ON `book_shelves` (`libraryKey`)")
            raw.execSQL("CREATE TABLE `book_shelf_cross_ref` (`libraryKey` TEXT NOT NULL, `shelfId` TEXT NOT NULL, `bookId` TEXT NOT NULL, PRIMARY KEY(`libraryKey`, `shelfId`, `bookId`))")
            raw.execSQL("CREATE INDEX `index_book_shelf_cross_ref_libraryKey` ON `book_shelf_cross_ref` (`libraryKey`)")
            raw.execSQL("CREATE INDEX `index_book_shelf_cross_ref_shelfId` ON `book_shelf_cross_ref` (`shelfId`)")
            raw.execSQL("CREATE INDEX `index_book_shelf_cross_ref_bookId` ON `book_shelf_cross_ref` (`bookId`)")
            raw.execSQL("CREATE TABLE `manga_categories` (`serverId` TEXT NOT NULL, `id` INTEGER NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `isDefault` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, PRIMARY KEY(`serverId`, `id`))")
            raw.execSQL("CREATE INDEX `index_manga_categories_serverId` ON `manga_categories` (`serverId`)")
            raw.execSQL("CREATE TABLE `manga_series` (`id` TEXT NOT NULL, `serverId` TEXT NOT NULL, `remoteId` INTEGER NOT NULL, `title` TEXT NOT NULL, `author` TEXT NOT NULL, `artist` TEXT NOT NULL, `description` TEXT NOT NULL, `status` TEXT NOT NULL, `genresJson` TEXT NOT NULL, `sourceId` TEXT NOT NULL, `sourceName` TEXT NOT NULL, `thumbnailUrl` TEXT, `coverPath` TEXT, `inLibrary` INTEGER NOT NULL, `unreadCount` INTEGER NOT NULL, `downloadedCount` INTEGER NOT NULL, `totalChapters` INTEGER NOT NULL, `lastReadAt` INTEGER NOT NULL, `latestChapterAt` INTEGER NOT NULL, `preferredReaderMode` TEXT, `searchText` TEXT NOT NULL, `remoteUrl` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`))")
            raw.execSQL("CREATE INDEX `index_manga_series_serverId` ON `manga_series` (`serverId`)")
            raw.execSQL("CREATE INDEX `index_manga_series_inLibrary` ON `manga_series` (`inLibrary`)")
            raw.execSQL("CREATE INDEX `index_manga_series_lastReadAt` ON `manga_series` (`lastReadAt`)")
            raw.execSQL("CREATE INDEX `index_manga_series_latestChapterAt` ON `manga_series` (`latestChapterAt`)")
            raw.execSQL("CREATE TABLE `manga_category_cross_ref` (`seriesId` TEXT NOT NULL, `categoryId` INTEGER NOT NULL, PRIMARY KEY(`seriesId`, `categoryId`))")
            raw.execSQL("CREATE INDEX `index_manga_category_cross_ref_seriesId` ON `manga_category_cross_ref` (`seriesId`)")
            raw.execSQL("CREATE INDEX `index_manga_category_cross_ref_categoryId` ON `manga_category_cross_ref` (`categoryId`)")
            raw.execSQL("CREATE TABLE `manga_chapters` (`id` TEXT NOT NULL, `seriesId` TEXT NOT NULL, `remoteId` INTEGER NOT NULL, `name` TEXT NOT NULL, `chapterNumber` REAL NOT NULL, `scanlator` TEXT NOT NULL, `uploadDate` INTEGER NOT NULL, `fetchedAt` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `isRead` INTEGER NOT NULL, `isBookmarked` INTEGER NOT NULL, `lastPageRead` INTEGER NOT NULL, `lastReadAt` INTEGER NOT NULL, `localState` TEXT NOT NULL, `localPath` TEXT, `localBytes` INTEGER NOT NULL, `serverDownloaded` INTEGER NOT NULL, `sourceOrder` INTEGER NOT NULL, `remoteUrl` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`))")
            raw.execSQL("CREATE INDEX `index_manga_chapters_seriesId` ON `manga_chapters` (`seriesId`)")
            raw.execSQL("CREATE INDEX `index_manga_chapters_fetchedAt` ON `manga_chapters` (`fetchedAt`)")
            raw.execSQL("CREATE INDEX `index_manga_chapters_localState` ON `manga_chapters` (`localState`)")
            raw.execSQL("CREATE INDEX `index_manga_chapters_isBookmarked` ON `manga_chapters` (`isBookmarked`)")
            raw.execSQL("CREATE INDEX `index_manga_chapters_serverDownloaded` ON `manga_chapters` (`serverDownloaded`)")
            raw.execSQL("CREATE TABLE `pending_manga_sync` (`chapterId` TEXT NOT NULL, `serverId` TEXT NOT NULL, `remoteChapterId` INTEGER NOT NULL, `isRead` INTEGER, `lastPageRead` INTEGER, `isBookmarked` INTEGER, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`chapterId`))")
            raw.execSQL("CREATE INDEX `index_pending_manga_sync_serverId` ON `pending_manga_sync` (`serverId`)")
        }

        val migrated = Room.databaseBuilder(context, LibraryDatabase::class.java, migName)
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
            .allowMainThreadQueries()
            .build()
        try {
            migrated.library().upsertLocalFolder(
                LocalFolderEntity("f1", "file:///books", "Books", "/books", 1L, 2L, 3, null, LOCAL_FOLDER_SCOPE_BOOKS),
            )
            migrated.library().upsertLocalFolder(
                LocalFolderEntity("f2", "file:///comics", "Comics", "/comics", 1L, 2L, 4, null, LOCAL_FOLDER_SCOPE_MANGA),
            )
            assertEquals(1, migrated.library().localFolders(LOCAL_FOLDER_SCOPE_BOOKS).size)
            assertEquals(1, migrated.library().localFolders(LOCAL_FOLDER_SCOPE_MANGA).size)
        } finally {
            migrated.close()
            context.deleteDatabase(migName)
        }
    }

    // -------------------------------------------------------------------------
    // 2. Manga Local Comics (CBZ, CBR RAR4 + ZIP fallback, PDF, Image-EPUB, Text-EPUB, Folders)
    // -------------------------------------------------------------------------

    @Test fun `LocalComicSupport parses CBZ, real RAR4 CBR, renamed-ZIP CBR, and EPUB comic vs prose accurately`() {
        val png1 = tinyPngBytes(0xE0, 0x40, 0x40)
        val png2 = tinyPngBytes(0x40, 0xE0, 0x40)
        val png10 = tinyPngBytes(0x40, 0x40, 0xE0)

        // 1. CBZ with ComicInfo.xml & natural numeric sort (page_2 before page_10)
        val cbz = createTestCbz(
            File(temp.root, "Vol1.cbz"),
            entries = mapOf(
                "page_10.png" to png10,
                "page_2.png" to png2,
                "page_1.png" to png1,
                "__MACOSX/._page_1.png" to byteArrayOf(1, 2, 3),
                "ComicInfo.xml" to """
                    <ComicInfo>
                      <Series>Starlight Drifters</Series>
                      <Title>Departure</Title>
                      <Number>1.5</Number>
                      <Writer>Hana Sato</Writer>
                      <Penciller>Kenji Mori</Penciller>
                      <Summary>Crossing the outer belt.</Summary>
                      <Genre>Sci-Fi, Adventure</Genre>
                      <Manga>YesAndRightToLeft</Manga>
                    </ComicInfo>
                """.trimIndent().toByteArray(),
            ),
        )
        assertEquals(LocalComicFormat.CBZ, LocalComicSupport.detectFormat(cbz))
        val (cbzImages, info) = LocalComicSupport.listCbzImages(cbz)
        assertEquals(listOf("page_1.png", "page_2.png", "page_10.png"), cbzImages)
        assertNotNull(info)
        assertEquals("Starlight Drifters", info!!.series)
        assertEquals("Departure", info.title)
        assertEquals(1.5f, info.number!!, 0.001f)
        assertEquals("Hana Sato", info.writer)
        assertEquals("Kenji Mori", info.penciller)
        assertEquals(listOf("Sci-Fi", "Adventure"), info.genres)
        assertEquals(true, info.isManga)

        // 2. Real RAR4 CBR archive parsed & single-pass extracted via unrar5j (be.stef.rar.RarArchive)
        val rarCbr = createTestRar4Cbr(
            File(temp.root, "RealArchive.cbr"),
            entries = linkedMapOf(
                "ch1/010.png" to png10,
                "ch1/002.png" to png2,
                "ch1/001.png" to png1,
            ),
        )
        assertTrue(LocalComicSupport.isRarFile(rarCbr))
        assertEquals(LocalComicFormat.CBR, LocalComicSupport.detectFormat(rarCbr))
        val (cbrImages, _) = LocalComicSupport.listCbrImages(rarCbr)
        assertEquals(listOf("ch1/001.png", "ch1/002.png", "ch1/010.png"), cbrImages)
        val cacheDir = temp.newFolder("cbr-cache")
        val extracted = LocalComicSupport.extractAllCbrImages(rarCbr, cacheDir)
        assertEquals(3, extracted.size)
        assertArrayEquals(png1, extracted[0].readBytes())
        assertArrayEquals(png2, extracted[1].readBytes())
        assertArrayEquals(png10, extracted[2].readBytes())

        // 3. Renamed ZIP with .cbr extension handled gracefully via magic-byte detection
        val zipAsCbr = createTestCbz(File(temp.root, "DisguisedZip.cbr"), mapOf("01.png" to png1, "02.png" to png2))
        assertEquals(LocalComicFormat.CBZ, LocalComicSupport.detectFormat(zipAsCbr))
        assertEquals(listOf("01.png", "02.png"), LocalComicSupport.listCbrImages(zipAsCbr).first)

        // 4. Image-heavy Manga EPUB vs Prose/Light-Novel EPUB
        val mangaEpub = createTestImageComicEpub(File(temp.root, "MangaVol1.epub"), "Manga Vol 1", listOf(png1, png2, png10))
        val mangaInspect = LocalComicSupport.inspectEpubForManga(mangaEpub)
        assertTrue("Fixed-layout image EPUB must be classified as image comic", mangaInspect.isImageComic)
        assertEquals(3, mangaInspect.spineImagePaths.size)

        val proseText = List(120) { "wandering" }.joinToString(" ")
        val novelEpub = createTestTextEpub(File(temp.root, "LightNovel.epub"), "Light Novel 1", "Author", proseText)
        val novelInspect = LocalComicSupport.inspectEpubForManga(novelEpub)
        assertFalse("Prose EPUB must route to reflowable text EPUB reader", novelInspect.isImageComic)
    }

    @Test fun `MangaRepository imports single comics and scans comic folders with subfolders and unified pull-to-refresh`() = runBlocking {
        val prefs = Preferences(context)
        val suwStore = SecureSuwayomiStore(context)
        val repo = MangaRepository(
            context = context,
            dao = database.manga(),
            libraryDao = database.library(),
            store = suwStore,
            preferences = prefs,
            scope = scope,
        )

        val png1 = tinyPngBytes(0xDD, 0x33, 0x33)
        val png2 = tinyPngBytes(0x33, 0xDD, 0x33)

        // 1. Single-file imports: CBZ, real RAR4 CBR, PDF, Image-EPUB, Prose-EPUB
        val singleCbz = createTestCbz(File(temp.root, "SoloOneShot.cbz"), mapOf("01.png" to png1, "02.png" to png2))
        val singleCbr = createTestRar4Cbr(File(temp.root, "RarOneShot.cbr"), linkedMapOf("01.png" to png1, "02.png" to png2))
        val singlePdf = createTestPdf(File(temp.root, "PdfComic.pdf"), "PDF Comic", "Illustrator", 3)
        val singleImgEpub = createTestImageComicEpub(File(temp.root, "ImgComic.epub"), "Image Comic EPUB", listOf(png1, png2))
        val singleTextEpub = createTestTextEpub(File(temp.root, "NovelVol1.epub"), "Novel Vol 1", "Novelist", List(140) { "story" }.joinToString(" "))

        val (sCbz, cbzCh) = repo.importLocalComic(Uri.fromFile(singleCbz))
        val (sCbr, cbrCh) = repo.importLocalComic(Uri.fromFile(singleCbr))
        val (sPdf, pdfCh) = repo.importLocalComic(Uri.fromFile(singlePdf))
        val (sImgEpub, imgEpubCh) = repo.importLocalComic(Uri.fromFile(singleImgEpub))
        val (sTextEpub, textEpubCh) = repo.importLocalComic(Uri.fromFile(singleTextEpub))

        assertTrue(sCbz.isLocalComic)
        assertTrue(sCbr.isLocalComic)
        assertTrue(sPdf.isLocalComic)
        assertTrue(sImgEpub.isLocalComic)
        assertTrue(sTextEpub.isLocalComic)

        assertEquals(LOCAL_COMIC_CBZ_MARKER, cbzCh.remoteUrl)
        assertEquals(LOCAL_COMIC_CBR_MARKER, cbrCh.remoteUrl)
        assertEquals(LOCAL_COMIC_PDF_MARKER, pdfCh.remoteUrl)
        assertEquals(3, pdfCh.pageCount)
        assertEquals(LOCAL_COMIC_EPUB_IMAGES_MARKER, imgEpubCh.remoteUrl)
        assertTrue(textEpubCh.isLocalComicEpubText)

        // Verify page resolution works for CBZ, CBR, PDF, and Image-EPUB
        val cbzPages = repo.resolveChapterPages(cbzCh)
        assertTrue(cbzPages is MangaPageSource.Remote && cbzPages.urls.size == 2)
        val cbrPages = repo.resolveChapterPages(cbrCh)
        assertTrue(cbrPages is MangaPageSource.Local && cbrPages.files.size == 2)
        val pdfPages = repo.resolveChapterPages(pdfCh)
        assertTrue(pdfPages is MangaPageSource.Remote && pdfPages.urls.size == 3)
        val epubPages = repo.resolveChapterPages(imgEpubCh)
        assertTrue(epubPages is MangaPageSource.Remote && epubPages.urls.size == 2)

        // 2. Folder with subfolders -> subfolders become multi-chapter series in natural order
        val comicRoot = temp.newFolder("MyComics")
        val sagaDir = File(comicRoot, "Mountain Saga").apply { mkdirs() }
        createTestCbz(File(sagaDir, "Ch 10.cbz"), mapOf("01.png" to png1))
        createTestRar4Cbr(File(sagaDir, "Ch 2.cbr"), linkedMapOf("01.png" to png2))
        createTestPdf(File(sagaDir, "Ch 1.pdf"), "Ch 1", "Author", 2)
        createTestCbz(File(comicRoot, "Root Standalone.cbz"), mapOf("01.png" to png1))

        val (folder, summary) = repo.addLocalComicFolder(Uri.fromFile(comicRoot))
        assertEquals(LOCAL_FOLDER_SCOPE_MANGA, folder.scope)
        assertEquals(4, summary.booksAdded)

        val visibleLibrary = database.manga().observeLibrarySeries(LOCAL_MANGA_SERVER_ID).first()
        val sagaSeries = visibleLibrary.firstOrNull { it.title == "Mountain Saga" }
        assertNotNull("Subfolder must become a multi-chapter series", sagaSeries)
        val sagaChapters = database.manga().chapters(sagaSeries!!.id).sortedBy { it.sourceOrder }
        assertEquals(listOf("Ch 1", "Ch 2", "Ch 10"), sagaChapters.map { it.name })

        // 3. Add a new chapter to subfolder & trigger unified local refresh -> picks it up automatically!
        createTestCbz(File(sagaDir, "Ch 11.cbz"), mapOf("01.png" to png1))
        repo.refreshLocalLibraryFromSources()
        val refreshedChapters = database.manga().chapters(sagaSeries.id).sortedBy { it.sourceOrder }
        assertEquals(listOf("Ch 1", "Ch 2", "Ch 10", "Ch 11"), refreshedChapters.map { it.name })

        // 4. Remove folder -> removes folder series/chapters without affecting standalone single-file imports or disk files
        repo.removeLocalComicFolder(folder.id)
        assertNull(database.manga().series(sagaSeries.id))
        assertNotNull(database.manga().series(sCbz.id))
        assertTrue("Original user comic file must remain untouched", File(sagaDir, "Ch 11.cbz").isFile)
    }

    // -------------------------------------------------------------------------
    // Test fixture generators
    // -------------------------------------------------------------------------

    private fun createTestPdf(target: File, title: String, author: String, pages: Int): File {
        target.parentFile?.mkdirs()
        PDDocument().use { doc ->
            doc.documentInformation.title = title
            doc.documentInformation.author = author
            repeat(pages) { i ->
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("$title - Page ${i + 1}")
                    cs.endText()
                }
            }
            doc.save(target)
        }
        return target
    }

    private fun createTestTextEpub(target: File, title: String, author: String, bodyText: String): File {
        target.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            zos.putNextEntry(ZipEntry("mimetype"))
            zos.write("application/epub+zip".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write(
                """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent().toByteArray(),
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zos.write(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>$title</dc:title>
                    <dc:creator>$author</dc:creator>
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                  </spine>
                </package>
                """.trimIndent().toByteArray(),
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zos.write(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml"><head><title>$title</title></head>
                <body><h1>$title</h1><p>$bodyText</p></body></html>
                """.trimIndent().toByteArray(),
            )
            zos.closeEntry()
        }
        return target
    }

    private fun createTestImageComicEpub(target: File, title: String, pages: List<ByteArray>): File {
        target.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            zos.putNextEntry(ZipEntry("mimetype"))
            zos.write("application/epub+zip".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write(
                """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
                """.trimIndent().toByteArray(),
            )
            zos.closeEntry()

            val manifestItems = buildString {
                pages.forEachIndexed { i, _ ->
                    append("""<item id="p$i" href="p$i.xhtml" media-type="application/xhtml+xml"/>""")
                    append("""<item id="img$i" href="images/p$i.png" media-type="image/png"${if (i == 0) " properties=\"cover-image\"" else ""}/>""")
                }
            }
            val spineItems = pages.indices.joinToString("") { """<itemref idref="p$it"/>""" }
            zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zos.write(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>$title</dc:title>
                    <dc:creator>Comic Artist</dc:creator>
                  </metadata>
                  <manifest>$manifestItems</manifest>
                  <spine>$spineItems</spine>
                </package>
                """.trimIndent().toByteArray(),
            )
            zos.closeEntry()

            pages.forEachIndexed { i, bytes ->
                zos.putNextEntry(ZipEntry("OEBPS/images/p$i.png"))
                zos.write(bytes)
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("OEBPS/p$i.xhtml"))
                zos.write(
                    """<html xmlns="http://www.w3.org/1999/xhtml"><body><img src="images/p$i.png"/></body></html>""".toByteArray(),
                )
                zos.closeEntry()
            }
        }
        return target
    }

    private fun createTestCbz(target: File, entries: Map<String, ByteArray>): File {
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

    /**
     * Builds a spec-compliant RAR 4.x STORE (`0x30`) archive with valid CRC16 header checksums
     * and CRC32 file checksums to test `be.stef.rar.RarArchive` end-to-end.
     */
    private fun createTestRar4Cbr(target: File, entries: Map<String, ByteArray>): File {
        target.parentFile?.mkdirs()
        val out = ByteArrayOutputStream()
        // Marker block
        out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00))
        // Archive header (13 bytes)
        val arch = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
        arch.putShort(0) // CRC placeholder
        arch.put(0x73.toByte())
        arch.putShort(0) // flags
        arch.putShort(13) // size
        arch.putShort(0) // reserved1
        arch.putInt(0) // reserved2
        val archBytes = arch.array()
        writeHeaderCrc(archBytes)
        out.write(archBytes)

        // File headers + raw stored bytes
        for ((name, data) in entries) {
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val headSize = 32 + nameBytes.size
            val crc32 = CRC32().apply { update(data) }.value.toInt()
            val fh = ByteBuffer.allocate(headSize).order(ByteOrder.LITTLE_ENDIAN)
            fh.putShort(0) // CRC placeholder
            fh.put(0x74.toByte()) // file header
            fh.putShort(0x8000.toShort()) // flags: long block (ADD_SIZE present)
            fh.putShort(headSize.toShort())
            fh.putInt(data.size) // PACK_SIZE
            fh.putInt(data.size) // UNP_SIZE
            fh.put(3.toByte()) // Unix
            fh.putInt(crc32)
            fh.putInt(0) // DOS time
            fh.put(20.toByte()) // UNP_VER 2.0
            fh.put(0x30.toByte()) // METHOD = STORE
            fh.putShort(nameBytes.size.toShort())
            fh.putInt(0x20) // ATTR
            fh.put(nameBytes)
            val fhBytes = fh.array()
            writeHeaderCrc(fhBytes)
            out.write(fhBytes)
            out.write(data)
        }

        // End of archive header (7 bytes)
        val end = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
        end.putShort(0)
        end.put(0x7B.toByte())
        end.putShort(0x4000.toShort())
        end.putShort(7)
        val endBytes = end.array()
        writeHeaderCrc(endBytes)
        out.write(endBytes)

        target.writeBytes(out.toByteArray())
        return target
    }

    private fun writeHeaderCrc(header: ByteArray) {
        val crc = CRC32().apply { update(header, 2, header.size - 2) }.value.toInt() and 0xFFFF
        header[0] = (crc and 0xFF).toByte()
        header[1] = ((crc ushr 8) and 0xFF).toByte()
    }

    /** Generates a valid 4x4 PNG in pure bytes (no Bitmap/ImageIO dependency needed in Robolectric). */
    private fun tinyPngBytes(r: Int, g: Int, b: Int): ByteArray {
        val width = 4
        val height = 4
        val raw = ByteArrayOutputStream()
        for (y in 0 until height) {
            raw.write(0) // filter type 0
            for (x in 0 until width) {
                raw.write(r)
                raw.write(g)
                raw.write(b)
            }
        }
        val deflater = java.util.zip.Deflater()
        deflater.setInput(raw.toByteArray())
        deflater.finish()
        val idatData = ByteArrayOutputStream()
        val buf = ByteArray(256)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            idatData.write(buf, 0, n)
        }
        deflater.end()

        fun chunk(type: String, payload: ByteArray): ByteArray {
            val bb = ByteBuffer.allocate(12 + payload.size).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(payload.size)
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            bb.put(typeBytes)
            bb.put(payload)
            val crc = CRC32().apply {
                update(typeBytes)
                update(payload)
            }.value.toInt()
            bb.putInt(crc)
            return bb.array()
        }

        val ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(width)
            putInt(height)
            put(8.toByte()) // bit depth
            put(2.toByte()) // RGB
            put(0.toByte())
            put(0.toByte())
            put(0.toByte())
        }.array()

        val png = ByteArrayOutputStream()
        png.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        png.write(chunk("IHDR", ihdr))
        png.write(chunk("IDAT", idatData.toByteArray()))
        png.write(chunk("IEND", ByteArray(0)))
        return png.toByteArray()
    }
}
