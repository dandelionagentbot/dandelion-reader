package app.dandelion.reader.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.dandelion.reader.ai.OpenRouterConfig
import app.dandelion.reader.ai.OpenRouterModel
import app.dandelion.reader.ai.ReaderAiAttachment
import app.dandelion.reader.ai.ReaderAiMessage
import app.dandelion.reader.ai.ReaderAiRole
import app.dandelion.reader.ai.ReaderAiState
import app.dandelion.reader.ai.ReaderAiToolTrace
import app.dandelion.reader.data.*
import app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID
import app.dandelion.reader.network.Connection
import app.dandelion.reader.network.ShelfmarkConnection
import app.dandelion.reader.network.SuwayomiAuthMode
import app.dandelion.reader.network.SuwayomiConnection
import app.dandelion.reader.epub.EpubCustomFonts
import app.dandelion.reader.reader.DesktopCustomFontLoader
import app.dandelion.reader.reader.DesktopEpubReader
import app.dandelion.reader.reader.DesktopMangaReader
import app.dandelion.reader.reader.DesktopPdfEngine
import app.dandelion.reader.reader.DesktopPdfReader
import app.dandelion.reader.reader.MangaLeftTab
import app.dandelion.reader.reader.PdfWord
import app.dandelion.reader.reader.ReaderLeftTab
import app.dandelion.reader.reader.ReaderZoomPreset
import app.dandelion.reader.tts.ReadAloudState
import app.dandelion.reader.tts.ReadAloudStatus
import app.dandelion.reader.tts.SupertonicModelManifest
import app.dandelion.reader.tts.SupertonicVoice
import app.dandelion.reader.tts.TtsLanguageMode
import app.dandelion.reader.tts.TtsModelDownloadState
import app.dandelion.reader.ui.DesktopDestination
import app.dandelion.reader.ui.DesktopDandelionTheme
import app.dandelion.reader.ui.DesktopSettingsCategory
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
    seedLocalExtensionShowcase(paths.localMangaDir)
    val container = DesktopAppContainer(paths)
    runBlocking { container.localMangaEngine.ensureLoaded() }
    try {
        val samplePdf = File(paths.booksDownloadDir, "Field Notes.pdf")
        generateShowcasePdf(samplePdf)
        val samplePaperPdf = File(paths.booksDownloadDir, "Two Column Paper.pdf")
        generateTwoColumnPaperPdf(samplePaperPdf)
        val sampleEpub = File(paths.booksDownloadDir, "Botanical Essays.epub")
        generateShowcaseEpub(sampleEpub)
        seedShowcaseData(container, samplePdf, samplePaperPdf, sampleEpub)

        // 1. Books Library with Expanded Configurable Left Column + Book Detail Inspector (dual PDF + EPUB selector!)
        renderPng(File(outDir, "01-books-library.png"), width = 1440, height = 900, warmupFrames = 10, waitMs = 450L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.BOOKS_LIBRARY,
                initialSelectedBookId = "book:quiet-atlas",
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

        // 4. Local Manga Mode (Default) — Local Mode Badge, Shelves, Unread Badges, and Series Detail Inspector
        container.preferences.update { it.copy(appMode = AppMode.MANGA, mangaLocalMode = true, sidebarCollapsed = false) }
        renderPng(File(outDir, "04-manga-library.png"), width = 1440, height = 900) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.MANGA_LIBRARY,
                initialSelectedSeriesId = "$LOCAL_MANGA_SERVER_ID:101",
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

        // 7. Desktop PDF Reader — Crisp Native PDFium Original Theme (Single Page)
        container.preferences.update { it.copy(appTheme = AppTheme.GREEN, mode = ReadingMode.BOOK, pageTheme = PageTheme.ORIGINAL, readerMiniHud = false) }
        renderPng(File(outDir, "07-pdf-reader-pdfium-original.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 350L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = fieldBook.book,
                    pdfFile = samplePdf,
                    initialProgress = ReadingProgress("book:field-notes", page = 0, pageCount = 6, mode = ReadingMode.BOOK),
                    preferences = container.preferences.current,
                    db = container.db,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = ReaderLeftTab.TOC,
                    initialLeftPanelOpen = false,
                )
            }
        }

        // 8. Desktop EPUB Reader — Unified Rail + Foliate-style 2-Column Spread + Hierarchical TOC Sidebar
        val epubBook = requireNotNull(container.db.getLibraryBook("book:botanical-essays"))
        container.preferences.update { it.copy(appTheme = AppTheme.GREEN, mode = ReadingMode.DOUBLE_PAGE, pageTheme = PageTheme.SEPIA, readerMiniHud = false) }
        renderPng(File(outDir, "08-epub-reader-spread.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 350L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopEpubReader(
                    book = epubBook.book,
                    epubFile = sampleEpub,
                    initialProgress = ReadingProgress("book:botanical-essays", page = 0, pageCount = 3, mode = ReadingMode.DOUBLE_PAGE),
                    preferences = container.preferences.current,
                    db = container.db,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    fontsDir = paths.fontsDir,
                    initialLeftPanelTab = ReaderLeftTab.TOC,
                    initialLeftPanelOpen = true,
                )
            }
        }

        // 9. Desktop EPUB Reader — Display Settings with Custom .ttf Font Imported & Active
        val sampleTtf = listOf(
            File("/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf"),
            File("/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf"),
        ).firstOrNull { it.isFile }
        val importedFont = sampleTtf?.let {
            EpubCustomFonts.importFontFile(it, paths.fontsDir, DesktopCustomFontLoader::validate).getOrNull()
        }
        val activeFontKey = importedFont?.let { EpubCustomFonts.storedKey(it.fileName) } ?: "SERIF"
        container.preferences.update {
            it.copy(
                appTheme = AppTheme.GREEN,
                mode = ReadingMode.DOUBLE_PAGE,
                pageTheme = PageTheme.ORIGINAL,
                epubFontFamily = activeFontKey,
                readerMiniHud = false,
            )
        }
        renderPng(File(outDir, "09-epub-reader-custom-ttf-settings.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 350L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopEpubReader(
                    book = epubBook.book,
                    epubFile = sampleEpub,
                    initialProgress = ReadingProgress("book:botanical-essays", page = 0, pageCount = 3, mode = ReadingMode.DOUBLE_PAGE),
                    preferences = container.preferences.current,
                    db = container.db,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    fontsDir = paths.fontsDir,
                    initialLeftPanelTab = ReaderLeftTab.DISPLAY,
                    initialLeftPanelOpen = true,
                )
            }
        }

        // 10. Desktop PDF Reader — Fit Width (Fill Screen Horizontally)
        container.preferences.update { it.copy(appTheme = AppTheme.GREEN, mode = ReadingMode.BOOK, pageTheme = PageTheme.ORIGINAL, readerMiniHud = false) }
        renderPng(File(outDir, "10-pdf-reader-fit-width.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 350L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = fieldBook.book,
                    pdfFile = samplePdf,
                    initialProgress = ReadingProgress("book:field-notes", page = 0, pageCount = 6, mode = ReadingMode.BOOK),
                    preferences = container.preferences.current,
                    db = container.db,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = ReaderLeftTab.TOC,
                    initialLeftPanelOpen = false,
                    initialZoomPreset = ReaderZoomPreset.FIT_WIDTH,
                )
            }
        }

        // 11. Desktop PDF Reader — Fit Height (Fill Screen Vertically)
        renderPng(File(outDir, "11-pdf-reader-fit-height.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 350L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = fieldBook.book,
                    pdfFile = samplePdf,
                    initialProgress = ReadingProgress("book:field-notes", page = 0, pageCount = 6, mode = ReadingMode.BOOK),
                    preferences = container.preferences.current,
                    db = container.db,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = ReaderLeftTab.TOC,
                    initialLeftPanelOpen = false,
                    initialZoomPreset = ReaderZoomPreset.FIT_HEIGHT,
                )
            }
        }

        // 12. Desktop PDF Reader — Saved Multi-Color Highlights + Display Settings (6 Presets + HSV Color Palette)
        val paperBook = requireNotNull(container.db.getLibraryBook("book:two-column-paper"))
        container.preferences.update {
            it.copy(
                appTheme = AppTheme.GREEN,
                mode = ReadingMode.BOOK,
                pageTheme = PageTheme.ORIGINAL,
                pdfHighlightColor = PdfHighlightColors.PRESETS[0].argb,
                cropMargins = true,
                readerMiniHud = false,
            )
        }
        renderPng(File(outDir, "12-pdf-reader-highlights-palette.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = paperBook.book,
                    pdfFile = samplePaperPdf,
                    initialProgress = ReadingProgress("book:two-column-paper", page = 0, pageCount = 2, mode = ReadingMode.BOOK),
                    preferences = container.preferences.current,
                    db = container.db,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = ReaderLeftTab.DISPLAY,
                    initialLeftPanelOpen = true,
                    initialExpandHighlighterSpectrum = true,
                )
            }
        }

        // 13. Desktop PDF Reader — Paper Mode (Part 1/4: Left Column Top) + Highlights Panel
        container.preferences.update {
            it.copy(
                appTheme = AppTheme.GREEN,
                mode = ReadingMode.PAPER,
                pageTheme = PageTheme.ORIGINAL,
                cropMargins = true,
                readerMiniHud = true,
            )
        }
        renderPng(File(outDir, "13-pdf-reader-paper-mode-part1.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = paperBook.book,
                    pdfFile = samplePaperPdf,
                    initialProgress = ReadingProgress("book:two-column-paper", page = 0, pageCount = 2, offset = 0f, mode = ReadingMode.PAPER),
                    preferences = container.preferences.current,
                    db = container.db,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = ReaderLeftTab.HIGHLIGHTS,
                    initialLeftPanelOpen = true,
                )
            }
        }

        // 14. Desktop PDF Reader — Paper Mode (Part 3/4: Right Column Top)
        renderPng(File(outDir, "14-pdf-reader-paper-mode-part3.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = paperBook.book,
                    pdfFile = samplePaperPdf,
                    initialProgress = ReadingProgress("book:two-column-paper", page = 0, pageCount = 2, offset = 0.50f, mode = ReadingMode.PAPER),
                    preferences = container.preferences.current,
                    db = container.db,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = ReaderLeftTab.HIGHLIGHTS,
                    initialLeftPanelOpen = false,
                )
            }
        }

        // 15. Desktop Settings — OpenRouter API Key & File-Capable Model Slug Picker
        val sampleModels = listOf(
            OpenRouterModel("anthropic/claude-sonnet-5.6", "Anthropic: Claude Sonnet 5.6", 1_000_000, 2.0, 10.0, true, true),
            OpenRouterModel("google/gemini-2.5-pro", "Google: Gemini 2.5 Pro", 1_000_000, 1.25, 10.0, true, true),
            OpenRouterModel("google/gemini-2.5-flash", "Google: Gemini 2.5 Flash", 1_000_000, 0.15, 0.60, true, true),
            OpenRouterModel("openai/gpt-4.1", "OpenAI: GPT-4.1", 1_047_576, 2.0, 8.0, true, true),
            OpenRouterModel("qwen/qwen-3.8-27b:free", "Qwen: Qwen 3.8 27B (free)", 131_072, 0.0, 0.0, true, true),
        )
        val demoOrConfig = OpenRouterConfig(
            apiKey = "sk-or-v1-demo-key-placeholder",
            modelSlug = "anthropic/claude-sonnet-5.6",
            modelName = "Anthropic: Claude Sonnet 5.6",
        )
        container.openRouterStore.save(demoOrConfig)
        container.preferences.update { it.copy(appTheme = AppTheme.GREEN, appMode = AppMode.BOOKS, sidebarCollapsed = false) }
        renderPng(File(outDir, "15-ai-openrouter-settings.png"), width = 1440, height = 900) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.SETTINGS,
                initialShowOpenRouterDialog = true,
                initialOpenRouterModelsOverride = sampleModels,
            )
        }

        // 16. Desktop PDF Reader — Text Selection Bar with Divided Far-Right "Ask AI" Button
        container.preferences.update { it.copy(appTheme = AppTheme.GREEN, mode = ReadingMode.BOOK, pageTheme = PageTheme.ORIGINAL, readerMiniHud = false) }
        renderPng(File(outDir, "16-pdf-reader-selection-ask-ai.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = paperBook.book,
                    pdfFile = samplePaperPdf,
                    initialProgress = ReadingProgress("book:two-column-paper", page = 0, pageCount = 2, mode = ReadingMode.BOOK),
                    preferences = container.preferences.current,
                    db = container.db,
                    openRouterConfig = demoOrConfig,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelOpen = false,
                    initialSelectedText = "Dividing dense two-column manuscripts into four sequential column quadrants increases legibility.",
                )
            }
        }

        // 17. Desktop PDF Reader — AI Assistant Docked Panel with User Bubble, Dandelion Header, LaTeX, Markdown Table, & Highlighted Code
        val demoAiState = ReaderAiState(
            messages = listOf(
                ReaderAiMessage(
                    id = "m1",
                    role = ReaderAiRole.USER,
                    text = "Verify the 4% midline overlap formula on Letter vs A4 and show a Python snippet.",
                    attachmentLabels = listOf("Page 1"),
                ),
                ReaderAiMessage(
                    id = "m2",
                    role = ReaderAiRole.ASSISTANT,
                    reasoning = "Compute Δy = 0.04 · H for Letter (792 pt) and A4 (842 pt), then divide by 12 pt line height.",
                    text = """
                        For a page of height ${'$'}H${'$'} and overlap fraction ${'$'}\alpha = 0.04${'$'}, the shared midline band is:

                        ${'$'}${'$'}
                        \Delta y = \alpha H = \frac{4}{100}\,H, \qquad L = \frac{\Delta y}{\ell}
                        ${'$'}${'$'}

                        | Paper | Height (${'$'}H${'$'}) | Overlap (${'$'}\Delta y${'$'}) |
                        | :--- | :---: | ---: |
                        | Letter | 792 pt | **31.68 pt** |
                        | A4 | 842 pt | **33.68 pt** |

                        ```python
                        def overlap_lines(height_pt: float, pct: float = 0.04) -> float:
                            # Returns shared lines for 12pt body text
                            return round((height_pt * pct) / 12.0, 2)
                        ```
                    """.trimIndent(),
                    toolTraces = listOf(
                        ReaderAiToolTrace(
                            id = "t1",
                            toolName = "run_python",
                            inputSummary = "overlap = 792 * 0.04; print(round(overlap, 2))",
                            inputDetail = "overlap = 792 * 0.04\nprint(f'overlap = {overlap:.2f} pt')",
                            outputDetail = "overlap = 31.68 pt",
                            durationMs = 42L,
                        ),
                    ),
                ),
            ),
            draftPrompt = "How does that change with 10pt footnotes?",
            pendingAttachments = listOf(
                ReaderAiAttachment(
                    id = "att1",
                    label = "Page 1",
                    filename = "pages-1.pdf",
                    mimeType = "application/pdf",
                    pdfBytes = ByteArray(48_200),
                    pageIndicesZeroBased = listOf(0),
                ),
            ),
        )
        renderPng(File(outDir, "17-pdf-reader-ai-assistant.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = paperBook.book,
                    pdfFile = samplePaperPdf,
                    initialProgress = ReadingProgress("book:two-column-paper", page = 0, pageCount = 2, mode = ReadingMode.BOOK),
                    preferences = container.preferences.current,
                    db = container.db,
                    openRouterConfig = demoOrConfig,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = ReaderLeftTab.AI,
                    initialLeftPanelOpen = true,
                    initialAiStateOverride = demoAiState,
                )
            }
        }

        // 18. Desktop EPUB Reader — AI Assistant Left Rail Button & Panel
        container.preferences.update { it.copy(appTheme = AppTheme.GREEN, mode = ReadingMode.DOUBLE_PAGE, pageTheme = PageTheme.SEPIA, readerMiniHud = false) }
        renderPng(File(outDir, "18-epub-reader-ai-assistant.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 350L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopEpubReader(
                    book = epubBook.book,
                    epubFile = sampleEpub,
                    initialProgress = ReadingProgress("book:botanical-essays", page = 0, pageCount = 3, mode = ReadingMode.DOUBLE_PAGE),
                    preferences = container.preferences.current,
                    db = container.db,
                    openRouterConfig = demoOrConfig,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    fontsDir = paths.fontsDir,
                    initialLeftPanelTab = ReaderLeftTab.AI,
                    initialLeftPanelOpen = true,
                )
            }
        }

        // 19. Desktop PDF Reader — Borderless Editorial "Thinking…" State & Complex LaTeX Preview
        container.preferences.update { it.copy(appTheme = AppTheme.GREEN, mode = ReadingMode.BOOK, pageTheme = PageTheme.ORIGINAL, readerMiniHud = false) }
        val thinkingAiState = ReaderAiState(
            messages = listOf(
                ReaderAiMessage(
                    id = "tm1",
                    role = ReaderAiRole.USER,
                    text = "Derive the Gaussian integral and prove why the normalization constant is 1/√(2πσ²).",
                ),
                ReaderAiMessage(
                    id = "tm2",
                    role = ReaderAiRole.ASSISTANT,
                    text = """
                        Starting from ${'$'}I = \int_{-\infty}^{\infty} e^{-x^2}\,dx${'$'}, squaring and switching to polar coordinates yields:

                        ${'$'}${'$'}
                        I^2 = \int_0^{2\pi} \int_0^{\infty} e^{-r^2} r\,dr\,d\theta = \pi \implies I = \sqrt{\pi}
                        ${'$'}${'$'}

                        Substituting ${'$'}u = \frac{x - \mu}{\sqrt{2}\,\sigma}${'$'} gives the normalized density:

                        ${'$'}${'$'}
                        \mathcal{N}(x \mid \mu, \sigma^2) = \frac{1}{\sqrt{2\pi\sigma^2}}\,\exp\!\left(-\frac{(x - \mu)^2}{2\sigma^2}\right)
                        ${'$'}${'$'}
                    """.trimIndent(),
                ),
                ReaderAiMessage(
                    id = "tm3",
                    role = ReaderAiRole.USER,
                    text = "Now generalize this to a multivariate covariance matrix Σ.",
                ),
                ReaderAiMessage(
                    id = "tm4",
                    role = ReaderAiRole.ASSISTANT,
                    text = "",
                ),
            ),
            isRunning = true,
            statusLabel = "Thinking…",
        )
        renderPng(File(outDir, "19-pdf-reader-ai-thinking.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = paperBook.book,
                    pdfFile = samplePaperPdf,
                    initialProgress = ReadingProgress("book:two-column-paper", page = 0, pageCount = 2, mode = ReadingMode.BOOK),
                    preferences = container.preferences.current,
                    db = container.db,
                    openRouterConfig = demoOrConfig,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = ReaderLeftTab.AI,
                    initialLeftPanelOpen = true,
                    initialAiStateOverride = thinkingAiState,
                )
            }
        }

        // 20. Local Academic Paper & Local EPUB Imported with Zero-Metadata PDF Extraction + Calibre Parity!
        val rawPaperFile = File(sandbox, "2503.08412.pdf")
        generateRealisticAcademicPaperPdf(rawPaperFile)
        val importedPaperEntry = runBlocking { container.libraryRepo.importLocalPdf(rawPaperFile).getOrThrow() }
        Thread.sleep(350L)
        container.preferences.update { it.copy(appMode = AppMode.BOOKS, sidebarCollapsed = false, appTheme = AppTheme.GREEN) }
        renderPng(File(outDir, "20-local-paper-imported-library.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 300L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.BOOKS_LIBRARY,
                initialSelectedBookId = importedPaperEntry.book.id,
            )
        }

        // 21. Local Manga Mode — Browse → Extensions with Mihon Repository & Available Extensions
        container.preferences.update { it.copy(appMode = AppMode.MANGA, mangaLocalMode = true, sidebarCollapsed = false, appTheme = AppTheme.GREEN) }
        renderPng(File(outDir, "21-manga-local-extensions.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 300L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.MANGA_BROWSE,
                initialMangaBrowseSection = "extensions",
            )
        }

        // 22. Local Manga Mode — Settings (Local Mode Toggle ON, Extension Repositories, Local Shelves, No Suwayomi Server Actions)
        container.preferences.update { it.copy(appMode = AppMode.MANGA, mangaLocalMode = true, sidebarCollapsed = false, appTheme = AppTheme.GREEN) }
        renderPng(File(outDir, "22-manga-local-settings.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 300L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.SETTINGS,
            )
        }

        // 23. Server Manga Mode — Settings (Files & sources with Suwayomi Server Options)
        container.preferences.update { it.copy(appMode = AppMode.MANGA, mangaLocalMode = false, sidebarCollapsed = false, appTheme = AppTheme.GREEN) }
        renderPng(File(outDir, "23-manga-server-settings.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 300L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.SETTINGS,
                initialSettingsCategory = DesktopSettingsCategory.FILES_AND_SOURCES,
            )
        }

        // 24. Desktop PDF Reader — Google-Translate-style Split Translation Panel over Selected Text
        container.preferences.update {
            it.copy(
                appTheme = AppTheme.GREEN,
                mode = ReadingMode.BOOK,
                pageTheme = PageTheme.ORIGINAL,
                translateSourceLang = "auto",
                translateTargetLang = "es",
                readerMiniHud = false,
            )
        }
        renderPng(File(outDir, "24-pdf-translate-panel.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = paperBook.book,
                    pdfFile = samplePaperPdf,
                    initialProgress = ReadingProgress("book:two-column-paper", page = 0, pageCount = 2, mode = ReadingMode.BOOK),
                    preferences = container.preferences.current,
                    db = container.db,
                    openRouterConfig = demoOrConfig,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelOpen = false,
                    initialTranslateText = "Dividing dense two-column manuscripts into four sequential column quadrants increases legibility on compact displays.",
                    initialTranslateResultOverride = "Dividir manuscritos densos de dos columnas en cuatro cuadrantes secuenciales aumenta la legibilidad en pantallas compactas.",
                    initialTranslateDetectedLangOverride = "en",
                )
            }
        }

        // 25. Desktop PDF Reader — Freehand Drawing Mode + Display Panel Drawing Pen Color Picker
        container.preferences.update {
            it.copy(
                appTheme = AppTheme.GREEN,
                mode = ReadingMode.BOOK,
                pageTheme = PageTheme.ORIGINAL,
                pdfDrawingColor = DrawingColors.PRESETS[0].argb,
                pdfDrawingStrokeWidth = DrawingColors.STROKE_PRESETS[1],
                cropMargins = true,
                readerMiniHud = false,
            )
        }
        renderPng(File(outDir, "25-pdf-drawing-mode.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = paperBook.book,
                    pdfFile = samplePaperPdf,
                    initialProgress = ReadingProgress("book:two-column-paper", page = 0, pageCount = 2, mode = ReadingMode.BOOK),
                    preferences = container.preferences.current,
                    db = container.db,
                    openRouterConfig = demoOrConfig,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = ReaderLeftTab.DISPLAY,
                    initialLeftPanelOpen = true,
                    initialDrawingToolActive = true,
                )
            }
        }

        // 26. Export PDF Choice Dialog — With Annotations (Comments, Highlights & Drawings) vs Raw Unedited File
        renderPng(File(outDir, "26-export-annotations-prompt.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = paperBook.book,
                    pdfFile = samplePaperPdf,
                    initialProgress = ReadingProgress("book:two-column-paper", page = 0, pageCount = 2, mode = ReadingMode.BOOK),
                    preferences = container.preferences.current,
                    db = container.db,
                    openRouterConfig = demoOrConfig,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelOpen = false,
                    initialShowExportDialog = true,
                )
            }
        }

        // 27. Desktop EPUB Reader — Saved Highlights, Freehand Margin Drawing, and Text Selection Bar (Highlight, Comment, Translate, Copy, AI)
        container.preferences.update {
            it.copy(
                appTheme = AppTheme.GREEN,
                mode = ReadingMode.DOUBLE_PAGE,
                pageTheme = PageTheme.SEPIA,
                epubFontFamily = "SERIF",
                readerMiniHud = false,
            )
        }
        renderPng(File(outDir, "27-epub-annotations-and-drawings.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopEpubReader(
                    book = epubBook.book,
                    epubFile = sampleEpub,
                    initialProgress = ReadingProgress("book:botanical-essays", page = 0, pageCount = 3, mode = ReadingMode.DOUBLE_PAGE),
                    preferences = container.preferences.current,
                    db = container.db,
                    openRouterConfig = demoOrConfig,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    fontsDir = paths.fontsDir,
                    initialLeftPanelTab = ReaderLeftTab.HIGHLIGHTS,
                    initialLeftPanelOpen = true,
                    initialSelectedText = "meadow light changes every hour across the northern slope",
                )
            }
        }

        // 28. Desktop PDF Reader — Left-Sidebar Read Aloud Optional Supertonic 3 Download Prompt
        container.preferences.update {
            it.copy(
                appTheme = AppTheme.GREEN,
                mode = ReadingMode.BOOK,
                pageTheme = PageTheme.ORIGINAL,
                readerMiniHud = false,
            )
        }
        renderPng(File(outDir, "28-pdf-read-aloud-download.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopPdfReader(
                    book = fieldBook.book,
                    pdfFile = samplePdf,
                    initialProgress = ReadingProgress("book:field-notes", page = 0, pageCount = 6, mode = ReadingMode.BOOK),
                    preferences = container.preferences.current,
                    db = container.db,
                    openRouterConfig = demoOrConfig,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    initialLeftPanelTab = ReaderLeftTab.READ_ALOUD,
                    initialLeftPanelOpen = true,
                    initialReadAloudStateOverride = ReadAloudState(
                        modelState = TtsModelDownloadState.NotInstalled,
                        status = ReadAloudStatus.IDLE,
                    ),
                )
            }
        }

        // 29. Desktop EPUB Reader — Left-Sidebar Read Aloud Active Player (Supertonic 3, 10 Voices, EN/ES)
        container.preferences.update {
            it.copy(
                appTheme = AppTheme.GREEN,
                mode = ReadingMode.DOUBLE_PAGE,
                pageTheme = PageTheme.SEPIA,
                epubFontFamily = "SERIF",
                readerMiniHud = false,
            )
        }
        renderPng(File(outDir, "29-epub-read-aloud-playing.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 400L) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DesktopEpubReader(
                    book = epubBook.book,
                    epubFile = sampleEpub,
                    initialProgress = ReadingProgress("book:botanical-essays", page = 0, pageCount = 3, mode = ReadingMode.DOUBLE_PAGE),
                    preferences = container.preferences.current,
                    db = container.db,
                    openRouterConfig = demoOrConfig,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = {},
                    onRecordSession = {},
                    onToggleFullscreen = {},
                    onClose = {},
                    fontsDir = paths.fontsDir,
                    initialLeftPanelTab = ReaderLeftTab.READ_ALOUD,
                    initialLeftPanelOpen = true,
                    initialReadAloudStateOverride = ReadAloudState(
                        modelState = TtsModelDownloadState.Installed(SupertonicModelManifest.TOTAL_BYTES),
                        status = ReadAloudStatus.PLAYING,
                        voice = SupertonicVoice.M5,
                        languageMode = TtsLanguageMode.AUTO,
                        detectedLanguage = "en",
                        speed = 1.10f,
                        currentPageOrSection = 0,
                        totalPagesOrSections = 3,
                        currentChunkIndex = 1,
                        totalChunksInPage = 8,
                        currentSentenceText = "Rain tapped gently against the conservatory glass as Clara noted how f(x) = x² + 1 describes the stem curvature.",
                    ),
                )
            }
        }

        // 30. Books Library — Calibre-Web-Automated Shelf Filtering (Persisted) + Filter Inspector
        container.preferences.update {
            it.copy(
                appMode = AppMode.BOOKS,
                appTheme = AppTheme.GREEN,
                sidebarCollapsed = false,
                bookSelectedShelfId = "shelf:1",
            )
        }
        renderPng(File(outDir, "30-books-shelf-filtered.png"), width = 1440, height = 900, warmupFrames = 10, waitMs = 400L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.BOOKS_LIBRARY,
                initialShowFilterInspector = true,
            )
        }
        container.preferences.update { it.copy(bookSelectedShelfId = null) }

        // 31. Books Library — Local Folders Recursive Scan + Folder Source Provenance Inspector
        val localBooksFolder = File(sandbox, "LocalLibrary").apply { mkdirs() }
        val localBotanySub = File(localBooksFolder, "Botany").apply { mkdirs() }
        val localEssaysSub = File(localBooksFolder, "Essays").apply { mkdirs() }
        samplePdf.copyTo(File(localBotanySub, "Alpine Flora Monograph.pdf"), overwrite = true)
        sampleEpub.copyTo(File(localEssaysSub, "Meadow Letters.epub"), overwrite = true)
        runBlocking { container.libraryRepo.addLocalFolder(localBooksFolder) }
        val localFolderBookId = container.db.queryAllLocalFolderEntries()
            .firstOrNull { it.relativePath.endsWith(".pdf", ignoreCase = true) }?.bookId
        container.preferences.update {
            it.copy(appMode = AppMode.BOOKS, appTheme = AppTheme.GREEN, sidebarCollapsed = false)
        }
        renderPng(File(outDir, "31-books-local-folders.png"), width = 1440, height = 900, warmupFrames = 10, waitMs = 450L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.BOOKS_LIBRARY,
                initialSelectedBookId = localFolderBookId,
            )
        }

        // 32. Book Settings — Files & Sources Category (Watched Folders, Counts, Calibre-Web & Shelfmark)
        renderPng(File(outDir, "32-books-settings-local-folders.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 300L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.SETTINGS,
                initialSettingsCategory = DesktopSettingsCategory.FILES_AND_SOURCES,
            )
        }

        // 33. Manga Library — Local Comics (CBZ / CBR / PDF / EPUB) + Subfolder Multi-Chapter Series Inspector
        val localComicsRoot = File(sandbox, "LocalComics").apply { mkdirs() }
        val sagaSub = File(localComicsRoot, "Wind Valley").apply { mkdirs() }
        val coverPng1 = generateComicPagePng("WIND VALLEY", "Chapter 1 · Morning Fog", 0x243B34, 0xA8E0B8)
        val coverPng2 = generateComicPagePng("WIND VALLEY", "Chapter 2 · Cedar Pass", 0x2C3147, 0xE6C792)
        val coverPng3 = generateComicPagePng("SOLO ZINE", "Collected Sketches", 0x3F2B35, 0xF0A89E)
        writeShowcaseZip(
            File(sagaSub, "Ch 01.cbz"),
            mapOf(
                "01.png" to coverPng1,
                "02.png" to coverPng2,
                "ComicInfo.xml" to "<ComicInfo><Series>Wind Valley</Series><Writer>Hana Sato</Writer><Manga>Yes</Manga></ComicInfo>".toByteArray(),
            ),
        )
        writeShowcaseZip(File(sagaSub, "Ch 02.cbz"), mapOf("01.png" to coverPng2))
        samplePdf.copyTo(File(sagaSub, "Ch 03.pdf"), overwrite = true)
        val soloCbz = writeShowcaseZip(File(sandbox, "Solo Zine.cbz"), mapOf("01.png" to coverPng3))
        runBlocking {
            container.mangaRepo.addLocalComicFolder(localComicsRoot)
            container.mangaRepo.importLocalComic(soloCbz)
        }
        val valleySeriesId = container.db.queryMangaSeriesForServer(LOCAL_COMIC_SERVER_ID)
            .firstOrNull { it.title == "Wind Valley" }?.id
        container.preferences.update {
            it.copy(appMode = AppMode.MANGA, mangaLocalMode = true, appTheme = AppTheme.GREEN, sidebarCollapsed = false)
        }
        renderPng(File(outDir, "33-manga-local-comics.png"), width = 1440, height = 900, warmupFrames = 10, waitMs = 450L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.MANGA_LIBRARY,
                initialSelectedSeriesId = valleySeriesId,
            )
        }

        // 34. Manga Settings — Files & Sources Category (Local Comics, Folders, Local Mode & Shelves)
        renderPng(File(outDir, "34-manga-settings-local-comics.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 300L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.SETTINGS,
                initialSettingsCategory = DesktopSettingsCategory.FILES_AND_SOURCES,
            )
        }

        // 35. Desktop Servers — Calibre-Web (Editorial Underline Inputs + Connect-first / Test-second)
        container.preferences.update { it.copy(appMode = AppMode.BOOKS, appTheme = AppTheme.GREEN, sidebarCollapsed = false) }
        renderPng(File(outDir, "35-servers-calibre.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 250L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.SERVERS,
                initialServersTab = "Calibre-Web",
            )
        }

        // 36. Desktop Servers — Suwayomi-Server (Editorial Underline Inputs + Consistent Action Order)
        container.preferences.update { it.copy(appMode = AppMode.MANGA, appTheme = AppTheme.GREEN, sidebarCollapsed = false) }
        renderPng(File(outDir, "36-servers-suwayomi.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 250L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.SERVERS,
                initialServersTab = "Suwayomi-Server",
            )
        }

        // 37 & 38. Fresh Unconfigured Empty Home States (Manga & Books — zero home-screen buttons, subtle guidance text)
        val emptySandbox = Files.createTempDirectory("dandelion-desktop-empty").toFile()
        val emptyPaths = DesktopPaths(
            appDataDir = File(emptySandbox, "AppData"),
            downloadsRootDir = File(emptySandbox, "Documents/DandelionReader"),
        )
        val emptyContainer = DesktopAppContainer(emptyPaths)
        try {
            emptyContainer.preferences.update { it.copy(appMode = AppMode.MANGA, mangaLocalMode = true, appTheme = AppTheme.GREEN, sidebarCollapsed = false) }
            renderPng(File(outDir, "37-empty-manga-home.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 250L) {
                DandelionDesktopApp(
                    container = emptyContainer,
                    initialDestination = DesktopDestination.MANGA_LIBRARY,
                )
            }
            emptyContainer.preferences.update { it.copy(appMode = AppMode.BOOKS, appTheme = AppTheme.GREEN, sidebarCollapsed = false) }
            renderPng(File(outDir, "38-empty-books-home.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 250L) {
                DandelionDesktopApp(
                    container = emptyContainer,
                    initialDestination = DesktopDestination.BOOKS_LIBRARY,
                )
            }
        } finally {
            emptyContainer.close()
            emptySandbox.deleteRecursively()
        }

        // 39. Settings — Appearance & HUD Category (6-Theme Swatch Strip, Language, Uniform 1x5 Progress Bar Picker)
        container.preferences.update { it.copy(appMode = AppMode.BOOKS, appTheme = AppTheme.GREEN, sidebarCollapsed = false) }
        renderPng(File(outDir, "39-settings-appearance-hud.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 250L) {
            DandelionDesktopApp(
                container = container,
                initialDestination = DesktopDestination.SETTINGS,
                initialSettingsCategory = DesktopSettingsCategory.APPEARANCE,
            )
        }

        // 40. Manga Reader — Revamped Quick Options (Display | Controls tabs)
        val valleySeries = container.db.queryMangaSeriesForServer(LOCAL_COMIC_SERVER_ID)
            .firstOrNull { it.id == valleySeriesId }
        val valleyChapters = valleySeriesId?.let { container.db.queryMangaChapters(it) }.orEmpty()
        if (valleySeries != null && valleyChapters.isNotEmpty()) {
            container.preferences.update { it.copy(appMode = AppMode.MANGA, appTheme = AppTheme.GREEN, mangaReaderMode = MangaReaderMode.PAGED_RTL, mangaReaderBackground = MangaBackground.INK, mangaDimming = 0f) }
            renderPng(File(outDir, "40-manga-reader-quick-options.png"), width = 1440, height = 900, warmupFrames = 10, waitMs = 450L) {
                DesktopDandelionTheme(theme = AppTheme.GREEN) {
                    DesktopMangaReader(
                        series = valleySeries,
                        chapters = valleyChapters,
                        initialChapter = valleyChapters.first(),
                        preferences = container.preferences.current,
                        loadPages = { ch -> container.mangaRepo.loadChapterPages(ch) },
                        shelfNames = emptyList(),
                        onUpdatePreferences = container.preferences::update,
                        onUpdateChapterProgress = { _, _, _ -> },
                        onRecordSession = {},
                        onToggleFullscreen = {},
                        onClose = {},
                        initialPanelOpen = true,
                        initialLeftTab = MangaLeftTab.DISPLAY,
                    )
                }
            }
        }

        // 41. PDF Reader — Revamped Quick Options (Display | Tools tabs)
        container.preferences.update { it.copy(appMode = AppMode.BOOKS, appTheme = AppTheme.GREEN, mode = ReadingMode.DOUBLE_PAGE, pageTheme = PageTheme.SEPIA, pdfDimming = 0.1f, cropMargins = true) }
        renderPng(File(outDir, "41-pdf-reader-quick-options.png"), width = 1440, height = 900, warmupFrames = 8, waitMs = 350L) {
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
                    initialLeftPanelTab = ReaderLeftTab.DISPLAY,
                    initialLeftPanelOpen = true,
                )
            }
        }

        println("Rendered 41 desktop screenshots into ${outDir.absolutePath}")
    } finally {
        container.close()
        sandbox.deleteRecursively()
    }
}

