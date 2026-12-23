package app.dandelion.reader.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.dandelion.reader.data.*
import app.dandelion.reader.network.Connection
import app.dandelion.reader.network.ShelfmarkConnection
import app.dandelion.reader.network.SuwayomiAuthMode
import app.dandelion.reader.network.SuwayomiConnection
import app.dandelion.reader.reader.DesktopPdfReader
import app.dandelion.reader.reader.ReaderLeftTab
import app.dandelion.reader.ui.DesktopDestination
import app.dandelion.reader.ui.DesktopDandelionTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

/**
 * Renders genuine high-resolution headless Compose Desktop UI screenshots using Skiko's ImageComposeScene
 * so the desktop UI can be visually verified directly without an X11 display server.
 */
fun main(args: Array<String>) {
    val outDir = File(args.firstOrNull() ?: "docs/screenshots/desktop").apply { mkdirs() }
    val sandbox = Files.createTempDirectory("dandelion-desktop-shots").toFile()
    val paths = DesktopPaths(
        appDataDir = File(sandbox, "AppData"),
        downloadsRootDir = File(sandbox, "Documents/DandelionReader"),
    )
    val container = DesktopAppContainer(paths)
    try {
        val samplePdf = File(paths.booksDownloadDir, "Field Notes.pdf")
        generateShowcasePdf(samplePdf)
        seedShowcaseData(container, samplePdf)

        // 1. Books Library with Expanded Configurable Left Column + Book Detail Inspector
        renderPng(File(outDir, "01-books-library.png"), width = 1440, height = 900) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.BOOKS_LIBRARY,
                initialSelectedBookId = "book:field-notes",
            )
        }

        // 2. Left Column Customizer Dialog over Books Library
        renderPng(File(outDir, "02-left-column-customizer.png"), width = 1440, height = 900) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.BOOKS_LIBRARY,
                initialShowLeftCustomizer = true,
            )
        }

        // 3. Desktop PDF Reader — Double Page Spread + Sepia Theme + Docked Left TOC Panel
        val fieldBook = requireNotNull(container.db.getLibraryBook("book:field-notes"))
        container.preferences.update { it.copy(mode = ReadingMode.DOUBLE_PAGE, pageTheme = PageTheme.SEPIA, readerMiniHud = true) }
        renderPng(File(outDir, "03-pdf-reader-double-page.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 350L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = fieldBook.book,
                    pdfFile = samplePdf,
                    initialProgress = ReadingProgress("book:field-notes", page = 0, pageCount = 6, mode = ReadingMode.DOUBLE_PAGE),
                    preferences = container.preferences.current,
                    db = container.db,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = ReaderLeftTab.TOC,
                    initialLeftPanelOpen = true,
                )
            }
        }

        // 4. Manga Mode — Shelves, Unread Badges, and Series Detail Inspector
        container.preferences.update { it.copy(appMode = AppMode.MANGA, sidebarCollapsed = false) }
        renderPng(File(outDir, "04-manga-library.png"), width = 1440, height = 900) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.MANGA_LIBRARY,
                initialSelectedSeriesId = "suw:101",
            )
        }

        // 5. Reading Stats & History with Left Column Collapsed to Icon Rail (68dp)
        container.preferences.update { it.copy(appMode = AppMode.BOOKS, sidebarCollapsed = true) }
        renderPng(File(outDir, "05-stats-compact-rail.png"), width = 1440, height = 900) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.STATS,
            )
        }

        // 6. Settings View (Ocean Dark theme) showing Downloads folder under Documents\DandelionReader & 6 Themes
        container.preferences.update { it.copy(appMode = AppMode.BOOKS, sidebarCollapsed = false, appTheme = AppTheme.OCEAN_DARK) }
        renderPng(File(outDir, "06-settings-ocean-theme.png"), width = 1440, height = 900) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.SETTINGS,
            )
        }

        println("Rendered 6 desktop screenshots into ${outDir.absolutePath}")
    } finally {
        container.close()
        sandbox.deleteRecursively()
    }
}

