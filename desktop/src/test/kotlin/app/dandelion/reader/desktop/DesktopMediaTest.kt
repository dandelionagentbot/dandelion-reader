package app.dandelion.reader.desktop

import androidx.compose.ui.graphics.toPixelMap
import app.dandelion.reader.data.*
import app.dandelion.reader.network.Connection
import app.dandelion.reader.network.SuwayomiConnection
import app.dandelion.reader.reader.DesktopMangaReader
import app.dandelion.reader.ui.DesktopDandelionTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopMediaTest {
    @get:Rule val temp = TemporaryFolder()

    private fun webp() = Surface.makeRasterN32Premul(64, 128).use { surface ->
        surface.canvas.clear(0xffff0000.toInt())
        surface.canvas.clipRect(Rect.makeXYWH(0f, 64f, 64f, 64f))
        surface.canvas.clear(0xff0000ff.toInt())
        surface.makeImageSnapshot().use { it.encodeToData(EncodedImageFormat.WEBP, 100)!!.use { data -> data.bytes } }
    }

    private fun MockWebServer.image() = enqueue(MockResponse().setBody(Buffer().write(webp())))
    private fun MockWebServer.data(json: String) = enqueue(MockResponse().setBody("""{"data":$json}"""))

    private fun checkMedia(block: suspend DesktopAppContainer.(MockWebServer, SuwayomiConnection) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            val connection = SuwayomiConnection(server.url("/").toString(), allowHttp = true)
            DesktopAppContainer(DesktopPaths(temp.newFolder("app"), temp.newFolder("docs"))).use { app ->
                app.preferences.update { it.copy(mangaLocalMode = false) }
                app.suwayomiStore.save(connection, true)
                app.block(server, connection)
            }
        }
    }

    @Test fun webpCoversRecoverFromCorruptFilesAndChangeWithRevision() = checkMedia { server, _ ->
        val cal = Connection(server.url("/opds").toString(), "", "", true)
        val book = BookEntity("b", cal.id, "1", "Sample", emptyList(), coverUrl = server.url("/cover/1").toString())
        db.upsertBooks(listOf(book))
        server.image()
        assertEquals(64, covers.book(book, cal)?.width)
        val saved = requireNotNull(db.getLibraryBook(book.id)).book
        val file = File(requireNotNull(saved.coverPath))
        assertEquals(128, covers.book(saved, null)?.height)
        assertEquals(1, server.requestCount)
        file.writeText("corrupted")
        server.image()
        assertNotNull(covers.book(saved, cal))
        file.openImage().use { img ->
            assertTrue(img.decodeRows(0, 64).toPixelMap()[10, 10].red > .9f)
            assertTrue(img.decodeRows(64, 64).toPixelMap()[10, 10].blue > .9f)
        }
        server.image()
        assertNotNull(covers.book(saved.copy(revision = "new"), cal))
        assertNotEquals(file.path, db.getLibraryBook(book.id)?.book?.coverPath)
        assertEquals(3, server.requestCount)
    }

    @Test fun chapterResolutionDefersImagesUntilRequestedAndDisablesImplicitProgress() = checkMedia { server, conn ->
        val series = MangaSeriesEntity(mangaSeriesId(conn.id, 7), conn.id, 7, "Series")
        db.upsertMangaSeries(listOf(series))
        val chapter = MangaChapterEntity(mangaChapterId(conn.id, 9), series.id, 9, "Chapter", lastPageRead = 1)
        server.data("""{"fetchChapterPages":{"pages":["/p/0","/p/1?updateProgress=true","/p/2"]}}""")
        val pages = mangaRepo.loadChapterPages(chapter).getOrThrow()
        assertEquals(3, pages.count)
        assertEquals(1, server.requestCount)
        assertTrue(server.takeRequest().body.readUtf8().contains("fetchChapterPages"))
        server.image()
        val resumed = pages.fileAt(chapter.lastPageRead)
        assertEquals("/p/1?updateProgress=false", server.takeRequest().path)
        assertEquals(resumed, pages.fileAt(1))
        assertEquals(2, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(500))
        assertTrue(runCatching { pages.fileAt(2) }.isFailure)
        assertEquals("/p/2?updateProgress=false", server.takeRequest().path)
        server.image()
        assertTrue(pages.fileAt(2, refresh = true).isFile)
        server.takeRequest()
        val downloaded = chapter.copy(serverDownloaded = true, sourceOrder = 3, pageCount = 3)
        server.image()
        mangaRepo.loadChapterPages(downloaded).getOrThrow().fileAt(0)
        assertEquals("/api/v1/manga/7/chapter/3/page/0?updateProgress=false", server.takeRequest().path)
    }

    @Test fun doublePageReaderResumesTallPagesAndOnlySavesRenderedSpreads() = runBlocking {
        val file = temp.newFile("strip.webp")
        Surface.makeRasterN32Premul(240, 3100).use { surface ->
            surface.canvas.clear(0xff4488aa.toInt())
            surface.makeImageSnapshot().use { img ->
                img.encodeToData(EncodedImageFormat.WEBP)!!.use { file.writeBytes(it.bytes) }
            }
        }
        val chapter = MangaChapterEntity("chapter", "series", 9, "Chapter", lastPageRead = 3)
        val requests = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val saved = mutableListOf<Pair<Boolean?, Int?>>()
        val releasePage = CompletableDeferred<Unit>()
        val pages = DesktopChapterPages(4) { index, _ ->
            requests.add(index)
            if (index == 2) releasePage.await()
            file
        }
        val scene = androidx.compose.ui.ImageComposeScene(width = 960, height = 680, density = androidx.compose.ui.unit.Density(1f)) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopMangaReader(
                    series = MangaSeriesEntity("series", "server", 1, "Test", preferredReaderMode = MangaReaderMode.DOUBLE_PAGE.name),
                    chapters = listOf(chapter), initialChapter = chapter, preferences = DesktopAppPreferences(),
                    loadPages = { Result.success(pages) }, shelfNames = listOf("Manhwa"), onUpdatePreferences = {},
                    onUpdateChapterProgress = { _, read, page -> saved.add(read to page) },
                    onRecordSession = {}, onToggleFullscreen = {}, onClose = {},
                )
            }
        }
        try {
            suspend fun renderFrame() {
                scene.render(System.nanoTime()).close()
                delay(10)
            }
            withTimeout(5000) { while (requests.size < 2) renderFrame() }
            repeat(4) { renderFrame() }
            assertEquals(listOf(3, 2), requests.toList())
            assertTrue(saved.isEmpty())
            releasePage.complete(Unit)
            withTimeout(5000) { while (saved.isEmpty()) renderFrame() }
            assertEquals(listOf(true to 3), saved)
        } finally { scene.close() }
    }

    @Test fun shelfVisibilitySurvivesCreationAndRefreshAndFallsBackWhenHidden() = checkMedia { server, conn ->
        val category = MangaCategoryEntity(conn.id, 1, "Manhwa")
        db.replaceMangaCategories(conn.id, listOf(category))
        db.setMangaCategoryHidden(conn.id, 1, true)
        server.data("""{"createCategory":{"category":{"id":2,"name":"Manga","order":2}}}""")
        mangaRepo.createCategory(" Manga ").getOrThrow()
        assertTrue(server.takeRequest().body.readUtf8().contains("createCategory"))
        assertTrue(mangaRepo.createCategory("manga").isFailure)
        val categories = db.queryMangaCategories(conn.id)
        assertEquals(2, categories.size)
        db.replaceMangaCategories(conn.id, categories.map { it.copy(hidden = false) })
        assertTrue(db.queryMangaCategories(conn.id).first().hidden)
        assertNull(effectiveMangaShelf(categories, emptyList(), 1, true))
        assertEquals(2, effectiveMangaShelf(categories, emptyList(), 1, false))
        assertEquals(MangaReaderMode.WEBTOON, defaultMangaReaderModeForShelves(listOf("Manhwa")))
        assertEquals(MangaReaderMode.PAGED_RTL, defaultMangaReaderModeForShelves(listOf("Manga"), MangaReaderMode.WEBTOON))
        assertEquals(1, server.requestCount)
    }

    @Test fun syncLoadsRecentLibraryChaptersAndMissingThumbnails() = checkMedia { server, conn ->
        server.data("""{"categories":{"nodes":[{"id":3,"name":"Manga"}]}}""")
        server.data("""{"mangas":{"nodes":[{"id":7,"title":"Series","categories":{"nodes":[{"id":3}]}}]}}""")
        server.data("""{"chapters":{"nodes":[{"id":12,"mangaId":7,"name":"New"},{"id":13,"mangaId":8,"name":"Other"}]}}""")
        server.image()
        assertEquals(1, mangaRepo.syncLibrary().getOrThrow())
        val series = withTimeout(5000) { mangaRepo.library.first { it.singleOrNull()?.series?.coverPath != null }.single() }
        assertTrue(File(requireNotNull(series.series.coverPath)).isFile)
        assertEquals(setOf(3), series.categoryIds)
        assertEquals(12, db.queryRecentMangaUpdates(conn.id).single().chapter.remoteId)
        repeat(3) { server.takeRequest() }
        assertEquals("/api/v1/manga/7/thumbnail", server.takeRequest().path)
    }

    @Test fun oldSidebarEntriesAreIgnoredAndModeSettingsPersistIndependently() {
        val file = temp.newFile("prefs.json")
        file.writeText("""{"sidebarItems":[{"id":"ACTION_MANAGE_SHELVES"},{"id":"ACTION_SYNC"}]}""")
        val prefs = DesktopPreferences(file)
        assertEquals(SidebarItemId.ACTION_SYNC, prefs.current.sidebarItems.first().id)
        prefs.update { it.copy(pdfTapZones = false, pdfDimming = .15f, mangaDimming = .45f, mangaShowAllShelf = false,
            mangaSelectedCategoryId = 3, mangaPreloadPages = 7, appMode = AppMode.MANGA) }
        val restored = DesktopPreferences(file).current
        assertFalse(restored.pdfTapZones)
        assertFalse(restored.mangaShowAllShelf)
        assertEquals(3, restored.mangaSelectedCategoryId)
        assertEquals(7, restored.mangaPreloadPages)
        assertEquals(.15f, restored.pdfDimming, .001f)
        assertEquals(.45f, restored.mangaDimming, .001f)
        assertFalse(file.readText().contains("ACTION_MANAGE_SHELVES"))
    }

    @Test fun queueAndUpdateCommandsAreScopedToTheSelectedServer() = checkMedia { server, conn ->
        assertTrue(runCatching { mangaRepo.controlQueue("other-server", false) }.isFailure)
        assertEquals(0, server.requestCount)
        for ((command, operation) in listOf(true to "startDownloader", false to "stopDownloader", null to "clearDownloader")) {
            server.data("{}")
            server.data("""{"downloadStatus":{"state":"STOPPED","queue":[]}}""")
            assertFalse(mangaRepo.controlQueue(conn.id, command).isRunning)
            assertTrue(server.takeRequest().body.readUtf8().contains(operation))
            assertTrue(server.takeRequest().body.readUtf8().contains("downloadStatus"))
        }
        server.data("{}")
        server.data("{}")
        mangaRepo.dequeueChapter(conn.id, 15)
        assertTrue(server.takeRequest().body.readUtf8().contains("dequeueChapterDownloads"))
        server.takeRequest()
        server.data("{}")
        mangaRepo.triggerLibraryUpdate(conn.id, 3)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"categories\":[3]"))
    }

    @Test fun localAndServerDownloadRemovalStaySeparate() = checkMedia { server, conn ->
        val series = MangaSeriesEntity(mangaSeriesId(conn.id, 1), conn.id, 1, "Series")
        db.upsertMangaSeries(listOf(series))
        val dir = paths.mangaChapterDownloadDir(series.title, "Chapter", 9)
        val page = File(dir, "0001.webp").apply { writeBytes(webp()) }
        val notes = File(dir, "notes.txt").apply { writeText("user file") }
        val chapter = MangaChapterEntity(mangaChapterId(conn.id, 9), series.id, 9, "Chapter",
            localPath = dir.path, localState = MangaChapterEntity.READY, serverDownloaded = true)
        db.upsertMangaChapters(listOf(chapter))
        val local = mangaRepo.loadChapterPages(chapter).getOrThrow()
        assertEquals(1, local.count)
        assertEquals(page, local.fileAt(0))
        mangaRepo.removeLocalDownloads(conn.id)
        assertFalse(page.exists())
        assertTrue(notes.exists())
        assertTrue(db.queryMangaChapters(series.id).single().serverDownloaded)
        assertEquals(0, server.requestCount)
        server.data("""{"chapters":{"nodes":[{"id":9}]}}""")
        server.data("{}")
        mangaRepo.removeServerDownloads(conn.id)
        server.takeRequest()
        assertTrue(server.takeRequest().body.readUtf8().contains("deleteDownloadedChapters"))
        assertFalse(db.queryMangaChapters(series.id).single().serverDownloaded)
    }
}