private fun writeShowcaseZip(target: File, entries: Map<String, ByteArray>): File {
    target.parentFile?.mkdirs()
    java.util.zip.ZipOutputStream(java.io.FileOutputStream(target)).use { zos ->
        for ((name, bytes) in entries) {
            zos.putNextEntry(java.util.zip.ZipEntry(name))
            zos.write(bytes)
            zos.closeEntry()
        }
    }
    return target
}

private fun generateComicPagePng(title: String, subtitle: String, bgHex: Int, accentHex: Int): ByteArray {
    val img = java.awt.image.BufferedImage(420, 620, java.awt.image.BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    try {
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = java.awt.Color(bgHex)
        g.fillRect(0, 0, 420, 620)
        g.color = java.awt.Color(accentHex)
        g.drawRect(24, 24, 372, 572)
        g.drawRect(36, 36, 348, 280)
        g.fillOval(120, 95, 180, 160)
        g.font = java.awt.Font("SansSerif", java.awt.Font.BOLD, 28)
        g.drawString(title, 44, 390)
        g.font = java.awt.Font("SansSerif", java.awt.Font.PLAIN, 16)
        g.color = java.awt.Color(0xE8EAE6)
        g.drawString(subtitle, 44, 428)
    } finally {
        g.dispose()
    }
    val baos = java.io.ByteArrayOutputStream()
    javax.imageio.ImageIO.write(img, "png", baos)
    return baos.toByteArray()
}

private fun renderPng(
    target: File,
    width: Int,
    height: Int,
    warmupFrames: Int = 5,
    waitMs: Long = 120L,
    content: @androidx.compose.runtime.Composable () -> Unit,
) {
    var lastErr: Throwable? = null
    for (attempt in 0..2) {
        try {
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
                return
            } finally {
                scene.close()
            }
        } catch (npe: NullPointerException) {
            lastErr = npe
            if (attempt == 2) throw npe
            Thread.sleep(150L)
        }
    }
    throw (lastErr ?: IllegalStateException("Failed to render ${target.name}"))
}