private fun renderPng(
    target: File,
    width: Int,
    height: Int,
    warmupFrames: Int = 5,
    waitMs: Long = 120L,
    content: @androidx.compose.runtime.Composable () -> Unit,
) {
    val scene = ImageComposeScene(width = width, height = height, density = Density(1f), content = content)
    try {
        var nano = 0L
        runBlocking {
            repeat(warmupFrames) {
                scene.render(nano)
                nano += 16_666_666L
                delay(waitMs / warmupFrames.coerceAtLeast(1))
            }
        }
        val image = scene.render(nano)
        val encoded = image.encodeToData(EncodedImageFormat.PNG) ?: error("Failed to encode PNG")
        target.writeBytes(encoded.bytes)
    } finally {
        scene.close()
    }
}

private fun seedShowcaseData(container: DesktopAppContainer, samplePdf: File) {
    val now = System.currentTimeMillis()
    val calConn = Connection("https://library.dandelion.home/opds", "reader", "demo", false, name = "Home Calibre")
    container.calibreStore.save(calConn, makeActive = true)
    container.shelfmarkStore.save(ShelfmarkConnection("https://shelfmark.dandelion.home", "demo-key", false, "Home Shelfmark"))
    val suwConn = SuwayomiConnection("http://192.168.1.40:4567", SuwayomiAuthMode.NONE, allowHttp = true, id = "suw", name = "Home Suwayomi")
    container.suwayomiStore.save(suwConn, makeActive = true)

    val libKey = calConn.libraryKey
    val books = listOf(
        BookEntity(
            id = "book:field-notes",
            libraryKey = libKey,
            remoteId = "1",
            title = "Field Notes",
            authors = listOf("Émilie Laurent", "Martin North"),
            series = "Botanical Monographs #1",
            tags = listOf("Botany", "Essays", "Illustrated"),
            description = "Quiet field observations of meadow flora, seed dispersal, and alpine light gathered across four seasons.",
            pdfUrl = "https://library.dandelion.home/opds/download/1/pdf",
            pdfBytes = samplePdf.length(),
            seenAt = now - 10_000L,
            formats = listOf("PDF"),
        ),
        BookEntity(
            id = "book:quiet-atlas",
            libraryKey = libKey,
            remoteId = "2",
            title = "The Quiet Atlas",
            authors = listOf("Martin North"),
            series = "Cartography #2",
            tags = listOf("Maps", "Travel"),
            description = "Hand-drawn coastal charts and island pathways from the northern archipelagos.",
            pdfUrl = "https://library.dandelion.home/opds/download/2/pdf",
            pdfBytes = 18_420_000L,
            seenAt = now - 20_000L,
            formats = listOf("PDF"),
        ),
        BookEntity(
            id = "book:wild-gardens",
            libraryKey = libKey,
            remoteId = "3",
            title = "Wild Gardens",
            authors = listOf("José Wilder"),
            tags = listOf("Botany", "Architecture"),
            description = "Designing restorative winter and spring gardens with native grasses and stone.",
            pdfUrl = "https://library.dandelion.home/opds/download/3/pdf",
            pdfBytes = 9_850_000L,
            seenAt = now - 30_000L,
            formats = listOf("PDF"),
        ),
        BookEntity(
            id = "book:paper-ink",
            libraryKey = libKey,
            remoteId = "4",
            title = "Paper & Typography",
            authors = listOf("Clara Lindqvist"),
            tags = listOf("Design", "Typography"),
            description = "A practical guide to bookbinders' margins, serif proportion, and legible page geometry.",
            pdfUrl = "https://library.dandelion.home/opds/download/4/pdf",
            pdfBytes = 14_200_000L,
            seenAt = now - 40_000L,
            formats = listOf("PDF"),
        ),
        BookEntity(
            id = "book:northern-trails",
            libraryKey = libKey,
            remoteId = "5",
            title = "Northern Trails",
            authors = listOf("Soren Lind"),
            series = "Field Guides #4",
            tags = listOf("Nature", "Hiking"),
            pdfUrl = "https://library.dandelion.home/opds/download/5/pdf",
            pdfBytes = 7_110_000L,
            seenAt = now - 50_000L,
            formats = listOf("PDF"),
        ),
        BookEntity(
            id = "book:winter-almanac",
            libraryKey = libKey,
            remoteId = "6",
            title = "Winter Almanac",
            authors = listOf("Hana Sato"),
            tags = listOf("Essays", "Seasons"),
            pdfUrl = "https://library.dandelion.home/opds/download/6/pdf",
            pdfBytes = 5_340_000L,
            seenAt = now - 60_000L,
            formats = listOf("PDF"),
        ),
    )
    container.db.upsertBooks(books)
    container.db.putDownload(DownloadEntity("book:field-notes", DownloadEntity.READY, samplePdf.length(), samplePdf.length(), samplePdf.absolutePath))
    container.db.putDownload(DownloadEntity("book:wild-gardens", DownloadEntity.READY, 9_850_000L, 9_850_000L, File(container.paths.booksDownloadDir, "Wild Gardens.pdf").absolutePath))
    container.db.saveProgress(ReadingProgress("book:field-notes", page = 9, pageCount = 24, mode = ReadingMode.DOUBLE_PAGE, started = true, finished = false, lastRead = now - 120_000L))
    container.db.saveProgress(ReadingProgress("book:paper-ink", page = 48, pageCount = 180, mode = ReadingMode.CONTINUOUS, started = true, finished = false, lastRead = now - 3_600_000L))
    container.db.putBookmark(PdfBookmarkEntity("book:field-notes", 2, "Chapter 3 · Meadow Light"))
    container.db.putBookmark(PdfBookmarkEntity("book:field-notes", 4, "Chapter 5 · Winter Seeds"))

    // Reading sessions across last 7 days for Stats screenshot
    val today = LocalDate.now()
    val dayDurations = listOf(42L, 65L, 28L, 84L, 51L, 76L, 58L)
    dayDurations.forEachIndexed { idx, mins ->
        val day = today.minusDays((6 - idx).toLong())
        val endMs = now - (6 - idx) * 86_400_000L
        container.db.recordSession(
            ReadingSessionEntity(
                bookId = if (idx % 2 == 0) "book:field-notes" else "suw:101",
                bookTitle = if (idx % 2 == 0) "Field Notes" else "Witch Hat Atelier",
                startedAt = endMs - mins * 60_000L,
                endedAt = endMs,
                durationMs = mins * 60_000L,
                pagesRead = (mins * 0.6).toInt(),
                startPage = 1,
                endPage = (mins * 0.6).toInt() + 1,
                dayKey = day.toString(),
            ),
        )
    }

    // Manga categories, series, and chapters
    container.db.replaceMangaCategories(
        "suw",
        listOf(
            MangaCategoryEntity("suw", 1, "Manga", sortOrder = 0, isDefault = true),
            MangaCategoryEntity("suw", 2, "Manhwa", sortOrder = 1),
            MangaCategoryEntity("suw", 3, "Completed", sortOrder = 2),
        ),
    )
    val mangaSeries = listOf(
        MangaSeriesEntity(
            id = "suw:101", serverId = "suw", remoteId = 101, title = "Witch Hat Atelier",
            author = "Kamome Shirahama", status = "ONGOING", sourceName = "MangaDex",
            description = "In a world where everyone takes wonders like magic spells and dragons for granted, Coco is a girl with a simple dream: she wants to be a witch.",
            inLibrary = true, unreadCount = 6, downloadedCount = 3, totalChapters = 82, lastReadAt = now - 300_000L,
        ),
        MangaSeriesEntity(
            id = "suw:102", serverId = "suw", remoteId = 102, title = "Frieren: Beyond Journey's End",
            author = "Kanehito Yamada", status = "ONGOING", sourceName = "MangaDex",
            inLibrary = true, unreadCount = 3, downloadedCount = 2, totalChapters = 134, lastReadAt = now - 900_000L,
        ),
        MangaSeriesEntity(
            id = "suw:103", serverId = "suw", remoteId = 103, title = "Solo Leveling",
            author = "Chugong", status = "COMPLETED", sourceName = "Asura Scans",
            inLibrary = true, unreadCount = 0, downloadedCount = 12, totalChapters = 200, lastReadAt = now - 5_000_000L,
        ),
        MangaSeriesEntity(
            id = "suw:104", serverId = "suw", remoteId = 104, title = "Dungeon Meshi",
            author = "Ryoko Kui", status = "COMPLETED", sourceName = "MangaDex",
            inLibrary = true, unreadCount = 14, downloadedCount = 4, totalChapters = 97, lastReadAt = now - 7_000_000L,
        ),
        MangaSeriesEntity(
            id = "suw:105", serverId = "suw", remoteId = 105, title = "Omniscient Reader",
            author = "singNsong", status = "ONGOING", sourceName = "Flame Comics",
            inLibrary = true, unreadCount = 11, downloadedCount = 0, totalChapters = 230, lastReadAt = now - 1_500_000L,
        ),
    )
    container.db.upsertMangaSeries(mangaSeries)
    container.db.replaceSeriesCategories("suw:101", listOf(1))
    container.db.replaceSeriesCategories("suw:102", listOf(1))
    container.db.replaceSeriesCategories("suw:103", listOf(2, 3))
    container.db.replaceSeriesCategories("suw:104", listOf(1, 3))
    container.db.replaceSeriesCategories("suw:105", listOf(2))

    val chapters = (76..82).map { num ->
        MangaChapterEntity(
            id = "suw:ch:$num",
            seriesId = "suw:101",
            remoteId = num,
            name = "Chapter $num — Lanterns in the Silverwood",
            chapterNumber = num.toFloat(),
            scanlator = "Atelier Scans",
            uploadDate = now - (82 - num) * 86_400_000L,
            fetchedAt = now - (82 - num) * 86_400_000L,
            pageCount = 26,
            isRead = num <= 76,
            isBookmarked = num == 79,
            localState = if (num in 77..79) MangaChapterEntity.READY else MangaChapterEntity.NONE,
            localPath = if (num in 77..79) File(container.paths.mangaDownloadDir, "Witch Hat Atelier/Chapter $num").absolutePath else null,
            sourceOrder = num,
        )
    }
    container.db.upsertMangaChapters(chapters)
}

