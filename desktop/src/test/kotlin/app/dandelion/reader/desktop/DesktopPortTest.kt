package app.dandelion.reader.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import app.dandelion.reader.data.*
import app.dandelion.reader.network.AcademicMetadataLookup
import app.dandelion.reader.network.Connection
import app.dandelion.reader.network.ShelfmarkConnection
import app.dandelion.reader.network.SuwayomiAuthMode
import app.dandelion.reader.network.SuwayomiConnection
import app.dandelion.reader.reader.DesktopPdfEngine
import app.dandelion.reader.reader.DesktopReadingGeometry
import app.dandelion.reader.reader.DesktopTilingMath
import app.dandelion.reader.reader.PageSize
import app.dandelion.reader.reader.PageCrop
import app.dandelion.reader.reader.NormalizedRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class DesktopPortTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun downloadsRootLivesUnderUserDocumentsDandelionReader() {
        val defaultDownloads = DesktopPaths.defaultDownloadsRootDir()
        assertEquals("DandelionReader", defaultDownloads.name)
        assertTrue(
            "Expected Downloads parent to be user Documents folder, got: ${defaultDownloads.parentFile}",
            defaultDownloads.parentFile?.name.equals("Documents", ignoreCase = true) ||
                defaultDownloads.parentFile == DesktopPaths.resolveUserDocumentsDir(),
        )

        val customRoot = File(temp.root, "Documents/DandelionReader")
        val paths = DesktopPaths(appDataDir = File(temp.root, "AppData"), downloadsRootDir = customRoot)
        paths.ensureDirectories()
        assertEquals(File(customRoot, "Books"), paths.booksDownloadDir)
        assertEquals(File(customRoot, "Manga"), paths.mangaDownloadDir)

        val pdfDest = paths.bookDownloadFile("b1", "Field Notes: Volume 1?")
        assertEquals("Field Notes Volume 1.pdf", pdfDest.name)
        assertEquals(paths.booksDownloadDir.canonicalFile, pdfDest.parentFile.canonicalFile)

        val mangaDir = paths.mangaChapterDownloadDir("Witch Hat Atelier", "Ch. 12: Starlight", 12)
        assertTrue(mangaDir.isDirectory)
        assertTrue(mangaDir.canonicalPath.startsWith(paths.mangaDownloadDir.canonicalPath))
    }

    @Test
    fun secretVaultEncryptsCredentialsWithoutPlaintextLeak() {
        val vault = DesktopSecretVault(File(temp.root, "secrets"))
        val calStore = DesktopConnectionStore(vault)
        calStore.save(Connection("https://books.example.com/opds", "alice", "super-secret-pass-42", allowHttp = false, name = "Home Calibre"))

        val sealedFile = File(temp.root, "secrets/calibre_connections.sealed")
        assertTrue(sealedFile.isFile)
        val rawDisk = sealedFile.readText()
        assertFalse("Password must never appear in plaintext on disk", rawDisk.contains("super-secret-pass-42"))
        assertFalse("Username must never appear in plaintext on disk", rawDisk.contains("alice"))

        val reloaded = DesktopConnectionStore(vault).apply { load() }
        assertEquals("super-secret-pass-42", reloaded.connection.value?.password)
        assertEquals("Home Calibre", reloaded.connection.value?.name)

        val shelfStore = DesktopShelfmarkStore(vault)
        shelfStore.save(ShelfmarkConnection("https://shelf.example.com", "api-key-999", false, "Shelfmark"))
        val shelfReloaded = DesktopShelfmarkStore(vault).apply { load() }
        assertEquals("api-key-999", shelfReloaded.connection.value?.apiKey)

        val suwStore = DesktopSuwayomiStore(vault)
        suwStore.save(SuwayomiConnection("http://192.168.1.50:4567", SuwayomiAuthMode.BEARER, bearerToken = "tok-abc", allowHttp = true, name = "NAS"))
        val suwReloaded = DesktopSuwayomiStore(vault).apply { load() }
        assertEquals("tok-abc", suwReloaded.connection.value?.bearerToken)
    }

    @Test
    fun configurableLeftColumnPreferencesPersistOrderVisibilityAndWidth() {
        // Verify default navigation order & labels match Android Destination / MangaDestination exactly
        val defaultBooksNav = defaultSidebarItems()
            .filter { it.id.section == SidebarSection.NAVIGATION && it.id.booksOnly }
            .map { it.id.defaultLabel }
        assertEquals(listOf("Library", "Reading", "Browse", "Downloaded"), defaultBooksNav)

        val defaultMangaNav = defaultSidebarItems()
            .filter { it.id.section == SidebarSection.NAVIGATION && it.id.mangaOnly }
            .map { it.id.defaultLabel }
        assertEquals(listOf("Library", "Updates", "Browse", "Downloaded"), defaultMangaNav)

        val defaultBooksActions = defaultSidebarItems()
            .filter { it.id.section == SidebarSection.ACTIONS && !it.id.mangaOnly }
            .map { it.id }
        val defaultMangaActions = defaultSidebarItems()
            .filter { it.id.section == SidebarSection.ACTIONS && !it.id.booksOnly }
            .map { it.id }
        assertEquals(SidebarItemId.ACTION_FILTERS, defaultBooksActions[1])
        assertEquals(SidebarItemId.ACTION_FILTERS, defaultMangaActions[1])

        val prefsFile = File(temp.root, "prefs.json")
        val prefs = DesktopPreferences(prefsFile)
        val customOrder = defaultSidebarItems().toMutableList().apply {
            val idx = indexOfFirst { it.id == SidebarItemId.ACTION_IMPORT_PDF }
            val moved = removeAt(idx)
            add(0, moved)
        }.map {
            if (it.id == SidebarItemId.NAV_BOOKS_BROWSE) it.copy(visible = false) else it
        }

        prefs.update {
            it.copy(
                sidebarCollapsed = true,
                sidebarWidthPreset = SidebarWidthPreset.WIDE,
                sidebarShowSectionLabels = false,
                sidebarShowBadges = false,
                sidebarItems = customOrder,
            )
        }

        val reloaded = DesktopPreferences(prefsFile).current
        assertTrue(reloaded.sidebarCollapsed)
        assertEquals(SidebarWidthPreset.WIDE, reloaded.sidebarWidthPreset)
        assertFalse(reloaded.sidebarShowSectionLabels)
        assertFalse(reloaded.sidebarShowBadges)
        assertEquals(SidebarItemId.ACTION_IMPORT_PDF, reloaded.sidebarItems.first().id)
        assertFalse(reloaded.sidebarItems.first { it.id == SidebarItemId.NAV_BOOKS_BROWSE }.visible)
    }

    @Test
    fun desktopLanguagePreferencePersistsAndRendersCastilianSpanishSettings() {
        val prefsFile = File(temp.root, "lang_prefs.json")
        val prefs = DesktopPreferences(prefsFile)
        assertEquals(app.dandelion.reader.i18n.AppLanguage.ENGLISH, prefs.current.appLanguage)

        prefs.update { it.copy(appLanguage = app.dandelion.reader.i18n.AppLanguage.SPANISH_ES) }
        assertEquals(app.dandelion.reader.i18n.AppLanguage.SPANISH_ES, app.dandelion.reader.i18n.AppI18n.currentLanguage)

        val reloaded = DesktopPreferences(prefsFile).current
        assertEquals(app.dandelion.reader.i18n.AppLanguage.SPANISH_ES, reloaded.appLanguage)

        assertEquals(
            listOf("Biblioteca", "Leyendo", "Explorar", "Descargados"),
            listOf(
                SidebarItemId.NAV_BOOKS_LIBRARY,
                SidebarItemId.NAV_BOOKS_READING,
                SidebarItemId.NAV_BOOKS_BROWSE,
                SidebarItemId.NAV_BOOKS_DOWNLOADED,
            ).map { app.dandelion.reader.i18n.SharedLabels.desktopSidebarItem(it.name, app.dandelion.reader.i18n.AppLanguage.SPANISH_ES) },
        )

        val paths = DesktopPaths(File(temp.root, "AppDataLang"), File(temp.root, "Documents/DandelionReader"))
        val scene = androidx.compose.ui.ImageComposeScene(width = 900, height = 1000, density = androidx.compose.ui.unit.Density(2f)) {
            app.dandelion.reader.ui.DesktopDandelionTheme(
                theme = AppTheme.GREEN,
                language = app.dandelion.reader.i18n.AppLanguage.SPANISH_ES,
            ) {
                app.dandelion.reader.ui.DesktopSettingsView(
                    preferences = reloaded,
                    paths = paths,
                    activeCalibre = null,
                    shelfmarkConnection = null,
                    activeSuwayomi = null,
                    onUpdatePreferences = {},
                    onOpenLeftColumnCustomizer = {},
                    onOpenServers = {},
                    onImportPdf = {},
                )
            }
        }
        try {
            val img = scene.render(0L)
            val bytes = img.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.bytes
            assertNotNull(bytes)
            assertTrue(bytes!!.size > 1024)
        } finally {
            scene.close()
            app.dandelion.reader.i18n.AppI18n.currentLanguage = app.dandelion.reader.i18n.AppLanguage.ENGLISH
        }
    }

    @Test
    fun pdfEngineAndLocalImportWorkEndToEnd() = runBlocking {
        val samplePdf = File(temp.root, "Field Notes.pdf")
        createSamplePdf(samplePdf)

        val paths = DesktopPaths(
            appDataDir = File(temp.root, "appdata"),
            downloadsRootDir = File(temp.root, "Documents/DandelionReader"),
        ).apply { ensureDirectories() }
        val db = DesktopDatabase(paths.databaseFile)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = DesktopLibraryRepository(
            paths = paths,
            db = db,
            connections = DesktopConnectionStore(DesktopSecretVault(paths.secretsDir)),
            preferences = DesktopPreferences(paths.preferencesFile),
            scope = scope,
        )

        val imported = repo.importLocalPdf(samplePdf).getOrThrow()
        assertEquals("Field Notes", imported.book.title)
        val cover = File(requireNotNull(imported.book.coverPath))
        val firstPage = cover.readBytes()
        assertTrue(cover.delete())
        val restored = requireNotNull(DesktopCovers(paths, db).book(imported.book, null))
        assertEquals(COVER_MAX_EDGE, restored.height)
        val restoredPath = requireNotNull(db.getLibraryBook(imported.book.id)?.book?.coverPath)
        assertArrayEquals(firstPage, File(restoredPath).readBytes())
        val savedPath = requireNotNull(imported.download?.path)
        assertTrue(
            "Imported PDF must be stored in Documents/DandelionReader/Books",
            File(savedPath).canonicalPath.startsWith(paths.booksDownloadDir.canonicalPath),
        )

        DesktopPdfEngine.open(imported.book.id, File(savedPath), db).use { engine ->
            assertEquals(4, engine.pageCount)
            val toc = engine.extractToc()
            assertEquals(2, toc.size)
            assertEquals("Chapter 1: Quiet Beginnings", toc[0].title)
            val matches = engine.searchText("dandelion")
            assertTrue("Expected search matches for 'dandelion'", matches.isNotEmpty())
            val bmp = engine.renderPage(0, targetDpi = 96, cropEnabled = true)
            assertTrue(bmp.width > 0 && bmp.height > 0)
            val dpi = engine.displayDpi(0, 1200, true)
            assertTrue(dpi > engine.displayDpi(0, 600, true))
            val sharp = engine.renderPage(0, targetDpi = dpi, cropEnabled = true)
            assertTrue(sharp.width >= 1200)
            val size = engine.effectivePageSize(0, true)
            assertEquals(size.width / size.height, sharp.width.toFloat() / sharp.height, 0.01f)
            val crop = PageCrop(.1f, .2f, .9f, .8f)
            assertEquals(NormalizedRect(0f, 0f, 1f, 1f), crop.project(NormalizedRect(.1f, .2f, .9f, .8f)))
        }

        val geom = DesktopReadingGeometry(
            pages = listOf(PageSize(600f, 900f), PageSize(600f, 900f), PageSize(1200f, 800f), PageSize(600f, 900f)),
            width = 1400f,
            height = 900f,
            mode = ReadingMode.DOUBLE_PAGE,
        )
        assertEquals(3, geom.spreads.size) // [0,1], [2] (wide splash kept solo), [3]
        assertEquals(listOf(0, 1), geom.spreads[0].pageIndices)
        assertEquals(listOf(2), geom.spreads[1].pageIndices)
        assertEquals(3, DesktopTilingMath.computeStripSlices(0, 800, 5200).size)

        db.close()
    }

    @Test
    fun desktopUpdaterChecksReleaseAndTransitionsStates() = runBlocking {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            server.enqueue(
                okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "tag_name": "v3.2.0",
                      "name": "Dandelion Reader v3.2.0",
                      "html_url": "https://github.com/dandelionagentbot/dandelion-reader/releases/tag/v3.2.0",
                      "assets": [
                        {
                          "name": "DandelionReader-Setup-Windows-x64.exe",
                          "browser_download_url": "$baseUrl/DandelionReader-Setup-Windows-x64.exe",
                          "size": 1024
                        },
                        {
                          "name": "DandelionReader-Linux-x64.AppImage",
                          "browser_download_url": "$baseUrl/DandelionReader-Linux-x64.AppImage",
                          "size": 2048
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val paths = DesktopPaths(File(temp.root, "AppData"), File(temp.root, "Documents/DandelionReader"))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val client = app.dandelion.reader.network.GitHubReleaseClient(apiBaseUrl = baseUrl)
            val updater = DesktopAppUpdater(
                paths = paths,
                scope = scope,
                releaseClient = client,
                currentVersion = "3.0.2",
                platformOverride = app.dandelion.reader.network.UpdatePlatform.WINDOWS_EXE,
            )
            assertFalse(updater.state.value.canStartUpdate)
            updater.checkForUpdates()
            var waited = 0
            while (updater.state.value !is app.dandelion.reader.network.AppUpdateState.UpdateAvailable && waited < 40) {
                kotlinx.coroutines.delay(50)
                waited++
            }
            val state = updater.state.value
            assertTrue("Expected UpdateAvailable, got $state", state is app.dandelion.reader.network.AppUpdateState.UpdateAvailable)
            assertTrue(state.canStartUpdate)
            val avail = state as app.dandelion.reader.network.AppUpdateState.UpdateAvailable
            assertEquals("DandelionReader-Setup-Windows-x64.exe", avail.release.asset.name)
            assertEquals("3.2.0", avail.release.version)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun updaterRowRendersAllVisualStatesCleanly() {
        val sampleRelease = app.dandelion.reader.network.ReleaseUpdateInfo(
            tagName = "v3.1.0",
            version = "3.1.0",
            title = "Dandelion Reader v3.1.0",
            htmlUrl = "https://github.com/dandelionagentbot/dandelion-reader/releases/tag/v3.1.0",
            asset = app.dandelion.reader.network.ReleaseAsset("DandelionReader-Setup-Windows-x64.exe", "https://github.com/dl/setup.exe", 10_000_000),
        )
        val states = listOf(
            app.dandelion.reader.network.AppUpdateState.Idle,
            app.dandelion.reader.network.AppUpdateState.UpToDate("3.0.2", "3.0.2"),
            app.dandelion.reader.network.AppUpdateState.Checking,
            app.dandelion.reader.network.AppUpdateState.UpdateAvailable(sampleRelease),
            app.dandelion.reader.network.AppUpdateState.Downloading(sampleRelease, 0.65f, 6_500_000, 10_000_000),
            app.dandelion.reader.network.AppUpdateState.Installing(sampleRelease, 0.9f, "Installing & restarting…"),
        )
        val scene = androidx.compose.ui.ImageComposeScene(width = 720, height = 880, density = androidx.compose.ui.unit.Density(2f)) {
            app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                androidx.compose.foundation.layout.Column(
                    modifier = androidx.compose.ui.Modifier
                        .fillMaxSize()
                        .background(app.dandelion.reader.ui.Ink.Background)
                        .padding(24.dp),
                ) {
                    states.forEach { st ->
                        app.dandelion.reader.ui.DesktopCheckForUpdatesRow(
                            state = st,
                            currentVersion = "3.0.2",
                            onCheck = {},
                            onInstall = {},
                        )
                    }
                }
            }
        }
        try {
            var nano = 0L
            repeat(20) {
                scene.render(nano)
                nano += 16_666_666L
            }
            val img = scene.render(nano)
            val bytes = img.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.bytes
            assertNotNull(bytes)
            assertTrue(bytes!!.size > 1024)
            System.getenv("DANDELION_PREVIEW_OUT")?.takeIf { it.isNotBlank() }?.let { outPath ->
                File(outPath).writeBytes(bytes)
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun unifiedDesktopIconsMatchAndroidSvgAndBrandMarkRenders() {
        val svgRes = DesktopPortTest::class.java.getResourceAsStream("/dandelion-reader.svg")?.use { it.readBytes() }
        assertNotNull("dandelion-reader.svg must be packaged in desktop resources", svgRes)
        val brandingSvg = listOf(File("branding/dandelion-reader.svg"), File("../branding/dandelion-reader.svg"))
            .firstOrNull { it.isFile }
        assertNotNull("branding/dandelion-reader.svg must exist", brandingSvg)
        assertEquals(
            "Desktop SVG must match official Android branding SVG",
            brandingSvg!!.readText(Charsets.UTF_8),
            String(svgRes!!, Charsets.UTF_8),
        )

        val pngRes = DesktopPortTest::class.java.getResourceAsStream("/dandelion-reader.png")?.use { it.readBytes() }
        assertNotNull("dandelion-reader.png must exist", pngRes)
        val decodedPng = org.jetbrains.skia.Image.makeFromEncoded(pngRes!!)
        assertEquals(512, decodedPng.width)
        assertEquals(512, decodedPng.height)
        decodedPng.close()

        val icoRes = DesktopPortTest::class.java.getResourceAsStream("/dandelion-reader.ico")?.use { it.readBytes() }
        assertNotNull("dandelion-reader.ico must exist", icoRes)
        assertTrue(icoRes!!.size > 6)
        val entryCount = (icoRes[4].toInt() and 0xFF) or ((icoRes[5].toInt() and 0xFF) shl 8)
        assertTrue("Windows ICO must include multi-resolution entries, got $entryCount", entryCount >= 7)

        val brandingMaster = listOf(File("branding/dandelion-reader.png"), File("../branding/dandelion-reader.png"))
            .firstOrNull { it.isFile }
        assertNotNull("branding/dandelion-reader.png master artwork must exist", brandingMaster)
        val decodedMaster = org.jetbrains.skia.Image.makeFromEncoded(brandingMaster!!.readBytes())
        assertEquals(1024, decodedMaster.width)
        assertEquals(1024, decodedMaster.height)
        decodedMaster.close()

        val repoRoot = brandingMaster.canonicalFile.parentFile!!.parentFile!!
        val expectedMipmaps = listOf(
            "mipmap-mdpi" to 108,
            "mipmap-hdpi" to 162,
            "mipmap-xhdpi" to 216,
            "mipmap-xxhdpi" to 324,
            "mipmap-xxxhdpi" to 432,
        )
        for ((bucket, expectedPx) in expectedMipmaps) {
            val fgFile = File(repoRoot, "app/src/main/res/$bucket/ic_launcher_foreground.png")
            assertTrue("Android adaptive foreground $bucket must exist", fgFile.isFile)
            val fgImg = org.jetbrains.skia.Image.makeFromEncoded(fgFile.readBytes())
            assertEquals("Expected $bucket width $expectedPx", expectedPx, fgImg.width)
            assertEquals("Expected $bucket height $expectedPx", expectedPx, fgImg.height)
            fgImg.close()
        }
        val inAppMark = File(repoRoot, "app/src/main/res/drawable-nodpi/dandelion_mark.png")
        assertTrue("Android in-app brand mark must exist", inAppMark.isFile)
        val markImg = org.jetbrains.skia.Image.makeFromEncoded(inAppMark.readBytes())
        assertEquals(512, markImg.width)
        assertEquals(512, markImg.height)
        markImg.close()

        val scene = androidx.compose.ui.ImageComposeScene(width = 128, height = 128, density = androidx.compose.ui.unit.Density(2f)) {
            app.dandelion.reader.ui.DandelionBrandMark(modifier = androidx.compose.ui.Modifier.fillMaxSize())
        }
        try {
            val img = scene.render(0L)
            val rendered = img.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.bytes
            assertNotNull(rendered)
            assertTrue("Rendered DandelionBrandMark PNG should be non-trivial", rendered!!.size > 2048)
        } finally {
            scene.close()
        }
    }

    @Test
    fun linuxPickerSanitizesPreloadEnvAndParsesPaths() {
        val parsed = WindowsPlatform.parsePickerOutputPaths("\n  /tmp/a.pdf \n/tmp/b book.pdf\n\n")
        assertEquals(listOf(File("/tmp/a.pdf"), File("/tmp/b book.pdf")), parsed)

        val pb = WindowsPlatform.sanitizedLinuxProcessBuilder("echo", "ok")
        assertNull(pb.environment()["DANDELION_APPIMAGE_PRELOAD"])
        assertNull(pb.environment()["DANDELION_ORIG_LD_PRELOAD"])
    }

    @Test
    fun pdfEngineDecodesEmbeddedJpegAndRepairsTocMojibake() = runBlocking {
        assertEquals("Prólogo a Análisis Matemático", DesktopPdfEngine.repairPdfMojibake("PrÃ³logo a AnÃ¡lisis MatemÃ¡tico"))
        assertEquals("1.1. Topología de R^n", DesktopPdfEngine.repairPdfMojibake("1.1. TopologÃ\u00ADa de R^n"))
        assertEquals("Prólogo a Análisis Matemático", DesktopPdfEngine.repairPdfMojibake("Prólogo a Análisis Matemático"))
        assertEquals("Plain ASCII Title", DesktopPdfEngine.repairPdfMojibake("Plain ASCII Title"))

        val pdfFile = File(temp.root, "embedded_jpeg.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val img = java.awt.image.BufferedImage(128, 128, java.awt.image.BufferedImage.TYPE_INT_RGB).apply {
                val g = createGraphics()
                g.color = java.awt.Color(42, 96, 72)
                g.fillRect(0, 0, 128, 128)
                g.color = java.awt.Color(235, 200, 110)
                g.fillOval(24, 24, 80, 80)
                g.dispose()
            }
            val pdImage = org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory.createFromImage(doc, img)
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(pdImage, 72f, 500f, 200f, 200f)
            }
            doc.save(pdfFile)
        }

        val engine = DesktopPdfEngine.open("jpeg-book", pdfFile, null)
        try {
            assertEquals(1, engine.pageCount)
            val bmp = engine.renderPage(0, targetDpi = 144, cropEnabled = true)
            assertTrue(bmp.width > 100 && bmp.height > 100)
        } finally {
            engine.close()
        }
    }

    @Test
    fun localPdfImportDeduplicatesAcrossExplorerAndDocumentsFolder() = runBlocking {
        val paths = DesktopPaths(File(temp.root, "AppDataDup"), File(temp.root, "DocumentsDup/DandelionReader"))
        paths.ensureDirectories()
        val db = DesktopDatabase(paths.databaseFile)
        val prefs = DesktopPreferences(paths.preferencesFile)
        val vault = DesktopSecretVault(paths.secretsDir)
        val store = DesktopConnectionStore(vault)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = DesktopLibraryRepository(paths, db, store, prefs, scope)

        val externalPdf = File(temp.root, "Calculus Textbook.pdf")
        createSamplePdf(externalPdf)

        val first = repo.importLocalPdf(externalPdf).getOrThrow()
        val storedFile = File(first.download!!.path!!)
        assertTrue(storedFile.isFile)
        assertEquals(paths.booksDownloadDir.canonicalFile, storedFile.parentFile.canonicalFile)

        // Save progress so we verify re-importing preserves reading progress
        repo.saveProgress(ReadingProgress(first.book.id, page = 2, pageCount = 4, started = true, lastRead = 1000L))

        // 1. Re-import the exact same file from Downloads / File Explorer
        val second = repo.importLocalPdf(externalPdf).getOrThrow()
        assertEquals(first.book.id, second.book.id)
        assertEquals(storedFile.canonicalPath, File(second.download!!.path!!).canonicalPath)
        assertEquals(2, second.progress?.page)

        // 2. Re-open the copy already living inside Documents/DandelionReader/Books
        val third = repo.importLocalPdf(storedFile).getOrThrow()
        assertEquals(first.book.id, third.book.id)
        assertEquals(2, third.progress?.page)

        // Verify strictly 1 book in DB and strictly 1 PDF in Documents/DandelionReader/Books
        assertEquals(1, db.queryLibraryBooks(null).size)
        val pdfsOnDisk = paths.booksDownloadDir.listFiles { f -> f.extension.equals("pdf", ignoreCase = true) }?.toList().orEmpty()
        assertEquals(1, pdfsOnDisk.size)

        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        db.close()
    }

    @Test
    fun pdfEngineEvictsPreviewsAndStreamsSearchWithoutBloatingWordCache() = runBlocking {
        val samplePdf = File(temp.root, "SearchAndCache.pdf")
        createSamplePdf(samplePdf)

        DesktopPdfEngine.open("cache-book", samplePdf, null).use { engine ->
            // Render preview then sharp page: preview should be replaced rather than duplicated in cache.
            engine.renderPage(0, targetDpi = 48, cropEnabled = false)
            assertEquals(1, engine.cachedBitmapCount)
            engine.renderPage(0, targetDpi = 180, cropEnabled = false)
            assertEquals(1, engine.cachedBitmapCount)
            assertTrue(engine.cachedBitmapBytes <= 80L * 1024L * 1024L)

            // Full-document search should stream uncached pages without growing wordsCache.
            val matches = engine.searchText("dandelion")
            assertEquals(4, matches.size)
            assertEquals(0, engine.cachedWordPageCount)

            // Interactive word selection still populates the bounded wordsCache.
            assertTrue(engine.extractPageWords(0).isNotEmpty())
            assertEquals(1, engine.cachedWordPageCount)
        }
    }

    @Test
    fun coverPrefetchSkipsMemoryDecodeAndVisibleLoadPopulatesSharedLru() = runBlocking {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        try {
            val pngBytes = org.jetbrains.skia.Surface.makeRasterN32Premul(600, 900).use { s ->
                s.canvas.clear(0xff336655.toInt())
                s.makeImageSnapshot().use { img ->
                    img.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.use { it.bytes }
                }
            }
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(pngBytes)))
            val paths = DesktopPaths(File(temp.root, "AppDataCov"), File(temp.root, "DocsCov/DandelionReader")).apply { ensureDirectories() }
            val db = DesktopDatabase(paths.databaseFile)
            val covers = DesktopCovers(paths, db)
            val conn = Connection(server.url("/opds").toString(), "", "", allowHttp = true)
            val book = BookEntity("b-cov", conn.libraryKey, "1", "Cover Test", emptyList(), coverUrl = server.url("/cover/1").toString())
            db.upsertBooks(listOf(book))

            // Background prefetch saves to disk and validates header without allocating an in-memory bitmap.
            assertTrue(covers.prefetch(book, conn))
            assertEquals(0, covers.cachedBitmapCount)
            assertNull(covers.peekBook(book))

            // Visible tile load decodes at COVER_MAX_EDGE and caches in shared memory LRU for instant peek.
            val loaded = requireNotNull(covers.book(book, conn))
            assertEquals(COVER_MAX_EDGE, loaded.height)
            assertEquals(1, covers.cachedBitmapCount)
            assertSame(loaded, covers.peekBook(book))
            assertEquals(1, server.requestCount)
            db.close()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun mangaBitmapCachePreSlicesNeighborsAndBoundsMemory() = runBlocking {
        val stripFile = temp.newFile("tall_strip.webp")
        org.jetbrains.skia.Surface.makeRasterN32Premul(400, 5000).use { s ->
            s.canvas.clear(0xff224466.toInt())
            s.makeImageSnapshot().use { img ->
                img.encodeToData(org.jetbrains.skia.EncodedImageFormat.WEBP, 80)!!.use { stripFile.writeBytes(it.bytes) }
            }
        }
        val slices = DesktopTilingMath.computeStripSlices(0, 400, 5000)
        assertEquals(3, slices.size)

        val cache = app.dandelion.reader.reader.DesktopMangaBitmapCache(maxBytes = 16L * 1024L * 1024L)
        val first = cache.load(0, stripFile, slices[0], slices)
        assertNotNull(first)
        // Loading slice 0 also slices its neighbor (slice 1) from the same decoded image.
        assertNotNull(cache.peek(0, stripFile, slices[1]))
        assertTrue(cache.cachedBytes <= 16L * 1024L * 1024L)
        cache.clear()
        assertEquals(0L, cache.cachedBytes)
    }

    @Test
    fun resizablePanelWidthsAndProgressBarPositionPersistAndReset() {
        val prefsFile = File(temp.root, "panel_prefs.json")
        val prefs = DesktopPreferences(prefsFile)
        assertFalse(prefs.current.hasCustomPanelSizes)
        assertEquals(ReaderProgressBarPosition.BOTTOM, prefs.current.readerProgressBarPosition)

        prefs.update {
            it.copy(
                leftSidebarWidthDp = 310,
                bookDetailWidthDp = 420,
                shelfmarkPanelWidthDp = 460,
                mangaDetailWidthDp = 440,
                filterPanelWidthDp = 360,
                readerPanelWidthDp = 340,
                readerProgressBarPosition = ReaderProgressBarPosition.TOP,
            )
        }
        assertTrue(prefs.current.hasCustomPanelSizes)

        val reloaded = DesktopPreferences(prefsFile).current
        assertEquals(310, reloaded.leftSidebarWidthDp)
        assertEquals(420, reloaded.bookDetailWidthDp)
        assertEquals(460, reloaded.shelfmarkPanelWidthDp)
        assertEquals(440, reloaded.mangaDetailWidthDp)
        assertEquals(360, reloaded.filterPanelWidthDp)
        assertEquals(340, reloaded.readerPanelWidthDp)
        assertEquals(ReaderProgressBarPosition.TOP, reloaded.readerProgressBarPosition)

        prefs.update { it.withDefaultPanelSizes() }
        val reset = DesktopPreferences(prefsFile).current
        assertFalse(reset.hasCustomPanelSizes)
        assertNull(reset.leftSidebarWidthDp)
        assertNull(reset.bookDetailWidthDp)
        assertNull(reset.shelfmarkPanelWidthDp)
        assertNull(reset.mangaDetailWidthDp)
        assertNull(reset.filterPanelWidthDp)
        assertNull(reset.readerPanelWidthDp)
        assertEquals(SidebarWidthPreset.STANDARD, reset.sidebarWidthPreset)
        assertEquals(ReaderProgressBarPosition.TOP, reset.readerProgressBarPosition)
    }

    @Test
    fun shelfmarkRepositoryLoadsEnabledEbookSourcesAndFiltersReleasesByProviderAndFormat(): Unit = runBlocking {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            // 1. /api/config
            server.enqueue(
                okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "release_version": "1.5.0",
                      "search_mode": "universal",
                      "default_release_source": "prowlarr",
                      "default_language": ["en"],
                      "metadata_sort_options": [
                        {"label": "Most relevant", "value": "relevance"},
                        {"label": "Highest rated", "value": "rating"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            // 2. /api/release-sources (includes disabled + audiobook-only sources that must be filtered out)
            server.enqueue(
                okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody(
                    """
                    [
                      {"name": "prowlarr", "display_name": "Prowlarr", "enabled": true, "supported_content_types": ["ebook"]},
                      {"name": "libgen", "display_name": "LibGen", "enabled": true, "supported_content_types": ["ebook"]},
                      {"name": "audiobooks", "display_name": "AudioOnly", "enabled": true, "supported_content_types": ["audiobook"]},
                      {"name": "disabled_src", "display_name": "Disabled", "enabled": false, "supported_content_types": ["ebook"]}
                    ]
                    """.trimIndent(),
                ),
            )
            // 3. /api/metadata/search
            server.enqueue(
                okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "books": [
                        {
                          "provider": "hardcover",
                          "provider_display_name": "Hardcover",
                          "provider_id": "hc-42",
                          "title": "Dune",
                          "authors": ["Frank Herbert"],
                          "publish_year": 1965
                        }
                      ],
                      "page": 1,
                      "has_more": false,
                      "total_found": 1
                    }
                    """.trimIndent(),
                ),
            )
            // 4. /api/releases?source=prowlarr
            server.enqueue(
                okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "releases": [
                        {
                          "source": "prowlarr",
                          "source_id": "rel-1",
                          "title": "Dune (1965) [EPUB]",
                          "size": "2.4 MB",
                          "size_bytes": 2516582,
                          "indexer": "MyAnonamouse",
                          "seeders": 42
                        },
                        {
                          "source": "prowlarr",
                          "source_id": "rel-2",
                          "title": "Dune Illustrated Edition",
                          "format": "pdf",
                          "size": "18.0 MB",
                          "size_bytes": 18874368,
                          "indexer": "Z-Library",
                          "seeders": 12
                        },
                        {
                          "source": "prowlarr",
                          "source_id": "rel-3",
                          "title": "Dune Kindle",
                          "format": "azw3",
                          "size": "3.1 MB",
                          "size_bytes": 3250585,
                          "indexer": "MyAnonamouse",
                          "seeders": 8
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )

            val vault = DesktopSecretVault(File(temp.root, "sm_secrets"))
            val store = DesktopShelfmarkStore(vault).apply {
                save(ShelfmarkConnection(baseUrl, "test-key", allowHttp = true, name = "Test Shelfmark"))
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val repo = DesktopShelfmarkRepository(store, scope) {}

            val (cfg, srcs) = repo.loadConfigAndSources().getOrThrow()
            assertEquals("prowlarr", cfg?.defaultReleaseSource)
            assertEquals(listOf("prowlarr", "libgen"), srcs.map { it.name })

            val page = repo.search("Dune", sort = "relevance").getOrThrow()
            assertEquals(1, page.books.size)
            val book = page.books.first()

            val relResult = repo.fetchReleases(book, source = "prowlarr").getOrThrow()
            val relUi = app.dandelion.reader.ui.DesktopShelfmarkReleasesUi(
                book = book,
                selectedSource = "prowlarr",
                releases = relResult.releases,
            )
            assertEquals(listOf("PDF", "EPUB", "AZW3"), relUi.availableFormats)
            assertEquals(listOf("MyAnonamouse", "Z-Library"), relUi.availableIndexers)
            // PDF_FIRST puts PDF first
            assertEquals("rel-2", relUi.filteredReleases.first().sourceId)
            // Filter by EPUB (inferred from title via displayFormat even though format field was null)
            val epubOnly = relUi.copy(formatFilter = "EPUB")
            assertEquals(listOf("rel-1"), epubOnly.filteredReleases.map { it.sourceId })
            // Filter by indexer
            val mamOnly = relUi.copy(indexerFilter = "MyAnonamouse")
            assertEquals(setOf("rel-1", "rel-3"), mamOnly.filteredReleases.map { it.sourceId }.toSet())

            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun pdfDisplayDpiSupersamplesForSharpDesktopText() = runBlocking {
        val samplePdf = File(temp.root, "SharpText.pdf")
        createSamplePdf(samplePdf)
        DesktopPdfEngine.open("sharp-book", samplePdf, null).use { engine ->
            val doublePageDpi = engine.displayDpi(0, 550, false)
            val singlePageDpi = engine.displayDpi(0, 900, false)
            val hiDpi = engine.displayDpi(0, 1500, false)
            assertTrue("Expected supersampled DPI >= 144 for desktop double-page slot, got $doublePageDpi", doublePageDpi >= 144)
            assertTrue("Expected monotonic DPI increase ($doublePageDpi < $singlePageDpi < $hiDpi)", doublePageDpi < singlePageDpi && singlePageDpi < hiDpi)
            val preview = engine.previewDpi(0, false)
            assertTrue("Preview DPI ($preview) should stay fast and lower than sharp display DPI ($doublePageDpi)", preview < doublePageDpi)
        }
    }

    @Test
    fun pdfRenderPageForDisplayMatchesExactPhysicalPixelsAndEvictsStaleResolutions(): Unit = runBlocking {
        val samplePdf = File(temp.root, "ExactPixels.pdf")
        createSamplePdf(samplePdf)
        DesktopPdfEngine.open("exact-book", samplePdf, null).use { engine ->
            val size = engine.effectivePageSize(0, false)
            val expectedAspect = size.width / size.height

            // 1. 2x supersampled + linear-light downsampled to exact 1:1 physical width (560px)
            val bmp560 = engine.renderPageForDisplay(0, targetWidthPx = 560, cropEnabled = false)
            assertTrue("Expected width ~560, got ${bmp560.width}", kotlin.math.abs(bmp560.width - 560) <= 1)
            val aspect560 = bmp560.width.toFloat() / bmp560.height.toFloat()
            assertTrue("Aspect ratio drifted: $aspect560 vs $expectedAspect", kotlin.math.abs(aspect560 - expectedAspect) < 0.02f)
            assertTrue(engine.hasExactCachedBitmapForWidth(0, 560, false))

            // 2. Zooming to 1120px produces exact 1:1 1120px bitmap and evicts stale 560px entry
            val bmp1120 = engine.renderPageForDisplay(0, targetWidthPx = 1120, cropEnabled = false)
            assertTrue("Expected width ~1120, got ${bmp1120.width}", kotlin.math.abs(bmp1120.width - 1120) <= 1)
            assertTrue(engine.hasExactCachedBitmapForWidth(0, 1120, false))
            assertFalse("Stale 560px bitmap should be evicted when zooming", engine.hasExactCachedBitmapForWidth(0, 560, false))

            // 3. Very wide zoom (2000px > 1800px 2x threshold) renders direct 1:1 exact width within cache budget
            val bmp2000 = engine.renderPageForDisplay(0, targetWidthPx = 2000, cropEnabled = false)
            assertTrue("Expected width ~2000, got ${bmp2000.width}", kotlin.math.abs(bmp2000.width - 2000) <= 1)
            assertTrue(engine.cachedBitmapBytes <= 80L * 1024L * 1024L)
        }
    }

    @Test
    fun nativePdfiumIsActiveOnLinuxX64AndSeparatesLcdCacheForDarkMode(): Unit = runBlocking {
        val samplePdf = File(temp.root, "PdfiumCrisp.pdf")
        createSamplePdf(samplePdf)
        DesktopPdfEngine.open("pdfium-book", samplePdf, null).use { engine ->
            val os = System.getProperty("os.name").orEmpty().lowercase()
            val arch = System.getProperty("os.arch").orEmpty().lowercase()
            if (os.contains("linux") && (arch == "amd64" || arch == "x86_64")) {
                assertTrue("Expected native PDFium backend to load on Linux x64", engine.usingNativePdfium)
            }
            val lcdBmp = engine.renderPageForDisplay(0, targetWidthPx = 720, cropEnabled = false, lcdText = true)
            assertTrue(engine.hasExactCachedBitmapForWidth(0, 720, false, lcdText = true))
            assertFalse(engine.hasExactCachedBitmapForWidth(0, 720, false, lcdText = false))
            val darkBmp = engine.renderPageForDisplay(0, targetWidthPx = 720, cropEnabled = false, lcdText = false)
            assertEquals(lcdBmp.width, darkBmp.width)
            assertEquals(lcdBmp.height, darkBmp.height)
            assertTrue(engine.hasExactCachedBitmapForWidth(0, 720, false, lcdText = false))
        }
    }

    @Test
    fun desktopCalibreDownloadSupportsEpubAndPdfFormats(): Unit = runBlocking {
        val epubBytes = java.io.ByteArrayOutputStream().also { baos ->
            java.util.zip.ZipOutputStream(baos).use { zos ->
                fun put(name: String, body: String) {
                    zos.putNextEntry(java.util.zip.ZipEntry(name))
                    zos.write(body.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
                put("mimetype", "application/epub+zip")
                put("META-INF/container.xml", """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
                put("content.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Desktop EPUB</dc:title><dc:creator>Ada</dc:creator></metadata><manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>""")
                put("c1.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Hello EPUB</h1><p>Foliate-style reading on desktop.</p></body></html>""")
            }
        }.toByteArray()

        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/epub+zip").setBody(Buffer().write(epubBytes)))
        server.start()
        try {
            val sandbox = temp.newFolder("epub-dl-sandbox")
            val paths = DesktopPaths(File(sandbox, "AppData"), File(sandbox, "Documents/DandelionReader"))
            paths.ensureDirectories()
            val db = DesktopDatabase(paths.databaseFile)
            val vault = DesktopSecretVault(paths.secretsDir)
            val store = DesktopConnectionStore(vault)
            val conn = Connection(server.url("/opds").toString(), "u", "p", allowHttp = true, name = "CWA")
            store.save(conn, makeActive = true)
            val prefs = DesktopPreferences(paths.preferencesFile)
            val repo = DesktopLibraryRepository(paths, db, store, prefs, this, DesktopCovers(paths, db))
            val book = BookEntity(
                id = "cwa:epub-1",
                libraryKey = conn.libraryKey,
                remoteId = "1",
                title = "Desktop EPUB",
                authors = listOf("Ada"),
                epubUrl = server.url("/opds/download/1/epub").toString(),
                epubBytes = epubBytes.size.toLong(),
                formats = listOf("EPUB"),
            )
            db.upsertBooks(listOf(book))
            repo.enqueueDownload(book, BookFormat.EPUB)
            var dl: DownloadEntity? = null
            repeat(50) {
                dl = db.getDownload(book.id)
                if (dl?.state == DownloadEntity.READY || dl?.state == DownloadEntity.FAILED) return@repeat
                kotlinx.coroutines.delay(50)
            }
            assertEquals("Expected READY download, got $dl", DownloadEntity.READY, dl?.state)
            val savedFile = File(requireNotNull(dl?.path))
            assertTrue(savedFile.isFile && savedFile.extension.equals("epub", ignoreCase = true))
            app.dandelion.reader.epub.EpubBook.open(savedFile).use { opened ->
                assertEquals("Desktop EPUB", opened.title)
                assertTrue(opened.section(0).text.text.contains("Foliate-style reading"))
            }
            db.close()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cursorCenteredZoomKeepsPointUnderCursorStable() {
        // Case 1: Overflowed content (1600px in 1000px viewport, scrolled to 300px), cursor at x = 700px, zoom 1.5x
        // Content point under cursor = 300 + 700 = 1000px -> after 1.5x moves to 1500px -> scroll should be 1500 - 700 = 800px
        val s1 = app.dandelion.reader.reader.computeCursorZoomScroll(
            currentScrollPx = 300,
            cursorPx = 700f,
            viewportPx = 1000f,
            oldContentPx = 1600f,
            ratio = 1.5f,
        )
        assertEquals(800, s1)

        // Case 2: Centered content (600px in 1000px viewport -> pad = 200px), cursor at x = 650px (450px inside content),
        // zoom 2.0x -> new content = 1200px (pad = 0), content point moves to 900px -> scroll should be 900 - 650 = 250px
        val s2 = app.dandelion.reader.reader.computeCursorZoomScroll(
            currentScrollPx = 0,
            cursorPx = 650f,
            viewportPx = 1000f,
            oldContentPx = 600f,
            ratio = 2.0f,
        )
        assertEquals(250, s2)

        // Case 3: Centered continuous column with asymmetric padding (startPad=68, endPad=36),
        // vp=1200, oldPage=1640 (already wider than vp -> colW=1744, center=(1744+68-36)/2=888),
        // scroll=256, cursor=300 -> contentX=556, dx=-332.
        // Zoom 1.5x -> newPage=2460, newColW=2564, newCenter=(2564+68-36)/2=1298.
        // Point moves to 1298 + (-332 * 1.5) = 800 -> targetScroll = 800 - 300 = 500.
        val s3 = app.dandelion.reader.reader.computeCenteredColumnZoomScroll(
            currentScrollPx = 256,
            cursorPx = 300f,
            viewportPx = 1200f,
            oldPagePx = 1640f,
            startPadPx = 68f,
            endPadPx = 36f,
            ratio = 1.5f,
        )
        assertEquals(500, s3)
    }

    @Test
    fun newDesktopBrowseAndReaderViewsRenderCleanlyHeadless() {
        val samplePdf = File(temp.root, "RenderPreview.pdf")
        createSamplePdf(samplePdf)
        val previewDir = System.getenv("DANDELION_UI_CHECK_DIR")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }

        // 1. Shelfmark Browse with multiple providers (Prowlarr, LibGen) & dynamic formats/indexers
        val smBook = app.dandelion.reader.network.ShelfmarkBook(
            provider = "hardcover",
            providerDisplayName = "Hardcover",
            providerId = "1",
            title = "The Left Hand of Darkness",
            authors = listOf("Ursula K. Le Guin"),
            publishYear = 1969,
            description = "A lone human emissary is sent to Winter, an alien world whose inhabitants can choose their gender.",
        )
        val smSources = listOf(
            app.dandelion.reader.network.ShelfmarkReleaseSource("prowlarr", "Prowlarr", enabled = true),
            app.dandelion.reader.network.ShelfmarkReleaseSource("libgen", "LibGen", enabled = true),
            app.dandelion.reader.network.ShelfmarkReleaseSource("direct_download", "Direct Download", enabled = true),
        )
        val smReleases = listOf(
            app.dandelion.reader.network.ShelfmarkRelease("prowlarr", "r1", "The Left Hand of Darkness (50th Anniv) [PDF]", format = "pdf", displayFormat = "PDF", size = "12.4 MB", sizeBytes = 12_400_000, indexer = "MyAnonamouse", seeders = 34, freeleech = true),
            app.dandelion.reader.network.ShelfmarkRelease("prowlarr", "r2", "The Left Hand of Darkness [EPUB]", format = "epub", displayFormat = "EPUB", size = "1.8 MB", sizeBytes = 1_800_000, indexer = "Z-Library", seeders = 19),
            app.dandelion.reader.network.ShelfmarkRelease("prowlarr", "r3", "The Left Hand of Darkness [AZW3]", format = "azw3", displayFormat = "AZW3", size = "2.2 MB", sizeBytes = 2_200_000, indexer = "MyAnonamouse", seeders = 7),
        )
        renderHeadlessCheck(1440, 900, previewDir?.let { File(it, "check-shelfmark.png") }) {
            app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                app.dandelion.reader.ui.DesktopShelfmarkWorkspace(
                    connected = true,
                    libraryBooks = emptyList(),
                    librarySyncing = false,
                    config = app.dandelion.reader.network.ShelfmarkConfig(defaultReleaseSource = "prowlarr"),
                    status = app.dandelion.reader.network.ShelfmarkStatusSnapshot(),
                    statusError = null,
                    sources = smSources,
                    searchUi = app.dandelion.reader.ui.DesktopShelfmarkSearchUi(
                        query = "Left Hand",
                        books = listOf(smBook),
                        totalFound = 1,
                        hasSearched = true,
                    ),
                    releasesUi = app.dandelion.reader.ui.DesktopShelfmarkReleasesUi(
                        book = smBook,
                        selectedSource = "prowlarr",
                        releases = smReleases,
                    ),
                    activityPanelOpen = false,
                    recentQueries = emptyList(),
                    query = "Left Hand",
                    preferences = DesktopAppPreferences(),
                    onUpdatePreferences = {},
                    onQueryChange = {},
                    onSearch = {},
                    onClearSearch = {},
                    onSelectSort = {},
                    onLoadMore = {},
                    onRemoveRecentQuery = {},
                    onClearRecentQueries = {},
                    onSelectBook = {},
                    onCloseReleases = {},
                    onSelectReleaseSource = {},
                    onReloadReleases = {},
                    onExpandReleaseSearch = {},
                    onFormatFilterChange = {},
                    onIndexerFilterChange = {},
                    onReleaseSortChange = {},
                    onQueueRelease = { _, _ -> },
                    onOpenActivityPanel = {},
                    onCloseActivityPanel = {},
                    onRefreshStatus = {},
                    onCancelDownload = {},
                    onRetryDownload = {},
                    onDismissActivity = {},
                    onClearFinishedActivity = {},
                    onTryAnotherRelease = {},
                    onRefreshLibrary = {},
                    onOpenInLibrary = {},
                    onOpenServers = {},
                )
            }
        }

        // 2. Manga Browse Global Search results grouped by source (Android-style)
        val src1 = app.dandelion.reader.network.RemoteMangaSource(id = "s1", name = "MangaDex", displayName = "MangaDex", lang = "en", iconUrl = null, supportsLatest = true)
        val src2 = app.dandelion.reader.network.RemoteMangaSource(id = "s2", name = "Asura Scans", displayName = "Asura Scans", lang = "en", iconUrl = null, supportsLatest = true)
        val gsResults = listOf(
            app.dandelion.reader.ui.DesktopGlobalSearchSourceResult(
                source = src1,
                items = listOf(
                    app.dandelion.reader.network.RemoteMangaSeries(1, "Witch Hat Atelier", "Kamome Shirahama", "", "", "ONGOING", emptyList(), "s1", "MangaDex", null, true, 0, 0, 80, 0, 0, emptyList()),
                    app.dandelion.reader.network.RemoteMangaSeries(2, "Witch Watch", "Kenta Shinohara", "", "", "ONGOING", emptyList(), "s1", "MangaDex", null, false, 0, 0, 150, 0, 0, emptyList()),
                ),
            ),
            app.dandelion.reader.ui.DesktopGlobalSearchSourceResult(
                source = src2,
                items = listOf(
                    app.dandelion.reader.network.RemoteMangaSeries(3, "The Witch's Servant", "Author", "", "", "ONGOING", emptyList(), "s2", "Asura Scans", null, false, 0, 0, 42, 0, 0, emptyList()),
                ),
            ),
        )
        renderHeadlessCheck(1440, 900, previewDir?.let { File(it, "check-manga-global.png") }) {
            app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.fillMaxSize()) {
                    app.dandelion.reader.ui.ConfigurableLeftColumn(
                        preferences = DesktopAppPreferences(appMode = AppMode.MANGA, leftSidebarWidthDp = 260),
                        destination = app.dandelion.reader.ui.DesktopDestination.MANGA_BROWSE,
                        badges = app.dandelion.reader.ui.LeftColumnBadges(mangaTotal = 12),
                        activeServerLabel = "Home Suwayomi",
                        onSwitchMode = {},
                        onSelectDestination = {},
                        onTriggerAction = {},
                        onToggleCollapsed = {},
                        onOpenCustomizer = {},
                        onResetPanelSizes = {},
                    )
                    app.dandelion.reader.ui.DesktopMangaWorkspace(
                        destination = app.dandelion.reader.ui.DesktopDestination.MANGA_BROWSE,
                        connected = true,
                        categories = emptyList(),
                        library = emptyList(),
                        updates = emptyList(),
                        filter = MangaLibraryFilter(),
                        preferences = DesktopAppPreferences(appMode = AppMode.MANGA),
                        syncing = false,
                        syncError = null,
                        selectedSeriesId = null,
                        selectedSeries = null,
                        selectedChapters = emptyList(),
                        sources = listOf(src1, src2),
                        extensions = emptyList(),
                        globalSearchQuery = "Witch",
                        globalSearchActive = true,
                        globalSearchResults = gsResults,
                        sourceBrowse = null,
                        showFilterInspector = false,
                        downloadsDirLabel = "/tmp",
                        onFilterChange = {},
                        onUpdatePreferences = {},
                        onSelectSeries = {},
                        onCloseFilterInspector = {},
                        onOpenChapter = { _, _, _ -> },
                        onDownloadChapter = { _, _ -> },
                        onMarkChapterRead = { _, _ -> },
                        onToggleChapterBookmark = {},
                        onSetSeriesReaderMode = { _, _ -> },
                        onRefreshSeriesChapters = {},
                        onToggleSeriesInLibrary = {},
                        onRunGlobalSearch = {},
                        onClearGlobalSearch = {},
                        onOpenSource = { _, _ -> },
                        onCloseSource = {},
                        onSwitchSourceMode = { _, _ -> },
                        onLoadMoreSourcePage = {},
                        onTogglePinSource = {},
                        onOpenRemoteSeries = {},
                        onExtensionAction = { _, _, _, _ -> },
                        onOpenServers = {},
                    )
                }
            }
        }

        // 3. Manga Browse Sources (underline tabs, inline Global search, kept language chips)
        val srcEs = app.dandelion.reader.network.RemoteMangaSource(id = "s3", name = "Lectortmo", displayName = "Lectortmo", lang = "es", iconUrl = null, supportsLatest = true)
        val srcMulti = app.dandelion.reader.network.RemoteMangaSource(id = "s4", name = "Comick", displayName = "Comick", lang = "all", iconUrl = null, supportsLatest = true)
        val exts = listOf(
            app.dandelion.reader.network.RemoteMangaExtension("eu.kanade.tachiyomi.extension.en.mangadex", "MangaDex", "en", "1.4.220", isInstalled = true, hasUpdate = true),
            app.dandelion.reader.network.RemoteMangaExtension("eu.kanade.tachiyomi.extension.es.lectortmo", "Lectortmo", "es", "1.4.12", isInstalled = true),
            app.dandelion.reader.network.RemoteMangaExtension("eu.kanade.tachiyomi.extension.all.comick", "Comick", "all", "1.4.8", isInstalled = false),
        )
        renderHeadlessCheck(1440, 900, previewDir?.let { File(it, "check-manga-browse-sources.png") }) {
            app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.fillMaxSize()) {
                    app.dandelion.reader.ui.ConfigurableLeftColumn(
                        preferences = DesktopAppPreferences(appMode = AppMode.MANGA, leftSidebarWidthDp = 260),
                        destination = app.dandelion.reader.ui.DesktopDestination.MANGA_BROWSE,
                        badges = app.dandelion.reader.ui.LeftColumnBadges(mangaTotal = 12),
                        activeServerLabel = "Home Suwayomi",
                        onSwitchMode = {},
                        onSelectDestination = {},
                        onTriggerAction = {},
                        onToggleCollapsed = {},
                        onOpenCustomizer = {},
                        onResetPanelSizes = {},
                    )
                    app.dandelion.reader.ui.DesktopMangaWorkspace(
                        destination = app.dandelion.reader.ui.DesktopDestination.MANGA_BROWSE,
                        connected = true,
                        categories = emptyList(),
                        library = emptyList(),
                        updates = emptyList(),
                        filter = MangaLibraryFilter(),
                        preferences = DesktopAppPreferences(appMode = AppMode.MANGA, mangaPinnedSources = setOf("s1")),
                        syncing = false,
                        syncError = null,
                        selectedSeriesId = null,
                        selectedSeries = null,
                        selectedChapters = emptyList(),
                        sources = listOf(src1, src2, srcEs, srcMulti),
                        extensions = exts,
                        globalSearchQuery = "",
                        globalSearchActive = false,
                        globalSearchResults = emptyList(),
                        sourceBrowse = null,
                        showFilterInspector = false,
                        downloadsDirLabel = "/tmp",
                        onFilterChange = {},
                        onUpdatePreferences = {},
                        onSelectSeries = {},
                        onCloseFilterInspector = {},
                        onOpenChapter = { _, _, _ -> },
                        onDownloadChapter = { _, _ -> },
                        onMarkChapterRead = { _, _ -> },
                        onToggleChapterBookmark = {},
                        onSetSeriesReaderMode = { _, _ -> },
                        onRefreshSeriesChapters = {},
                        onToggleSeriesInLibrary = {},
                        onRunGlobalSearch = {},
                        onClearGlobalSearch = {},
                        onOpenSource = { _, _ -> },
                        onCloseSource = {},
                        onSwitchSourceMode = { _, _ -> },
                        onLoadMoreSourcePage = {},
                        onTogglePinSource = {},
                        onOpenRemoteSeries = {},
                        onExtensionAction = { _, _, _, _ -> },
                        onOpenServers = {},
                    )
                }
            }
        }

        // 4. Manga Downloaded + Suwayomi Server Queue Inspector (replaces standalone pill card!)
        val dlSeries = MangaSeriesEntity(
            id = "suw:101", serverId = "suw", remoteId = 101, title = "Witch Hat Atelier",
            author = "Kamome Shirahama", status = "ONGOING", sourceName = "MangaDex",
            inLibrary = true, unreadCount = 6, downloadedCount = 3, totalChapters = 82,
        )
        val queueStatus = app.dandelion.reader.network.SuwayomiServerDownloadStatus(
            state = "STARTED",
            queue = listOf(
                app.dandelion.reader.network.SuwayomiServerDownloadItem(80, 101, "Witch Hat Atelier", "Chapter 80 — Silverwood", "DOWNLOADING", 0.62f),
                app.dandelion.reader.network.SuwayomiServerDownloadItem(81, 101, "Witch Hat Atelier", "Chapter 81 — Starlight", "QUEUED", 0f),
            ),
        )
        renderHeadlessCheck(1440, 900, previewDir?.let { File(it, "check-manga-downloaded-queue.png") }) {
            app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.fillMaxSize()) {
                    app.dandelion.reader.ui.ConfigurableLeftColumn(
                        preferences = DesktopAppPreferences(appMode = AppMode.MANGA, leftSidebarWidthDp = 260),
                        destination = app.dandelion.reader.ui.DesktopDestination.MANGA_DOWNLOADED,
                        badges = app.dandelion.reader.ui.LeftColumnBadges(mangaTotal = 12, mangaDownloaded = 1),
                        activeServerLabel = "Home Suwayomi",
                        onSwitchMode = {},
                        onSelectDestination = {},
                        onTriggerAction = {},
                        onToggleCollapsed = {},
                        onOpenCustomizer = {},
                        onResetPanelSizes = {},
                    )
                    app.dandelion.reader.ui.DesktopMangaWorkspace(
                        destination = app.dandelion.reader.ui.DesktopDestination.MANGA_DOWNLOADED,
                        connected = true,
                        localMode = false,
                        categories = emptyList(),
                        library = listOf(MangaSeriesWithCategories(dlSeries, emptySet())),
                        updates = emptyList(),
                        filter = MangaLibraryFilter(),
                        preferences = DesktopAppPreferences(appMode = AppMode.MANGA, mangaLocalMode = false),
                        syncing = false,
                        syncError = null,
                        selectedSeriesId = null,
                        selectedSeries = null,
                        selectedChapters = emptyList(),
                        sources = emptyList(),
                        extensions = emptyList(),
                        globalSearchQuery = "",
                        globalSearchActive = false,
                        globalSearchResults = emptyList(),
                        sourceBrowse = null,
                        showFilterInspector = false,
                        downloadsDirLabel = "/home/user/Documents/DandelionReader/Manga",
                        onFilterChange = {},
                        onUpdatePreferences = {},
                        onSelectSeries = {},
                        onCloseFilterInspector = {},
                        onOpenChapter = { _, _, _ -> },
                        onDownloadChapter = { _, _ -> },
                        onMarkChapterRead = { _, _ -> },
                        onToggleChapterBookmark = {},
                        onSetSeriesReaderMode = { _, _ -> },
                        onRefreshSeriesChapters = {},
                        onToggleSeriesInLibrary = {},
                        onRunGlobalSearch = {},
                        onClearGlobalSearch = {},
                        onOpenSource = { _, _ -> },
                        onCloseSource = {},
                        onSwitchSourceMode = { _, _ -> },
                        onLoadMoreSourcePage = {},
                        onTogglePinSource = {},
                        onOpenRemoteSeries = {},
                        onExtensionAction = { _, _, _, _ -> },
                        onOpenServers = {},
                        serverDownloadStatus = queueStatus,
                        serverQueuePanelOpen = true,
                        onToggleServerQueuePanel = {},
                        onRefreshServerQueue = {},
                        onControlServerQueue = {},
                        onDequeueServerChapter = {},
                    )
                }
            }
        }

        // 5. Servers View (underline tabs)
        renderHeadlessCheck(1440, 900, previewDir?.let { File(it, "check-servers.png") }) {
            app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.fillMaxSize()) {
                    app.dandelion.reader.ui.ConfigurableLeftColumn(
                        preferences = DesktopAppPreferences(appMode = AppMode.BOOKS, leftSidebarWidthDp = 260),
                        destination = app.dandelion.reader.ui.DesktopDestination.SERVERS,
                        badges = app.dandelion.reader.ui.LeftColumnBadges(),
                        activeServerLabel = "Home Calibre",
                        onSwitchMode = {},
                        onSelectDestination = {},
                        onTriggerAction = {},
                        onToggleCollapsed = {},
                        onOpenCustomizer = {},
                        onResetPanelSizes = {},
                    )
                    app.dandelion.reader.ui.DesktopServersView(
                        initialTab = "Calibre-Web",
                        calibreServers = listOf(Connection("https://library.dandelion.home/opds", "reader", "demo", false, name = "Home Calibre")),
                        activeCalibre = Connection("https://library.dandelion.home/opds", "reader", "demo", false, name = "Home Calibre"),
                        shelfmarkConnection = app.dandelion.reader.network.ShelfmarkConnection("https://shelfmark.dandelion.home", "key", false, "Home Shelfmark"),
                        suwayomiServers = listOf(app.dandelion.reader.network.SuwayomiConnection("http://192.168.1.40:4567", app.dandelion.reader.network.SuwayomiAuthMode.NONE, allowHttp = true, id = "suw", name = "Home Suwayomi")),
                        activeSuwayomi = app.dandelion.reader.network.SuwayomiConnection("http://192.168.1.40:4567", app.dandelion.reader.network.SuwayomiAuthMode.NONE, allowHttp = true, id = "suw", name = "Home Suwayomi"),
                        onSaveCalibre = { _, _, _, _, _ -> Result.success(Unit) },
                        onSelectCalibre = {},
                        onRemoveCalibre = {},
                        onSaveShelfmark = { _, _, _, _ -> Result.success(Unit) },
                        onClearShelfmark = {},
                        onSaveSuwayomi = { _, _, _, _, _, _, _ -> Result.success(Unit) },
                        onSelectSuwayomi = {},
                        onRemoveSuwayomi = {},
                    )
                }
            }
        }

        // 6. PDF Reader with pill-free Display settings & sleek fixed-width progress bar (no arrows)
        val bookEntity = BookEntity(
            id = "render-check",
            libraryKey = LOCAL_LIBRARY_KEY,
            remoteId = "render-check",
            title = "A Very Long Chapter And Document Title That Should Never Push Or Shrink The Reading Progress Bar",
            authors = listOf("Émilie Laurent"),
        )
        renderHeadlessCheck(1440, 900, previewDir?.let { File(it, "check-pdf-reader.png") }, warmupFrames = 6) {
            app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                app.dandelion.reader.reader.DesktopPdfReader(
                    book = bookEntity,
                    pdfFile = samplePdf,
                    initialProgress = ReadingProgress("render-check", page = 1, pageCount = 4, mode = ReadingMode.DOUBLE_PAGE),
                    preferences = DesktopAppPreferences(
                        mode = ReadingMode.DOUBLE_PAGE,
                        pageTheme = PageTheme.SEPIA,
                        readerProgressBarPosition = ReaderProgressBarPosition.BOTTOM,
                    ),
                    db = null,
                    onUpdatePreferences = {},
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = app.dandelion.reader.reader.ReaderLeftTab.DISPLAY,
                    initialLeftPanelOpen = true,
                )
            }
        }
    }

    @Test
    fun zoomPresetCycleAndFitZoomComputation() {
        // 3-way cycle: 100% -> Fit Width -> Fit Height -> 100%
        assertEquals(
            app.dandelion.reader.reader.ReaderZoomPreset.FIT_WIDTH,
            app.dandelion.reader.reader.nextZoomPreset(app.dandelion.reader.reader.ReaderZoomPreset.ACTUAL_100),
        )
        assertEquals(
            app.dandelion.reader.reader.ReaderZoomPreset.FIT_HEIGHT,
            app.dandelion.reader.reader.nextZoomPreset(app.dandelion.reader.reader.ReaderZoomPreset.FIT_WIDTH),
        )
        assertEquals(
            app.dandelion.reader.reader.ReaderZoomPreset.ACTUAL_100,
            app.dandelion.reader.reader.nextZoomPreset(app.dandelion.reader.reader.ReaderZoomPreset.FIT_HEIGHT),
        )
        // Custom zoom returns to 100%
        assertEquals(
            app.dandelion.reader.reader.ReaderZoomPreset.ACTUAL_100,
            app.dandelion.reader.reader.nextZoomPreset(app.dandelion.reader.reader.ReaderZoomPreset.CUSTOM),
        )

        // Single portrait page (567x802 base) in 1384x900 canvas
        val fitW = app.dandelion.reader.reader.computeFitZoom(
            preset = app.dandelion.reader.reader.ReaderZoomPreset.FIT_WIDTH,
            viewportW = 1384f,
            viewportH = 900f,
            baseContentW = 567f,
            baseContentH = 802f,
        )
        assertEquals(1382f, 567f * fitW, 1.5f)

        val fitH = app.dandelion.reader.reader.computeFitZoom(
            preset = app.dandelion.reader.reader.ReaderZoomPreset.FIT_HEIGHT,
            viewportW = 1384f,
            viewportH = 900f,
            baseContentW = 567f,
            baseContentH = 802f,
        )
        assertEquals(898f, 802f * fitH, 1.5f)

        // Double-page spread with 10dp fixed gap (509+509=1018 baseW, 720 baseH) in 1092x900 canvas
        val spreadFitW = app.dandelion.reader.reader.computeFitZoom(
            preset = app.dandelion.reader.reader.ReaderZoomPreset.FIT_WIDTH,
            viewportW = 1092f,
            viewportH = 900f,
            baseContentW = 1018f,
            baseContentH = 720f,
            fixedGapW = 10f,
        )
        assertEquals(1090f, 1018f * spreadFitW + 10f, 1.5f)
    }

    @Test
    fun desktopCustomTtfFontLoadsAndParsesRealSystemFont() {
        val candidates = listOf(
            File("/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf"),
            File("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"),
        )
        val systemTtf = candidates.firstOrNull { it.isFile } ?: return
        val fontsDir = File(temp.root, "desktop-fonts")
        val entry = app.dandelion.reader.epub.EpubCustomFonts.importFontFile(
            sourceFile = systemTtf,
            fontsDir = fontsDir,
            validator = app.dandelion.reader.reader.DesktopCustomFontLoader::validate,
        ).getOrThrow()
        assertTrue("Expected non-blank parsed font name", entry.displayName.isNotBlank())
        assertTrue("Expected DejaVu display name, got ${entry.displayName}", entry.displayName.contains("DejaVu", ignoreCase = true))
        val family = app.dandelion.reader.reader.DesktopCustomFontLoader.load(entry.file)
        assertNotNull("Expected DesktopCustomFontLoader to load real TTF", family)
    }

    private fun renderHeadlessCheck(
        width: Int,
        height: Int,
        outFile: File? = null,
        warmupFrames: Int = 3,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ) {
        val scene = androidx.compose.ui.ImageComposeScene(width = width, height = height, density = androidx.compose.ui.unit.Density(1f), content = content)
        try {
            var nano = 0L
            runBlocking {
                repeat(warmupFrames) {
                    scene.render(nano)
                    nano += 16_666_666L
                    kotlinx.coroutines.delay(40L)
                }
            }
            val img = scene.render(nano)
            val bytes = img.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.bytes
            assertNotNull(bytes)
            assertTrue(bytes!!.size > 2048)
            outFile?.writeBytes(bytes)
        } finally {
            scene.close()
        }
    }

    private fun createSamplePdf(file: File) {
        PDDocument().use { doc ->
            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline
            doc.documentInformation.title = "Field Notes"
            doc.documentInformation.author = "Émilie Laurent"
            val font = PDType1Font(Standard14Fonts.FontName.TIMES_ROMAN)

            val pages = List(4) { idx ->
                val p = PDPage(PDRectangle.A5)
                doc.addPage(p)
                PDPageContentStream(doc, p).use { cs ->
                    cs.beginText()
                    cs.setFont(font, 16f)
                    cs.newLineAtOffset(48f, 520f)
                    cs.showText("Chapter ${idx + 1}")
                    cs.setFont(font, 11f)
                    cs.newLineAtOffset(0f, -26f)
                    cs.showText("A dandelion seed travels lightly, carried by the morning air.")
                    cs.endText()
                }
                p
            }

            fun addToc(title: String, page: PDPage) {
                val item = PDOutlineItem().apply {
                    this.title = title
                    destination = PDPageFitDestination().apply { this.page = page }
                }
                outline.addLast(item)
            }
            addToc("Chapter 1: Quiet Beginnings", pages[0])
            addToc("Chapter 3: Meadow Atlas", pages[2])
            doc.save(file)
        }
    }

    @Test
    fun desktopHighlightsPersistRecolorDeleteAndMergeLines() {
        val dbFile = File(temp.root, "highlights.db")
        val db = DesktopDatabase(dbFile)
        val merged = app.dandelion.reader.reader.mergeHighlightLineRects(
            listOf(
                NormalizedRect(0.10f, 0.20f, 0.22f, 0.23f),
                NormalizedRect(0.24f, 0.20f, 0.42f, 0.23f),
                NormalizedRect(0.10f, 0.26f, 0.35f, 0.29f),
            ),
        )
        assertEquals("Words on the same line should merge into one band", 2, merged.size)
        assertEquals(0.10f, merged[0].left, 0.001f)
        assertEquals(0.42f, merged[0].right, 0.001f)

        val entity = PdfHighlightEntity(
            id = "h1",
            bookId = "book:notes",
            page = 1,
            colorArgb = PdfHighlightColors.PRESETS[1].argb,
            text = "Key result from column one",
            comment = "Cross-check theorem 2 proof",
            rectsJson = PdfHighlightCodec.encodeRects(merged),
            createdAt = 12345L,
        )
        db.putHighlight(entity)
        db.updateHighlightColor("h1", PdfHighlightColors.PRESETS[4].argb)
        db.close()

        val reopened = DesktopDatabase(dbFile)
        try {
            val loaded = reopened.queryHighlights("book:notes")
            assertEquals(1, loaded.size)
            assertEquals(PdfHighlightColors.PRESETS[4].argb, loaded[0].colorArgb)
            assertEquals("Key result from column one", loaded[0].text)
            assertEquals("Cross-check theorem 2 proof", loaded[0].comment)
            assertEquals(2, PdfHighlightCodec.decodeRects(loaded[0].rectsJson).size)

            reopened.updateHighlightComment("h1", "Verified with lemma 3")
            assertEquals("Verified with lemma 3", reopened.queryHighlights("book:notes").single().comment)

            reopened.deleteHighlight("h1")
            assertTrue(reopened.queryHighlights("book:notes").isEmpty())
        } finally {
            reopened.close()
        }

        // Verify legacy Desktop SQLite schema without `comment` column migrates seamlessly
        val legacyDbFile = File(temp.root, "legacy_highlights.db")
        java.sql.DriverManager.getConnection("jdbc:sqlite:${legacyDbFile.absolutePath}").use { rawConn ->
            rawConn.createStatement().use { st ->
                st.execute(
                    """
                    CREATE TABLE pdf_highlights (
                        id TEXT PRIMARY KEY NOT NULL,
                        bookId TEXT NOT NULL,
                        page INTEGER NOT NULL,
                        colorArgb INTEGER NOT NULL,
                        text TEXT NOT NULL DEFAULT '',
                        rectsJson TEXT NOT NULL,
                        createdAt INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
                st.execute("INSERT INTO pdf_highlights VALUES ('leg-1', 'b:1', 0, -3407872, 'Old note', '[[0.1,0.2,0.5,0.25]]', 100)")
            }
        }
        val migratedDb = DesktopDatabase(legacyDbFile)
        try {
            val rows = migratedDb.queryHighlights("b:1")
            assertEquals(1, rows.size)
            assertEquals("Old note", rows[0].text)
            assertEquals("", rows[0].comment)
            migratedDb.updateHighlightComment("leg-1", "Migrated note")
            assertEquals("Migrated note", migratedDb.queryHighlights("b:1").single().comment)
        } finally {
            migratedDb.close()
        }

        // Highlighter color & legacy BOOK_RTL reading mode migration in DesktopPreferences
        val prefsFile = File(temp.root, "hl_prefs.json")
        prefsFile.writeText("""{"mode":"BOOK_RTL","pdfHighlightColor":${PdfHighlightColors.PRESETS[3].argb}}""")
        val prefs = DesktopPreferences(prefsFile)
        assertEquals(ReadingMode.BOOK, prefs.current.mode)
        assertEquals(PdfHighlightColors.PRESETS[3].argb, prefs.current.pdfHighlightColor)
        val customColor = PdfHighlightColors.hsvToArgb(285f, 0.55f, 0.95f)
        prefs.update { it.copy(pdfHighlightColor = customColor, mode = ReadingMode.PAPER) }
        val reloaded = DesktopPreferences(prefsFile).current
        assertEquals(ReadingMode.PAPER, reloaded.mode)
        assertEquals(customColor, reloaded.pdfHighlightColor)
    }

    @Test
    fun desktopPaperModeSplitsPagesIntoFourQuadrantsAndRendersCrisply() = runBlocking {
        val samplePdf = File(temp.root, "two_col_paper.pdf")
        PDDocument().use { doc ->
            doc.documentInformation.title = "Two Column Paper"
            val font = PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD)
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                // Distinct text in all 4 quadrants
                cs.beginText(); cs.setFont(font, 16f); cs.newLineAtOffset(60f, 680f); cs.showText("QUADRANT ONE LEFT TOP"); cs.endText()
                cs.beginText(); cs.setFont(font, 16f); cs.newLineAtOffset(60f, 180f); cs.showText("QUADRANT TWO LEFT BOTTOM"); cs.endText()
                cs.beginText(); cs.setFont(font, 16f); cs.newLineAtOffset(340f, 680f); cs.showText("QUADRANT THREE RIGHT TOP"); cs.endText()
                cs.beginText(); cs.setFont(font, 16f); cs.newLineAtOffset(340f, 180f); cs.showText("QUADRANT FOUR RIGHT BOTTOM"); cs.endText()
            }
            doc.save(samplePdf)
        }

        val geom = DesktopReadingGeometry(listOf(PageSize(612f, 792f), PageSize(612f, 792f)), 800f, 900f, ReadingMode.PAPER)
        assertEquals(8, geom.spreads.size)
        assertEquals(listOf(0, 1, 2, 3), geom.spreads.take(4).map { it.part })
        assertEquals(listOf(0, 0, 0, 0, 1, 1, 1, 1), geom.spreads.map { it.primaryPage })

        DesktopPdfEngine.open("paper-test", samplePdf, null).use { eng ->
            val bitmaps = (0..3).map { part ->
                eng.renderPageForDisplay(0, targetWidthPx = 640, cropEnabled = false, lcdText = true, part = part)
            }
            bitmaps.forEach { bmp ->
                assertEquals(640, bmp.width)
                assertTrue(bmp.height > 400)
            }
            // All 4 quadrants should stay cached independently without evicting each other
            assertTrue(eng.hasExactCachedBitmapForWidth(0, 640, cropEnabled = false, lcdText = true, part = 0))
            assertTrue(eng.hasExactCachedBitmapForWidth(0, 640, cropEnabled = false, lcdText = true, part = 1))
            assertTrue(eng.hasExactCachedBitmapForWidth(0, 640, cropEnabled = false, lcdText = true, part = 2))
            assertTrue(eng.hasExactCachedBitmapForWidth(0, 640, cropEnabled = false, lcdText = true, part = 3))
        }
    }

    @Test
    fun desktopLocalImportExtractsZoteroStyleTitleWithFilenameFallback() = runBlocking {
        val paths = DesktopPaths(
            appDataDir = File(temp.root, "zotero_appdata"),
            downloadsRootDir = File(temp.root, "zotero_docs/DandelionReader"),
        ).apply { ensureDirectories() }
        val db = DesktopDatabase(paths.databaseFile)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = DesktopLibraryRepository(
            paths = paths,
            db = db,
            connections = DesktopConnectionStore(DesktopSecretVault(paths.secretsDir)),
            preferences = DesktopPreferences(paths.preferencesFile),
            scope = scope,
        )
        try {
            // 1. Academic paper PDF with junk Info title ("Microsoft Word - draft.docx") -> extracts first-page title
            val paperFile = File(temp.root, "2501.12345.pdf")
            PDDocument().use { doc ->
                doc.documentInformation.title = "Microsoft Word - draft.docx"
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 19f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Efficient Four-Quadrant Paper Layouts")
                    cs.endText()
                    cs.beginText()
                    cs.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 10f)
                    cs.newLineAtOffset(72f, 650f)
                    cs.showText("Abstract: Reading multi-column manuscripts on narrow displays.")
                    cs.endText()
                }
                doc.save(paperFile)
            }
            val importedPaper = repo.importLocalPdf(paperFile).getOrThrow()
            assertEquals("Efficient Four-Quadrant Paper Layouts", importedPaper.book.title)

            // 2. PDF with no metadata and no text -> falls back cleanly to filename
            val scannedFile = File(temp.root, "Scanned_Field_Notebook.pdf")
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.LETTER))
                doc.save(scannedFile)
            }
            val importedScan = repo.importLocalPdf(scannedFile).getOrThrow()
            assertEquals("Scanned Field Notebook", importedScan.book.title)
        } finally {
            db.close()
        }
    }

    @Test
    fun desktopHighlightCommentHoverBoxAndZeroJumpSidebarAlignmentRenderCleanly() {
        val samplePdf = File(temp.root, "HoverComment.pdf")
        createSamplePdf(samplePdf)
        val db = DesktopDatabase(File(temp.root, "hover_comment.db"))
        val previewDir = System.getenv("DANDELION_UI_CHECK_DIR")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }
        try {
            val bookEntity = BookEntity(
                id = "hover-book",
                libraryKey = LOCAL_LIBRARY_KEY,
                remoteId = "hover-book",
                title = "Field Notes",
                authors = listOf("Émilie Laurent"),
            )
            db.putHighlight(
                PdfHighlightEntity(
                    id = "hl-hover-1",
                    bookId = "hover-book",
                    page = 0,
                    colorArgb = PdfHighlightColors.PRESETS[0].argb,
                    text = "A dandelion seed travels lightly, carried by the morning air.",
                    comment = "Opening motif — echoes the final paragraph of Chapter 4 on wind dispersal.",
                    rectsJson = PdfHighlightCodec.encodeRects(listOf(HighlightRect(0.11f, 0.14f, 0.85f, 0.19f))),
                    createdAt = 1000L,
                ),
            )
            renderHeadlessCheck(1440, 900, previewDir?.let { File(it, "check-highlight-hover-comment.png") }, warmupFrames = 8) {
                app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                    app.dandelion.reader.reader.DesktopPdfReader(
                        book = bookEntity,
                        pdfFile = samplePdf,
                        initialProgress = ReadingProgress("hover-book", page = 0, pageCount = 4, mode = ReadingMode.BOOK),
                        preferences = DesktopAppPreferences(mode = ReadingMode.BOOK, pageTheme = PageTheme.SEPIA),
                        db = db,
                        onUpdatePreferences = {},
                        onSaveProgress = {},
                        onRecordSession = {},
                        onToggleFullscreen = {},
                        onClose = {},
                        initialLeftPanelTab = app.dandelion.reader.reader.ReaderLeftTab.HIGHLIGHTS,
                        initialLeftPanelOpen = true,
                        initialHoveredHighlightId = "hl-hover-1",
                    )
                }
            }
            renderHeadlessCheck(1440, 900, previewDir?.let { File(it, "check-highlight-edit-comment.png") }, warmupFrames = 8) {
                app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                    app.dandelion.reader.reader.DesktopPdfReader(
                        book = bookEntity,
                        pdfFile = samplePdf,
                        initialProgress = ReadingProgress("hover-book", page = 0, pageCount = 4, mode = ReadingMode.BOOK),
                        preferences = DesktopAppPreferences(mode = ReadingMode.BOOK, pageTheme = PageTheme.ORIGINAL),
                        db = db,
                        onUpdatePreferences = {},
                        onSaveProgress = {},
                        onRecordSession = {},
                        onToggleFullscreen = {},
                        onClose = {},
                        initialLeftPanelTab = app.dandelion.reader.reader.ReaderLeftTab.HIGHLIGHTS,
                        initialLeftPanelOpen = true,
                        initialEditingCommentHighlightId = "hl-hover-1",
                    )
                }
            }

            // Pixel-exact verification that the top-left Dandelion brand icon and nav icons stay fixed
            // at the exact same (x, y) coordinates when collapsing/expanding the left sidebar!
            fun renderSidebarBitmap(collapsed: Boolean, outFile: File?): org.jetbrains.skia.Bitmap {
                val scene = androidx.compose.ui.ImageComposeScene(width = 300, height = 700, density = androidx.compose.ui.unit.Density(1f)) {
                    app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                        app.dandelion.reader.ui.ConfigurableLeftColumn(
                            preferences = DesktopAppPreferences(appMode = AppMode.BOOKS, sidebarCollapsed = collapsed, leftSidebarWidthDp = 240),
                            destination = app.dandelion.reader.ui.DesktopDestination.BOOKS_LIBRARY,
                            badges = app.dandelion.reader.ui.LeftColumnBadges(booksTotal = 8, booksReading = 2),
                            activeServerLabel = "Home Calibre",
                            onSwitchMode = {},
                            onSelectDestination = {},
                            onTriggerAction = {},
                            onToggleCollapsed = {},
                            onOpenCustomizer = {},
                            onResetPanelSizes = {},
                        )
                    }
                }
                try {
                    var nano = 0L
                    runBlocking {
                        repeat(3) {
                            scene.render(nano)
                            nano += 16_666_666L
                            kotlinx.coroutines.delay(20L)
                        }
                    }
                    val img = scene.render(nano)
                    outFile?.writeBytes(img.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes)
                    return org.jetbrains.skia.Bitmap.makeFromImage(img)
                } finally {
                    scene.close()
                }
            }

            val expandedBmp = renderSidebarBitmap(false, previewDir?.let { File(it, "check-sidebar-expanded.png") })
            val compactBmp = renderSidebarBitmap(true, previewDir?.let { File(it, "check-sidebar-compact.png") })
            try {
                // Verify Dandelion brand mark (x in 19..48, y in 18..47) has zero pixel drift
                var brandDiffs = 0
                for (y in 18 until 48) {
                    for (x in 19 until 49) {
                        if (expandedBmp.getColor(x, y) != compactBmp.getColor(x, y)) brandDiffs++
                    }
                }
                assertEquals("Top-left Dandelion icon should not jump by even 1px on sidebar toggle", 0, brandDiffs)

                // Verify first nav icon stays aligned in X (x=25..43, centered at 34dp) and shifts cleanly
                // by exactly +36px in Y due to the vertically stacked Books/Manga mode switcher in compact rail (72dp vs 36dp).
                val verticalStackDeltaY = 36
                var navIconDiffs = 0
                for (y in 146 until 164) {
                    for (x in 25 until 43) {
                        if (expandedBmp.getColor(x, y) != compactBmp.getColor(x, y + verticalStackDeltaY)) navIconDiffs++
                    }
                }
                assertEquals("Sidebar nav icon should stay aligned in X with exact +36px Y offset for stacked mode buttons", 0, navIconDiffs)
            } finally {
                expandedBmp.close()
                compactBmp.close()
            }

            // Pixel-exact verification that opening the right inspector panel in Books & Manga libraries
            // does NOT resize or misalign the remaining covers!
            val gridBooks = (1..6).map { i ->
                LibraryBook(
                    book = BookEntity(
                        id = "b:$i",
                        libraryKey = LOCAL_LIBRARY_KEY,
                        remoteId = "$i",
                        title = "Book $i",
                        authors = listOf("Author $i"),
                    ),
                    progress = null,
                    download = null,
                )
            }
            fun renderBooksGridBitmap(selectedId: String?): org.jetbrains.skia.Bitmap {
                val scene = androidx.compose.ui.ImageComposeScene(width = 1200, height = 700, density = androidx.compose.ui.unit.Density(1f)) {
                    app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                        app.dandelion.reader.ui.DesktopBooksWorkspace(
                            destination = app.dandelion.reader.ui.DesktopDestination.BOOKS_LIBRARY,
                            allBooks = gridBooks,
                            filter = app.dandelion.reader.ui.DesktopBookFilter(),
                            preferences = DesktopAppPreferences(bookGridColumns = 0),
                            syncing = false,
                            syncError = null,
                            downloadsDirLabel = "/tmp",
                            showFilterInspector = false,
                            selectedBookId = selectedId,
                            onFilterChange = {},
                            onUpdatePreferences = {},
                            onSelectBook = {},
                            onCloseFilterInspector = {},
                            onOpenBook = {},
                            onDownloadBook = { _, _ -> },
                            onSwitchFormat = { _, _ -> },
                            onCancelDownload = {},
                            onRemoveDownload = {},
                            onMarkUnread = {},
                            onImportPdf = {},
                            onUpdateLocalMetadata = { _, _, _, _, _, _, _ -> },
                        )
                    }
                }
                try {
                    var nano = 0L
                    runBlocking { repeat(3) { scene.render(nano); nano += 16_666_666L; kotlinx.coroutines.delay(15L) } }
                    return org.jetbrains.skia.Bitmap.makeFromImage(scene.render(nano))
                } finally {
                    scene.close()
                }
            }
            val booksNoPanel = renderBooksGridBitmap(null)
            val booksWithPanel = renderBooksGridBitmap("b:2")
            try {
                // Card 1 (unselected in both views) occupies x=28..200, y=96..340 — must be pixel-identical!
                var coverDiffs = 0
                for (y in 104 until 330) {
                    for (x in 34 until 194) {
                        if (booksNoPanel.getColor(x, y) != booksWithPanel.getColor(x, y)) coverDiffs++
                    }
                }
                assertEquals("Books grid covers should not resize or shift when opening the right inspector", 0, coverDiffs)
            } finally {
                booksNoPanel.close()
                booksWithPanel.close()
            }

            val gridManga = (1..6).map { i ->
                MangaSeriesWithCategories(
                    series = MangaSeriesEntity(
                        id = "m:$i",
                        serverId = "s",
                        remoteId = i,
                        title = "Series $i",
                        author = "Author $i",
                        sourceName = "MangaDex",
                        inLibrary = true,
                        unreadCount = i,
                    ),
                    categoryIds = emptySet(),
                )
            }
            fun renderMangaGridBitmap(selectedId: String?): org.jetbrains.skia.Bitmap {
                val scene = androidx.compose.ui.ImageComposeScene(width = 1200, height = 700, density = androidx.compose.ui.unit.Density(1f)) {
                    app.dandelion.reader.ui.DesktopDandelionTheme(theme = AppTheme.GREEN) {
                        app.dandelion.reader.ui.DesktopMangaWorkspace(
                            destination = app.dandelion.reader.ui.DesktopDestination.MANGA_LIBRARY,
                            connected = true,
                            categories = emptyList(),
                            library = gridManga,
                            updates = emptyList(),
                            filter = MangaLibraryFilter(),
                            preferences = DesktopAppPreferences(appMode = AppMode.MANGA, mangaGridColumns = 0),
                            syncing = false,
                            syncError = null,
                            selectedSeriesId = selectedId,
                            selectedSeries = gridManga.firstOrNull { it.series.id == selectedId }?.series,
                            selectedChapters = emptyList(),
                            sources = emptyList(),
                            extensions = emptyList(),
                            globalSearchQuery = "",
                            globalSearchActive = false,
                            globalSearchResults = emptyList(),
                            sourceBrowse = null,
                            showFilterInspector = false,
                            downloadsDirLabel = "/tmp",
                            onFilterChange = {},
                            onUpdatePreferences = {},
                            onSelectSeries = {},
                            onCloseFilterInspector = {},
                            onOpenChapter = { _, _, _ -> },
                            onDownloadChapter = { _, _ -> },
                            onMarkChapterRead = { _, _ -> },
                            onToggleChapterBookmark = {},
                            onSetSeriesReaderMode = { _, _ -> },
                            onRefreshSeriesChapters = {},
                            onToggleSeriesInLibrary = {},
                            onRunGlobalSearch = {},
                            onClearGlobalSearch = {},
                            onOpenSource = { _, _ -> },
                            onCloseSource = {},
                            onSwitchSourceMode = { _, _ -> },
                            onLoadMoreSourcePage = {},
                            onTogglePinSource = {},
                            onOpenRemoteSeries = {},
                            onExtensionAction = { _, _, _, _ -> },
                            onOpenServers = {},
                        )
                    }
                }
                try {
                    var nano = 0L
                    runBlocking { repeat(3) { scene.render(nano); nano += 16_666_666L; kotlinx.coroutines.delay(15L) } }
                    return org.jetbrains.skia.Bitmap.makeFromImage(scene.render(nano))
                } finally {
                    scene.close()
                }
            }
            val mangaNoPanel = renderMangaGridBitmap(null)
            val mangaWithPanel = renderMangaGridBitmap("m:2")
            try {
                // Card 1 (unselected in both views) must stay pixel-identical when right inspector opens!
                var mangaCoverDiffs = 0
                for (y in 160 until 380) {
                    for (x in 34 until 194) {
                        if (mangaNoPanel.getColor(x, y) != mangaWithPanel.getColor(x, y)) mangaCoverDiffs++
                    }
                }
                assertEquals("Manga grid covers should not resize or shift when opening the right inspector", 0, mangaCoverDiffs)
            } finally {
                mangaNoPanel.close()
                mangaWithPanel.close()
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun desktopLocalPaperAndEpubImportExtractsCalibreGradeMetadataAndFramedCovers() = runBlocking {
        val dir = Files.createTempDirectory("dandelion-local-meta").toFile()
        val paths = DesktopPaths(File(dir, "AppData"), File(dir, "Downloads"))
        paths.ensureDirectories()
        val db = DesktopDatabase(paths.databaseFile)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val server = MockWebServer()
        server.start()
        try {
            val prefs = DesktopPreferences(paths.preferencesFile)
            val vault = DesktopSecretVault(paths.secretsDir)
            val store = DesktopConnectionStore(vault)
            val lookup = AcademicMetadataLookup(
                arxivBaseUrl = server.url("/").toString(),
                crossrefBaseUrl = server.url("/").toString(),
            )
            val repo = DesktopLibraryRepository(paths, db, store, prefs, scope, DesktopCovers(paths, db), lookup)

            // 1. Academic paper PDF with empty PDF Info dictionary -> extracts title, authors, abstract, venue, tags, archival 2:3 cover
            val paperFile = File(dir, "sparse-routing.pdf")
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                val bold = PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD)
                val regular = PDType1Font(Standard14Fonts.FontName.HELVETICA)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(regular, 8.5f)
                    cs.newLineAtOffset(72f, 756f)
                    cs.showText("Accepted at NeurIPS 2025")
                    cs.endText()

                    cs.beginText()
                    cs.setFont(bold, 18f)
                    cs.newLineAtOffset(72f, 718f)
                    cs.showText("Adaptive Memory Trees for Long Papers")
                    cs.endText()

                    cs.beginText()
                    cs.setFont(bold, 11f)
                    cs.newLineAtOffset(72f, 686f)
                    cs.showText("Elena Vance, Marcus Chen, and Clara Lindqvist")
                    cs.endText()

                    cs.beginText()
                    cs.setFont(regular, 9.5f)
                    cs.newLineAtOffset(72f, 670f)
                    cs.showText("ETH Zurich · Laboratory for Digital Typography")
                    cs.endText()

                    cs.beginText()
                    cs.setFont(bold, 11f)
                    cs.newLineAtOffset(72f, 636f)
                    cs.showText("Abstract")
                    cs.endText()
                    cs.beginText()
                    cs.setFont(regular, 10f)
                    cs.newLineAtOffset(72f, 618f)
                    cs.showText("We introduce adaptive memory trees for navigating long technical manuscripts")
                    cs.endText()
                    cs.beginText()
                    cs.setFont(regular, 10f)
                    cs.newLineAtOffset(72f, 604f)
                    cs.showText("with bounded latency and high recall across dense mathematical citations.")
                    cs.endText()

                    cs.beginText()
                    cs.setFont(regular, 9.5f)
                    cs.newLineAtOffset(72f, 576f)
                    cs.showText("Keywords: Memory Trees, Document Retrieval, Scientific Reading")
                    cs.endText()
                }
                doc.save(paperFile)
            }

            val importedPaper = repo.importLocalPdf(paperFile).getOrThrow()
            assertEquals("Adaptive Memory Trees for Long Papers", importedPaper.book.title)
            assertEquals(listOf("Elena Vance", "Marcus Chen", "Clara Lindqvist"), importedPaper.book.authors)
            assertEquals("NeurIPS 2025", importedPaper.book.publisher)
            assertTrue(importedPaper.book.description.contains("adaptive memory trees"))
            assertTrue(importedPaper.book.tags.contains("Memory Trees"))
            assertEquals("2025", LocalBookMetadataExtractor.formatPublicationYear(importedPaper.book.publishedAt, importedPaper.book.seenAt))
            val coverPath = requireNotNull(importedPaper.book.coverPath)
            val coverImg = javax.imageio.ImageIO.read(File(coverPath))
            assertEquals(LocalCoverFraming.COVER_WIDTH, coverImg.width)
            assertEquals(LocalCoverFraming.COVER_HEIGHT, coverImg.height)
            // Corner pixel uses warm archival ivory tone instead of raw glaring #FFFFFF
            val cornerRgb = coverImg.getRGB(2, 2) and 0xFFFFFF
            assertEquals(LocalCoverFraming.PAPER_BG_ARGB and 0xFFFFFF, cornerRgb)
            // Zero outbound network calls because paper had no arXiv ID / DOI
            assertEquals(0, server.requestCount)

            // 2. Local EPUB with Calibre series, publisher, subjects, ISBN, and description
            val epubFile = File(dir, "monograph.epub")
            java.util.zip.ZipOutputStream(epubFile.outputStream()).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("mimetype"))
                zos.write("application/epub+zip".toByteArray(Charsets.US_ASCII))
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("META-INF/container.xml"))
                zos.write("""<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("OEBPS/content.opf"))
                zos.write(
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                        <dc:title>Botanical Monographs</dc:title>
                        <dc:creator>Lindqvist, Clara</dc:creator>
                        <dc:publisher>Nordic Editions</dc:publisher>
                        <dc:language>en</dc:language>
                        <dc:date>2024-03-01</dc:date>
                        <dc:identifier>urn:isbn:978-0-262-03384-8</dc:identifier>
                        <dc:subject>Botany</dc:subject>
                        <dc:subject>Field Notes</dc:subject>
                        <dc:description>Illustrated essays on northern alpine flora and seed dispersion.</dc:description>
                        <meta property="belongs-to-collection" id="c1">Nordic Flora</meta>
                        <meta refines="#c1" property="group-position">4</meta>
                      </metadata>
                      <manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest>
                      <spine><itemref idref="c1"/></spine>
                    </package>
                    """.trimIndent().toByteArray(),
                )
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("OEBPS/c1.xhtml"))
                zos.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Alpine Flora</h1><p>Quiet field sketches.</p></body></html>""".toByteArray())
                zos.closeEntry()
            }
            val importedEpub = repo.importLocalPdf(epubFile).getOrThrow()
            assertEquals("Botanical Monographs", importedEpub.book.title)
            assertEquals(listOf("Clara Lindqvist"), importedEpub.book.authors)
            assertEquals("Nordic Flora #4", importedEpub.book.series)
            assertEquals("Nordic Editions", importedEpub.book.publisher)
            assertEquals("en", importedEpub.book.language)
            assertEquals("9780262033848", importedEpub.book.isbn)
            assertEquals(listOf("Botany", "Field Notes"), importedEpub.book.tags)
            assertTrue(importedEpub.book.description.contains("northern alpine flora"))
            assertEquals("2024", LocalBookMetadataExtractor.formatPublicationYear(importedEpub.book.publishedAt, importedEpub.book.seenAt))

            // 3. Refresh local metadata re-extracts & updates
            val refreshed = repo.refreshLocalBookMetadata(importedPaper.book.id).getOrThrow()
            assertNotNull(refreshed)
            assertEquals("NeurIPS 2025", refreshed!!.book.publisher)
            assertTrue(refreshed.book.revision.startsWith("refreshed:"))
        } finally {
            server.shutdown()
            scope.cancel()
            db.close()
            dir.deleteRecursively()
        }
    }
}