private fun seedShowcaseData(container: DesktopAppContainer, samplePdf: File, samplePaperPdf: File, sampleEpub: File) {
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
            epubUrl = "https://library.dandelion.home/opds/download/2/epub",
            epubBytes = 2_450_000L,
            seenAt = now - 20_000L,
            formats = listOf("PDF", "EPUB"),
        ),
        BookEntity(
            id = "book:botanical-essays",
            libraryKey = libKey,
            remoteId = "7",
            title = "Botanical Essays",
            authors = listOf("Clara Lindqvist"),
            series = "Botanical Monographs #2",
            tags = listOf("Botany", "EPUB", "Essays"),
            description = "Reflowable field essays on alpine meadows, seed flight, and seasonal light.",
            epubUrl = "https://library.dandelion.home/opds/download/7/epub",
            epubBytes = sampleEpub.length(),
            seenAt = now - 15_000L,
            formats = listOf("EPUB"),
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
        BookEntity(
            id = "book:two-column-paper",
            libraryKey = LOCAL_LIBRARY_KEY,
            remoteId = "Two Column Paper.pdf",
            title = "Adaptive Four-Quadrant Scientific Reading",
            authors = listOf("Elena Vance", "Marcus Chen"),
            tags = listOf("Paper", "HCI"),
            pdfBytes = samplePaperPdf.length(),
            seenAt = now - 5_000L,
            formats = listOf("PDF"),
        ),
    )
    container.db.upsertBooks(books)
    container.db.replaceBookShelves(
        libraryKey = libKey,
        shelves = listOf(
            BookShelfEntity(libKey, "shelf:1", "Field Research", isMagic = false, sortOrder = 0),
            BookShelfEntity(libKey, "shelf:2", "Cartography (Public)", isMagic = false, sortOrder = 1),
            BookShelfEntity(libKey, "magicshelf:1", "Botany Picks (Magic)", isMagic = true, sortOrder = 2),
        ),
        refs = listOf(
            BookShelfCrossRef(libKey, "shelf:1", "book:field-notes"),
            BookShelfCrossRef(libKey, "shelf:1", "book:botanical-essays"),
            BookShelfCrossRef(libKey, "shelf:1", "book:northern-trails"),
            BookShelfCrossRef(libKey, "shelf:2", "book:quiet-atlas"),
            BookShelfCrossRef(libKey, "shelf:2", "book:northern-trails"),
            BookShelfCrossRef(libKey, "magicshelf:1", "book:field-notes"),
            BookShelfCrossRef(libKey, "magicshelf:1", "book:botanical-essays"),
            BookShelfCrossRef(libKey, "magicshelf:1", "book:wild-gardens"),
        ),
    )
    container.db.putDownload(DownloadEntity("book:field-notes", DownloadEntity.READY, samplePdf.length(), samplePdf.length(), samplePdf.absolutePath))
    container.db.putDownload(DownloadEntity("book:two-column-paper", DownloadEntity.READY, samplePaperPdf.length(), samplePaperPdf.length(), samplePaperPdf.absolutePath))
    val page0Words: List<PdfWord> = runBlocking {
        DesktopPdfEngine.open("book:two-column-paper", samplePaperPdf).use { engine ->
            engine.extractPageWords(0)
        }
    }
    fun lineRectsForColumnLines(columnLeft: Float, columnRight: Float, startTokens: Set<String>): List<HighlightRect> {
        val colWords = page0Words.filter { it.bounds.left >= columnLeft && it.bounds.right <= columnRight }
        val lines = mutableListOf<MutableList<PdfWord>>()
        for (w in colWords.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))) {
            val line = lines.lastOrNull()
            if (line != null && kotlin.math.abs(line.first().bounds.top - w.bounds.top) <= 0.012f) {
                line.add(w)
            } else {
                lines.add(mutableListOf(w))
            }
        }
        return lines
            .filter { line -> line.firstOrNull()?.text in startTokens }
            .map { line ->
                val l = line.minOf { it.bounds.left }
                val t = line.minOf { it.bounds.top }
                val r = line.maxOf { it.bounds.right }
                val b = line.maxOf { it.bounds.bottom }
                HighlightRect(l, t, r, b)
            }
    }
    container.db.putHighlight(
        PdfHighlightEntity(
            id = "hl-demo-1",
            bookId = "book:two-column-paper",
            page = 0,
            colorArgb = PdfHighlightColors.PRESETS[0].argb,
            text = "Dividing dense two-column manuscripts into four sequential column quadrants increases legibility.",
            comment = "Core thesis — test on 10-inch e-ink and laptop screens.",
            rectsJson = PdfHighlightCodec.encodeRects(
                lineRectsForColumnLines(0f, 0.50f, setOf("Dividing", "four", "legibility")),
            ),
            createdAt = now - 30_000L,
        ),
    )
    container.db.putHighlight(
        PdfHighlightEntity(
            id = "hl-demo-2",
            bookId = "book:two-column-paper",
            page = 0,
            colorArgb = PdfHighlightColors.PRESETS[2].argb,
            text = "A small overlap across the vertical midline prevents lines from being clipped across turns.",
            comment = "Keep ~4% overlap so equations never split mid-line.",
            rectsJson = PdfHighlightCodec.encodeRects(
                lineRectsForColumnLines(0.50f, 1f, setOf("A", "prevents")),
            ),
            createdAt = now - 20_000L,
        ),
    )
    container.db.putHighlight(
        PdfHighlightEntity(
            id = "hl-demo-3",
            bookId = "book:two-column-paper",
            page = 0,
            colorArgb = PdfHighlightColors.PRESETS[3].argb,
            text = "Persistent local highlights survive zooms, themes, and quadrant projection without blur.",
            rectsJson = PdfHighlightCodec.encodeRects(
                lineRectsForColumnLines(0f, 0.50f, setOf("Persistent", "themes,")),
            ),
            createdAt = now - 10_000L,
        ),
    )
    // Sample curved drawings on the showcase two-column paper (hand-drawn underline & margin bracket)
    container.db.putDrawing(
        PdfDrawingEntity(
            id = "dr-demo-1",
            bookId = "book:two-column-paper",
            page = 0,
            colorArgb = DrawingColors.PRESETS[0].argb,
            strokeWidth = 0.0040f,
            pointsJson = DrawingCodec.encodePoints(
                listOf(
                    DrawingPoint(0.54f, 0.445f),
                    DrawingPoint(0.61f, 0.449f),
                    DrawingPoint(0.68f, 0.444f),
                    DrawingPoint(0.75f, 0.448f),
                    DrawingPoint(0.82f, 0.445f),
                ),
            ),
            createdAt = now - 8_000L,
        ),
    )
    container.db.putDrawing(
        PdfDrawingEntity(
            id = "dr-demo-2",
            bookId = "book:two-column-paper",
            page = 0,
            colorArgb = DrawingColors.PRESETS[1].argb,
            strokeWidth = 0.0042f,
            pointsJson = DrawingCodec.encodePoints(
                listOf(
                    DrawingPoint(0.515f, 0.53f),
                    DrawingPoint(0.507f, 0.57f),
                    DrawingPoint(0.507f, 0.62f),
                    DrawingPoint(0.515f, 0.66f),
                ),
            ),
            createdAt = now - 7_000L,
        ),
    )
    // Sample EPUB highlight & drawing for Botanical Essays
    container.db.putHighlight(
        PdfHighlightEntity(
            id = "hl-epub-1",
            bookId = "book:botanical-essays",
            page = 0,
            colorArgb = PdfHighlightColors.PRESETS[0].argb,
            text = "Every leaf holds a bead of cool dew that catches the first amber light",
            comment = "Opening motif of the collection.",
            rectsJson = "[]",
            createdAt = now - 6_000L,
        ),
    )
    container.db.putDrawing(
        PdfDrawingEntity(
            id = "dr-epub-1",
            bookId = "book:botanical-essays",
            page = 0,
            colorArgb = DrawingColors.PRESETS[0].argb,
            strokeWidth = 0.0038f,
            pointsJson = DrawingCodec.encodePoints(
                listOf(
                    DrawingPoint(0.56f, 0.34f),
                    DrawingPoint(0.64f, 0.345f),
                    DrawingPoint(0.73f, 0.339f),
                    DrawingPoint(0.82f, 0.344f),
                ),
            ),
            anchorFraction = 0f,
            createdAt = now - 5_000L,
        ),
    )
    container.db.putDownload(DownloadEntity("book:botanical-essays", DownloadEntity.READY, sampleEpub.length(), sampleEpub.length(), sampleEpub.absolutePath))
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

    // Manga categories, series, and chapters (seeded for Local Manga Mode — default — and Suwayomi)
    for (scopeId in listOf(LOCAL_MANGA_SERVER_ID, "suw")) {
        container.db.replaceMangaCategories(
            scopeId,
            listOf(
                MangaCategoryEntity(scopeId, 1, "Manga", sortOrder = 0, isDefault = true),
                MangaCategoryEntity(scopeId, 2, "Manhwa", sortOrder = 1),
                MangaCategoryEntity(scopeId, 3, "Completed", sortOrder = 2),
            ),
        )
        val mangaSeries = listOf(
            MangaSeriesEntity(
                id = "$scopeId:101", serverId = scopeId, remoteId = 101, title = "Witch Hat Atelier",
                author = "Kamome Shirahama", status = "ONGOING", sourceName = "MangaDex",
                description = "In a world where everyone takes wonders like magic spells and dragons for granted, Coco is a girl with a simple dream: she wants to be a witch.",
                inLibrary = true, unreadCount = 6, downloadedCount = 3, totalChapters = 82, lastReadAt = now - 300_000L,
            ),
            MangaSeriesEntity(
                id = "$scopeId:102", serverId = scopeId, remoteId = 102, title = "Frieren: Beyond Journey's End",
                author = "Kanehito Yamada", status = "ONGOING", sourceName = "MangaDex",
                inLibrary = true, unreadCount = 3, downloadedCount = 2, totalChapters = 134, lastReadAt = now - 900_000L,
            ),
            MangaSeriesEntity(
                id = "$scopeId:103", serverId = scopeId, remoteId = 103, title = "Solo Leveling",
                author = "Chugong", status = "COMPLETED", sourceName = "Asura Scans",
                inLibrary = true, unreadCount = 0, downloadedCount = 12, totalChapters = 200, lastReadAt = now - 5_000_000L,
            ),
            MangaSeriesEntity(
                id = "$scopeId:104", serverId = scopeId, remoteId = 104, title = "Dungeon Meshi",
                author = "Ryoko Kui", status = "COMPLETED", sourceName = "MangaDex",
                inLibrary = true, unreadCount = 14, downloadedCount = 4, totalChapters = 97, lastReadAt = now - 7_000_000L,
            ),
            MangaSeriesEntity(
                id = "$scopeId:105", serverId = scopeId, remoteId = 105, title = "Omniscient Reader",
                author = "singNsong", status = "ONGOING", sourceName = "Flame Comics",
                inLibrary = true, unreadCount = 11, downloadedCount = 0, totalChapters = 230, lastReadAt = now - 1_500_000L,
            ),
        )
        container.db.upsertMangaSeries(mangaSeries)
        container.db.replaceSeriesCategories("$scopeId:101", listOf(1))
        container.db.replaceSeriesCategories("$scopeId:102", listOf(1))
        container.db.replaceSeriesCategories("$scopeId:103", listOf(2, 3))
        container.db.replaceSeriesCategories("$scopeId:104", listOf(1, 3))
        container.db.replaceSeriesCategories("$scopeId:105", listOf(2))

        val chapters = (76..82).map { num ->
            MangaChapterEntity(
                id = "$scopeId:ch:$num",
                seriesId = "$scopeId:101",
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
}

private fun seedLocalExtensionShowcase(localMangaDir: File) {
    localMangaDir.mkdirs()
    val repoUrl = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb"
    File(localMangaDir, "repos.json").writeText(
        """
        [
          {
            "url": "$repoUrl",
            "name": "Keiyoushi",
            "badgeLabel": "Keiyoushi",
            "website": "https://keiyoushi.github.io",
            "iconUrl": "",
            "signingKey": "",
            "extensionCount": 1804,
            "addedAt": 1766500000000
          }
        ]
        """.trimIndent(),
    )
    File(localMangaDir, "catalog.json").writeText(
        """
        [
          {
            "pkgName": "eu.kanade.tachiyomi.extension.all.mangadex",
            "name": "MangaDex",
            "lang": "all",
            "versionName": "1.6.208",
            "versionCode": 208,
            "libVersion": "1.6",
            "apkUrl": "https://example.invalid/mangadex.apk",
            "jarUrl": "https://example.invalid/mangadex.jar",
            "iconUrl": "",
            "isNsfw": false,
            "repoUrl": "$repoUrl",
            "repoName": "Keiyoushi"
          },
          {
            "pkgName": "eu.kanade.tachiyomi.extension.all.mangaplus",
            "name": "MANGA Plus by SHUEISHA",
            "lang": "all",
            "versionName": "1.6.104",
            "versionCode": 104,
            "libVersion": "1.6",
            "apkUrl": "https://example.invalid/mangaplus.apk",
            "jarUrl": "https://example.invalid/mangaplus.jar",
            "iconUrl": "",
            "isNsfw": false,
            "repoUrl": "$repoUrl",
            "repoName": "Keiyoushi"
          },
          {
            "pkgName": "eu.kanade.tachiyomi.extension.en.weebcentral",
            "name": "Weeb Central",
            "lang": "en",
            "versionName": "1.6.19",
            "versionCode": 19,
            "libVersion": "1.6",
            "apkUrl": "https://example.invalid/weebcentral.apk",
            "jarUrl": "https://example.invalid/weebcentral.jar",
            "iconUrl": "",
            "isNsfw": false,
            "repoUrl": "$repoUrl",
            "repoName": "Keiyoushi"
          },
          {
            "pkgName": "eu.kanade.tachiyomi.extension.all.xkcd",
            "name": "xkcd",
            "lang": "all",
            "versionName": "1.6.2",
            "versionCode": 2,
            "libVersion": "1.6",
            "apkUrl": "https://example.invalid/xkcd.apk",
            "jarUrl": "https://example.invalid/xkcd.jar",
            "iconUrl": "",
            "isNsfw": false,
            "repoUrl": "$repoUrl",
            "repoName": "Keiyoushi"
          },
          {
            "pkgName": "eu.kanade.tachiyomi.extension.en.dynastyscans",
            "name": "Dynasty Scans",
            "lang": "en",
            "versionName": "1.6.14",
            "versionCode": 14,
            "libVersion": "1.6",
            "apkUrl": "https://example.invalid/dynasty.apk",
            "jarUrl": "https://example.invalid/dynasty.jar",
            "iconUrl": "",
            "isNsfw": false,
            "repoUrl": "$repoUrl",
            "repoName": "Keiyoushi"
          }
        ]
        """.trimIndent(),
    )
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

private fun generateTwoColumnPaperPdf(file: File) {
    file.parentFile?.mkdirs()
    PDDocument().use { doc ->
        val bold = PDType1Font(Standard14Fonts.FontName.TIMES_BOLD)
        val serif = PDType1Font(Standard14Fonts.FontName.TIMES_ROMAN)
        val italic = PDType1Font(Standard14Fonts.FontName.TIMES_ITALIC)
        val sans = PDType1Font(Standard14Fonts.FontName.HELVETICA)

        val col1Lines = listOf(
            "1. Introduction",
            "Dividing dense two-column manuscripts into",
            "four sequential column quadrants increases",
            "legibility on both phones and wide monitors.",
            "Readers follow the left column from top to",
            "bottom before moving smoothly to column two.",
            "",
            "2. Highlighting Architecture",
            "Persistent local highlights survive zooms,",
            "themes, and quadrant projection without blur.",
            "Normalized coordinates stay aligned even when",
            "white margins are automatically trimmed.",
            "",
            "3. Column Flow & Overlap",
            "Each page splits into parts 1 and 2 on the",
            "left column, then parts 3 and 4 on the right.",
            "Midline overlap ensures no single line of",
            "body text is ever sliced horizontally in half.",
            "Readers can focus on dense mathematical proofs",
            "and footnotes without constant pinch-panning.",
            "",
            "4. Experimental Setup",
            "We tested 120 IEEE and arXiv manuscripts with",
            "varying margin sizes, equations, and figures.",
            "All four parts rendered natively at crisp 1:1",
            "display pixel resolution via PDFium hinting.",
            "User study participants reported significantly",
            "lower eye strain across 45-minute sessions.",
        )

        val col2Lines = listOf(
            "5. Adaptive Midline Handling",
            "A small overlap across the vertical midline",
            "prevents lines from being clipped across",
            "turns when reading long continuous columns.",
            "Column gutters remain cleanly separated so",
            "adjacent paragraphs never distract the eye.",
            "",
            "6. Zotero-Style Metadata Import",
            "Local PDFs frequently ship with empty or",
            "placeholder Info dictionaries such as Word",
            "draft filenames or raw arXiv identifiers.",
            "Inspecting XMP dc:title and first-page title",
            "typography recovers clean bibliographic titles",
            "while falling back to filenames when needed.",
            "",
            "7. Persistent Local Annotations",
            "Users pick any highlighter hue from six",
            "curated presets or a full HSV color palette",
            "directly inside reader settings while reading.",
            "Highlights blend via Multiply on light pages",
            "so dark serif stems stay razor sharp, and",
            "switch to gentle translucent ink in dark mode.",
            "",
            "8. Conclusion",
            "Combining column-quadrant pagination, local",
            "persistent highlights, and smart title import",
            "turns Dandelion Reader into a calm workspace",
            "for daily scientific literature review.",
        )

        repeat(2) { pageIdx ->
            val page = PDPage(PDRectangle.LETTER) // 612 x 792
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                // Header
                cs.beginText()
                cs.setFont(sans, 7.5f)
                cs.newLineAtOffset(54f, 756f)
                cs.showText("PROCEEDINGS OF QUIET INTERFACES · VOL. 12 · PAGE ${pageIdx + 1}")
                cs.endText()

                if (pageIdx == 0) {
                    cs.beginText()
                    cs.setFont(bold, 18f)
                    cs.newLineAtOffset(54f, 718f)
                    cs.showText("Adaptive Four-Quadrant Scientific Reading")
                    cs.endText()

                    cs.beginText()
                    cs.setFont(italic, 10.5f)
                    cs.newLineAtOffset(54f, 694f)
                    cs.showText("Elena Vance, Marcus Chen — Laboratory for Digital Typography")
                    cs.endText()
                }

                val startY = if (pageIdx == 0) 648f else 712f
                val step = 20f
                var y1 = startY
                for (line in col1Lines) {
                    if (y1 < 56f) break
                    if (line.isNotEmpty()) {
                        val isHeading = line[0].isDigit() && line.contains(". ")
                        cs.beginText()
                        cs.setFont(if (isHeading) bold else serif, if (isHeading) 11.5f else 10.5f)
                        cs.newLineAtOffset(54f, y1)
                        cs.showText(line)
                        cs.endText()
                    }
                    y1 -= step
                }

                var y2 = startY
                for (line in col2Lines) {
                    if (y2 < 56f) break
                    if (line.isNotEmpty()) {
                        val isHeading = line[0].isDigit() && line.contains(". ")
                        cs.beginText()
                        cs.setFont(if (isHeading) bold else serif, if (isHeading) 11.5f else 10.5f)
                        cs.newLineAtOffset(324f, y2)
                        cs.showText(line)
                        cs.endText()
                    }
                    y2 -= step
                }

                // Footer page number
                cs.beginText()
                cs.setFont(sans, 8.5f)
                cs.newLineAtOffset(302f, 34f)
                cs.showText("${pageIdx + 1}")
                cs.endText()
            }
        }
        doc.save(file)
    }
}

private fun generateShowcaseEpub(file: File) {
    file.parentFile?.mkdirs()
    java.util.zip.ZipOutputStream(file.outputStream()).use { zos ->
        fun add(name: String, content: String) {
            zos.putNextEntry(java.util.zip.ZipEntry(name))
            zos.write(content.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        add("mimetype", "application/epub+zip")
        add(
            "META-INF/container.xml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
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
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>Botanical Essays</dc:title>
                <dc:creator>Clara Lindqvist</dc:creator>
                <dc:language>en</dc:language>
              </metadata>
              <manifest>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                <item id="ch3" href="ch3.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="ch1"/>
                <itemref idref="ch2"/>
                <itemref idref="ch3"/>
              </spine>
            </package>
            """.trimIndent(),
        )
        add(
            "OEBPS/nav.xhtml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <body>
                <nav epub:type="toc">
                  <ol>
                    <li><a href="ch1.xhtml">Chapter 1 · Morning Air</a>
                      <ol>
                        <li><a href="ch1.xhtml#ridge">The Northern Ridge</a></li>
                        <li><a href="ch1.xhtml#notes">Field Notes</a></li>
                      </ol>
                    </li>
                    <li><a href="ch2.xhtml">Chapter 2 · Seed Flight</a></li>
                    <li><a href="ch3.xhtml">Chapter 3 · Winter Index</a></li>
                  </ol>
                </nav>
              </body>
            </html>
            """.trimIndent(),
        )
        add(
            "OEBPS/ch1.xhtml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <body>
                <h1>Chapter 1 · Morning Air</h1>
                <p>Across the quiet northern valley, morning mist lifts slowly from the tall meadow grass. Every leaf holds a bead of cool dew that catches the first amber light breaking over the granite ridge.<a epub:type="noteref" href="ch3.xhtml#fn1"><sup>1</sup></a></p>
                <p>For decades, amateur botanists carried slim pocket notebooks along these trails, recording bloom dates, soil moisture, and the shifting arrival of migratory pollinators. Their observations form an unbroken record of patience and attention.</p>
                <blockquote id="ridge"><p>To read a meadow well is to slow down until the smallest movement becomes legible—the tilt of a dandelion stem, the drift of a single seed on a warm updraft.</p></blockquote>
                <h2 id="notes">Field Observations</h2>
                <p>When wind speed drops below four knots, seed dispersal remains localized within ten meters of the parent rosette. Once midday thermals rise across the sunlit slope, however, buoyant pappus filaments climb hundreds of meters into the valley air.</p>
                <ul>
                  <li><strong>Altitude band:</strong> 940m to 1,420m along south-facing limestone ledges.</li>
                  <li><strong>Primary flowering:</strong> Late April through early June, with a quiet secondary bloom in September.</li>
                  <li><strong>Companion flora:</strong> Wild thyme, alpine clover, and silver birch saplings.</li>
                </ul>
                <p>In the afternoon, light softens across the pasture and long shadows sketch geometric divisions across the gravel path. Pages turn without haste when typography, margin, and line measure work in harmony.</p>
                <p>By dusk, the wind settles once more into the pines. The notebook closes, marking both the end of a walk and the promise of returning with fresh eyes at dawn.</p>
                <p>Good book design disappears behind the reading experience. Generous margins frame the text block, headings keep company with the lines that follow them, and footnotes remain a tap away without pulling you out of the chapter.</p>
              </body>
            </html>
            """.trimIndent(),
        )
        add(
            "OEBPS/ch2.xhtml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <body>
                <h1>Chapter 2 · Seed Flight</h1>
                <p>A dandelion seed travels lightly, suspended beneath a ring of delicate filaments that generate a stable vortex ring in midair.</p>
              </body>
            </html>
            """.trimIndent(),
        )
        add(
            "OEBPS/ch3.xhtml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <body>
                <h1>Chapter 3 · Winter Index</h1>
                <aside id="fn1" epub:type="footnote"><p>Recorded on May 14 along the northern watershed trail, elevation 1,180m.</p></aside>
              </body>
            </html>
            """.trimIndent(),
        )
    }
}

private fun generateRealisticAcademicPaperPdf(file: File) {
    file.parentFile?.mkdirs()
    PDDocument().use { doc ->
        // Intentionally leave PDF Info Title/Author empty to exercise real first-page metadata extraction!
        val page = PDPage(PDRectangle.LETTER)
        doc.addPage(page)
        val bold = PDType1Font(Standard14Fonts.FontName.TIMES_BOLD)
        val serif = PDType1Font(Standard14Fonts.FontName.TIMES_ROMAN)
        val italic = PDType1Font(Standard14Fonts.FontName.TIMES_ITALIC)
        val sans = PDType1Font(Standard14Fonts.FontName.HELVETICA)

        PDPageContentStream(doc, page).use { cs ->
            cs.beginText()
            cs.setFont(sans, 8.5f)
            cs.newLineAtOffset(72f, 756f)
            cs.showText("Published as a conference paper at ICLR 2026")
            cs.endText()

            cs.beginText()
            cs.setFont(bold, 18f)
            cs.newLineAtOffset(72f, 718f)
            cs.showText("Sparse Attention Routing for Long-Context")
            cs.endText()
            cs.beginText()
            cs.setFont(bold, 18f)
            cs.newLineAtOffset(72f, 695f)
            cs.showText("Scientific Document Understanding")
            cs.endText()

            cs.beginText()
            cs.setFont(bold, 11f)
            cs.newLineAtOffset(72f, 662f)
            cs.showText("Ashish Vaswani")
            cs.endText()
            cs.beginText()
            cs.setFont(serif, 7f)
            cs.newLineAtOffset(152f, 666f)
            cs.showText("1*")
            cs.endText()

            cs.beginText()
            cs.setFont(bold, 11f)
            cs.newLineAtOffset(238f, 662f)
            cs.showText("Noam Shazeer")
            cs.endText()
            cs.beginText()
            cs.setFont(serif, 7f)
            cs.newLineAtOffset(312f, 666f)
            cs.showText("1*")
            cs.endText()

            cs.beginText()
            cs.setFont(bold, 11f)
            cs.newLineAtOffset(396f, 662f)
            cs.showText("Aidan N. Gomez")
            cs.endText()

            cs.beginText()
            cs.setFont(italic, 9.5f)
            cs.newLineAtOffset(72f, 646f)
            cs.showText("Google DeepMind     University of Toronto")
            cs.endText()

            cs.beginText()
            cs.setFont(bold, 11f)
            cs.newLineAtOffset(72f, 610f)
            cs.showText("Abstract")
            cs.endText()

            val absLines = listOf(
                "Understanding long scientific manuscripts requires capturing hierarchical citation",
                "structures, mathematical notation, and dense two-column typography without losing",
                "fine-grained structural signals. We introduce a sparse attention routing mechanism",
                "that reduces memory footprint by 4x while improving theorem and reference retrieval",
                "accuracy across twelve benchmark scientific corpora.",
            )
            var y = 592f
            for (l in absLines) {
                cs.beginText()
                cs.setFont(serif, 10.5f)
                cs.newLineAtOffset(72f, y)
                cs.showText(l)
                cs.endText()
                y -= 15f
            }

            cs.beginText()
            cs.setFont(italic, 9.5f)
            cs.newLineAtOffset(72f, y - 6f)
            cs.showText("Keywords: Sparse Attention, Scientific NLP, Transformers, Long Context")
            cs.endText()

            var bodyY = y - 30f
            val col1 = listOf(
                "1. Introduction",
                "Modern scientific literature expands",
                "by millions of papers every year across",
                "physics, computer science, and biology.",
                "Standard dense attention scales",
                "quadratically with context length and",
                "degrades across long proof chains where",
                "definitions precede theorems by pages.",
                "",
                "2. Routing Architecture",
                "Our sparse routing layer preserves",
                "local typographic coherence while",
                "indexing cross-references with sub-",
                "linear memory overhead and exact",
                "grounding for technical figures.",
                "",
                "3. Implementation Details",
                "Block-sparse attention kernels operate",
                "directly over section hierarchy tokens",
                "without materializing dense quadratic",
                "matrices during long-document passes.",
            )
            val col2 = listOf(
                "4. Experimental Results",
                "Across twelve scholarly benchmarks,",
                "sparse routing improves multi-hop",
                "theorem retrieval by 9.4 points while",
                "cutting peak memory usage by 74%.",
                "Human evaluators also preferred its",
                "extracted summaries on dense IEEE",
                "and arXiv manuscripts.",
                "",
                "5. Ablation Studies",
                "Removing typographic hierarchy signals",
                "reduces citation recall by 6.2 points,",
                "confirming that layout structure aids",
                "cross-section scientific reasoning.",
                "",
                "6. Conclusion",
                "Structured typographic awareness turns",
                "long-context scientific readers into",
                "fast, calm research companions for",
                "daily scientific literature review.",
            )
            var y1 = bodyY
            for (l in col1) {
                if (y1 < 56f) break
                if (l.isNotEmpty()) {
                    val isH = l[0].isDigit() && l.contains(". ")
                    cs.beginText()
                    cs.setFont(if (isH) bold else serif, if (isH) 11f else 10f)
                    cs.newLineAtOffset(72f, y1)
                    cs.showText(l)
                    cs.endText()
                }
                y1 -= 16f
            }
            var y2 = bodyY
            for (l in col2) {
                if (y2 < 56f) break
                if (l.isNotEmpty()) {
                    val isH = l[0].isDigit() && l.contains(". ")
                    cs.beginText()
                    cs.setFont(if (isH) bold else serif, if (isH) 11f else 10f)
                    cs.newLineAtOffset(322f, y2)
                    cs.showText(l)
                    cs.endText()
                }
                y2 -= 16f
            }
        }
        doc.save(file)
    }
}