private fun generateShowcasePdf(file: File) {
    file.parentFile?.mkdirs()
    PDDocument().use { doc ->
        val outline = PDDocumentOutline()
        doc.documentCatalog.documentOutline = outline
        doc.documentInformation.title = "Field Notes"
        doc.documentInformation.author = "Émilie Laurent"
        val serif = PDType1Font(Standard14Fonts.FontName.TIMES_ROMAN)
        val italic = PDType1Font(Standard14Fonts.FontName.TIMES_ITALIC)
        val sans = PDType1Font(Standard14Fonts.FontName.HELVETICA)

        val chapterTitles = listOf(
            "Chapter 1 · Quiet Beginnings",
            "Chapter 2 · Morning Air",
            "Chapter 3 · Meadow Light",
            "Chapter 4 · River Margins",
            "Chapter 5 · Winter Seeds",
            "Chapter 6 · Field Index",
        )
        val paragraphs = listOf(
            "A quiet place to begin.",
            "A seed travels lightly, carried by the air.",
            "Between the pages, a new landscape takes shape.",
            "Look closely. There is always something to discover.",
            "",
            "The books we keep become places we return to.",
            "On a wide desk by a northern window, two pages open",
            "side by side invite unhurried reading and calm focus.",
            "",
            "Every margin holds room for silence; every chapter",
            "marks a gentle shift in light across the valley.",
        )

        chapterTitles.forEachIndexed { idx, heading ->
            val page = PDPage(PDRectangle.A5)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                // Warm paper header
                cs.beginText()
                cs.setFont(sans, 7.5f)
                cs.newLineAtOffset(46f, 540f)
                cs.showText("DANDELION  /  FIELD NOTES")
                cs.endText()

                cs.beginText()
                cs.setFont(serif, 20f)
                cs.newLineAtOffset(46f, 496f)
                cs.showText(heading.substringBefore(" ·"))
                cs.endText()

                cs.beginText()
                cs.setFont(italic, 12f)
                cs.newLineAtOffset(46f, 474f)
                cs.showText(heading.substringAfter(" · "))
                cs.endText()

                var y = 438f
                for (line in paragraphs) {
                    if (line.isNotEmpty()) {
                        cs.beginText()
                        cs.setFont(serif, 10.5f)
                        cs.newLineAtOffset(46f, y)
                        cs.showText(line)
                        cs.endText()
                    }
                    y -= 17f
                }

                cs.beginText()
                cs.setFont(sans, 8f)
                cs.newLineAtOffset(204f, 34f)
                cs.showText("${idx + 1}")
                cs.endText()
            }

            val item = PDOutlineItem().apply {
                title = heading
                destination = PDPageFitDestination().apply { this.page = page }
            }
            outline.addLast(item)
        }
        doc.save(file)
    }
}
