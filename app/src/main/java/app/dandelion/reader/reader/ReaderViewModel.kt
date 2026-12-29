package app.dandelion.reader.reader

import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.PointF
import android.os.SystemClock
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.ai.OpenRouterConfig
import app.dandelion.reader.ai.ReaderAiController
import app.dandelion.reader.ai.ReaderAiState
import app.dandelion.reader.data.*
import app.dandelion.reader.epub.EpubBook
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.tts.EpubReadAloudExtractor
import app.dandelion.reader.tts.ReadAloudController
import app.dandelion.reader.tts.ReadAloudState
import app.dandelion.reader.tts.SupertonicVoice
import app.dandelion.reader.tts.TtsLanguageMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.atomic.AtomicLong

data class ReaderDocument(val book: BookEntity, val engine: PdfEngine)
data class EpubReaderDocument(val book: BookEntity, val epub: EpubBook)

class ReaderViewModel(application: Application, saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as DandelionApplication
    private val id: String = saved.get<String>("bookId").orEmpty()
    private val comicFilePath: String? = saved.get<String>("comicFilePath")?.takeIf { it.isNotBlank() }
    private val comicMangaChapterId: String? = saved.get<String>("mangaChapterId")?.takeIf { it.isNotBlank() }
    private val comicTitleOverride: String? = saved.get<String>("comicTitle")?.takeIf { it.isNotBlank() }
    private val comicAuthorOverride: String? = saved.get<String>("comicAuthor")?.takeIf { it.isNotBlank() }
    val document = MutableStateFlow<ReaderDocument?>(null)
    val epubDocument = MutableStateFlow<EpubReaderDocument?>(null)
    val progress = MutableStateFlow(ReadingProgress(id, started = false))
    val mode = MutableStateFlow(ReadingMode.CONTINUOUS)
    val error = MutableStateFlow<String?>(null)
    val passwordRequired = MutableStateFlow(false)
    val passwordError = MutableStateFlow<String?>(null)
    val unlocking = MutableStateFlow(false)
    val bookTitle = MutableStateFlow("")
    val pageError = MutableStateFlow(false)
    val toc = MutableStateFlow<List<TocEntry>>(emptyList())
    val searchState = TextFieldState()
    val searchQuery = MutableStateFlow("")
    val searching = MutableStateFlow(false)
    val searchMatches = MutableStateFlow<List<PdfSearchMatch>>(emptyList())
    val activeMatchIndex = MutableStateFlow(-1)
    val jumpMatch = MutableStateFlow<PdfSearchMatch?>(null)
    val selection = MutableStateFlow<PdfSelection?>(null)
    val returnAnchor = MutableStateFlow<ReadingAnchor?>(null)
    private var returnTargetPage: Int? = null
    val bookmarks = app.repository.dao.observeBookmarks(id)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val highlights = app.repository.dao.observeHighlights(id)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val drawings = app.repository.dao.observeDrawings(id)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val preferences = app.preferences.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())
    val openRouterConfig = app.openRouterStore.config
    private val aiControllerFlow = MutableStateFlow(
        ReaderAiController(scope = viewModelScope, bookTitle = ""),
    )
    @OptIn(ExperimentalCoroutinesApi::class)
    val aiState: StateFlow<ReaderAiState> = aiControllerFlow
        .flatMapLatest { it.state }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReaderAiState())
    val aiController: ReaderAiController get() = aiControllerFlow.value
    private val readAloudAudioSink = AndroidAudioSink()
    private val _readAloudPageRequest = MutableStateFlow<Int?>(null)
    val readAloudPageRequest: StateFlow<Int?> = _readAloudPageRequest.asStateFlow()
    private val readAloudControllerFlow = MutableStateFlow(
        ReadAloudController(
            scope = viewModelScope,
            modelManager = app.ttsModelManager,
            audioSink = readAloudAudioSink,
            totalPagesProvider = { progress.value.pageCount },
            pageTextProvider = { extractPageTextForReadAloud(it) },
            onPageOrSectionChanged = { _readAloudPageRequest.value = it },
        ),
    )
    @OptIn(ExperimentalCoroutinesApi::class)
    val readAloudState: StateFlow<ReadAloudState> = readAloudControllerFlow
        .flatMapLatest { it.state }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReadAloudState(modelState = app.ttsModelManager.refreshState()))
    val readAloudController: ReadAloudController get() = readAloudControllerFlow.value
    private var currentPdfFile: File? = null
    private var currentPdfPassword: String? = null
    private var clock = 0L
    private var openJob: Job? = null
    private var searchJob: Job? = null
    private val searchGeneration = AtomicLong(0L)
    private var selectionJob: Job? = null
    private var linkPrefetchJob: Job? = null
    private val sessionFlushMutex = Mutex()
    private var unregisterMemoryListener: (() -> Unit)? = null

    // Reading session tracking (active foreground time only).
    @Volatile private var sessionRowId: Long = 0L
    private var lastFlushedDurationMs: Long = -1L
    private var lastFlushedPagesCount: Int = -1
    private var sessionWallStart: Long = 0L
    private var activeStartElapsed: Long = 0L
    private var accumulatedActiveMs: Long = 0L
    private var sessionStartPage: Int = -1
    private var sessionLastPage: Int = -1
    private val visitedPages = HashSet<Int>()

    init {
        unregisterMemoryListener = app.registerMemoryTrimListener { level ->
            val engine = document.value?.engine ?: return@registerMemoryTrimListener
            @Suppress("DEPRECATION")
            when {
                level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> engine.trimMemory(0.25f)
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> engine.trimMemory(0.5f)
            }
        }
        viewModelScope.launch {
            snapshotFlow { searchState.text.toString() }
                .distinctUntilChanged()
                .drop(1)
                .collect { text ->
                    if (searchQuery.value != text) performSearch(text)
                }
        }
        openDocument(password = null)
    }

    fun unlockWithPassword(password: String) {
        if (unlocking.value) return
        passwordError.value = null
        openDocument(password = password)
    }

    private fun openDocument(password: String?) {
        openJob?.cancel()
        openJob = viewModelScope.launch {
            if (password != null) unlocking.value = true
            app.initialized.await()
            if (bookTitle.value.isBlank()) {
                val initialTitle = comicTitleOverride ?: withContext(Dispatchers.IO) { app.repository.dao.book(id)?.title }
                initialTitle?.let { bookTitle.value = it }
            }
            var opened: PdfEngine? = null
            var openedEpub: EpubBook? = null
            try {
                val localFile = comicFilePath?.let(::File)?.takeIf { it.isFile }
                    ?: withContext(Dispatchers.IO) { app.repository.localPdf(id) }
                if (localFile != null && BookFormat.fromPath(localFile.path) == BookFormat.EPUB) {
                    val book = if (comicFilePath != null) {
                        BookEntity(
                            id = id,
                            libraryKey = LOCAL_COMIC_SERVER_ID,
                            remoteId = id,
                            title = comicTitleOverride ?: localFile.nameWithoutExtension,
                            authors = listOfNotNull(comicAuthorOverride),
                            formats = listOf("EPUB"),
                        )
                    } else {
                        withContext(Dispatchers.IO) { app.repository.dao.book(id) }
                            ?: throw IllegalArgumentException("This book is no longer in your library.")
                    }
                    val old = withContext(Dispatchers.IO) { app.repository.dao.progress(id) }
                    val prefs = app.preferences.values.first()
                    val epub = withContext(Dispatchers.IO) { EpubBook.open(localFile) }
                    openedEpub = epub
                    ensureActive()
                    bookTitle.value = book.title
                    clock = maxOf(clock, old?.lastRead ?: 0)
                    val preferred = old?.mode ?: prefs.mode
                    val clampedSection = (old?.page ?: 0).coerceIn(0, (epub.sectionCount - 1).coerceAtLeast(0))
                    mode.value = preferred
                    progress.value = (old ?: ReadingProgress(id, mode = preferred)).copy(
                        page = clampedSection,
                        pageCount = epub.sectionCount,
                        offset = (old?.offset ?: 0f).coerceIn(0f, 1f),
                        started = true,
                        lastRead = nextTime(),
                    )
                    toc.value = epub.toc.map { TocEntry(it.label, it.section, it.depth) }
                    passwordRequired.value = false
                    passwordError.value = null
                    error.value = null
                    currentPdfFile = null
                    currentPdfPassword = null
                    aiControllerFlow.value.resetContext()
                    aiControllerFlow.value = ReaderAiController(
                        scope = viewModelScope,
                        bookTitle = book.title,
                        bookAuthor = book.author,
                        totalPages = epub.sectionCount,
                        isEpub = true,
                    )
                    epubDocument.value = EpubReaderDocument(book, epub)
                    openedEpub = null
                    recreateReadAloudController(
                        bookLanguageHint = book.language,
                        prefs = prefs,
                    )
                    startSessionIfNeeded(clampedSection)
                    persist()
                    return@launch
                }
                val prepared = app.pdfPrewarmer.takeOrOpen(id, password = password)
                val book = prepared.book
                val file = prepared.file
                val old = prepared.oldProgress
                val preferred = prepared.preferredMode
                val engine = prepared.engine
                bookTitle.value = book.title
                clock = maxOf(clock, old?.lastRead ?: 0)
                opened = engine
                ensureActive()
                val clampedPage = prepared.initialPage.coerceIn(engine.pages.indices)
                mode.value = preferred
                progress.value = (old ?: ReadingProgress(id, mode = preferred)).copy(
                    page = clampedPage,
                    pageCount = engine.pages.size,
                    offset = (old?.offset ?: 0f).coerceIn(0f, 1f),
                    started = true,
                    lastRead = nextTime(),
                )
                engine.onError = { pageError.value = true }
                PdfDocumentTools.cachedOutline(file)?.let { toc.value = it }
                passwordRequired.value = false
                passwordError.value = null
                error.value = null
                currentPdfFile = file
                currentPdfPassword = password
                aiControllerFlow.value.resetContext()
                aiControllerFlow.value = ReaderAiController(
                    scope = viewModelScope,
                    bookTitle = book.title,
                    bookAuthor = book.author,
                    totalPages = engine.pages.size,
                    isEpub = false,
                )
                document.value = ReaderDocument(book, engine)
                opened = null
                recreateReadAloudController(
                    bookLanguageHint = book.language,
                    prefs = app.preferences.values.first(),
                )
                startSessionIfNeeded(clampedPage)
                persist()
                // Load cached TOC from disk immediately (~0.5ms), and defer any heavy PDFBox parsing
                // until after the first visible page render + settle window so initial framing has
                // exclusive CPU/disk/PDFium priority.
                launch(Dispatchers.IO) {
                    val diskToc = if (PdfDocumentTools.cachedOutline(file) == null) {
                        engine.diskHandle?.readToc()?.also { entries ->
                            PdfDocumentTools.putCachedOutline(file, entries)
                            toc.value = entries
                        }
                    } else null
                    val hasToc = PdfDocumentTools.cachedOutline(file) != null || diskToc != null

                    withTimeoutOrNull(1500L) { engine.firstRenderDone.await() }
                    ensureActive()
                    if (!hasToc) delay(300L)
                    ensureActive()

                    if (android.os.Build.VERSION.SDK_INT >= 35) {
                        // On API 35+, links are already extracted during PdfEngine.render() while
                        // the page is open. Only load TOC if it wasn't cached yet.
                        if (!hasToc) {
                            val entries = PdfDocumentTools.readOutline(file, engine.pages.size, app, engine.diskHandle)
                            toc.value = entries
                        }
                    } else {
                        val windowStart = (clampedPage - 2).coerceAtLeast(0)
                        val windowEnd = (clampedPage + 13).coerceAtMost(engine.pages.lastIndex)
                        val missingLinks = (windowStart..windowEnd).filter { engine.cachedLinks(it) == null }
                        if (!hasToc || missingLinks.isNotEmpty()) {
                            val (entries, linksMap) = PdfDocumentTools.readOutlineAndLinks(
                                file = file,
                                linkPages = missingLinks,
                                pageSizes = ArrayList(engine.pages),
                                pageCount = engine.pages.size,
                                context = app,
                                diskHandle = engine.diskHandle,
                            )
                            if (!hasToc) toc.value = entries
                            for ((pageIdx, links) in linksMap) {
                                engine.putCachedLinks(pageIdx, links)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is SecurityException) {
                    passwordRequired.value = true
                    passwordError.value = if (password != null) tr("Incorrect password. Try again.", "Contraseña incorrecta. Inténtalo de nuevo.") else null
                    error.value = null
                } else {
                    passwordRequired.value = false
                    error.value = when (e) {
                        is IllegalArgumentException -> e.message ?: tr("This PDF could not be opened.", "No se ha podido abrir este PDF.")
                        else -> tr("This PDF could not be opened. Remove its download and try again.", "No se ha podido abrir este PDF. Elimina la descarga e inténtalo de nuevo.")
                    }
                }
            } finally {
                unlocking.value = false
                opened?.close()
                openedEpub?.close()
            }
        }
    }

    private fun startSessionIfNeeded(page: Int) {
        if (sessionWallStart == 0L) {
            sessionWallStart = System.currentTimeMillis()
            sessionStartPage = page
            sessionLastPage = page
            visitedPages += page
        }
        if (activeStartElapsed == 0L) {
            activeStartElapsed = SystemClock.elapsedRealtime()
        }
    }

    fun onForeground() {
        val pdfDoc = document.value
        val epubDoc = epubDocument.value
        if (pdfDoc != null) {
            startSessionIfNeeded(progress.value.page.coerceIn(pdfDoc.engine.pages.indices))
        } else if (epubDoc != null) {
            startSessionIfNeeded(progress.value.page.coerceIn(0, (epubDoc.epub.sectionCount - 1).coerceAtLeast(0)))
        }
    }

    fun onBackground() {
        if (activeStartElapsed > 0L) {
            accumulatedActiveMs += (SystemClock.elapsedRealtime() - activeStartElapsed).coerceAtLeast(0L)
            activeStartElapsed = 0L
        }
        flushSession()
    }

    private fun flushSession() {
        val activeBook = document.value?.book ?: epubDocument.value?.book ?: return
        val liveElapsed = if (activeStartElapsed > 0L) (SystemClock.elapsedRealtime() - activeStartElapsed).coerceAtLeast(0L) else 0L
        val totalMs = accumulatedActiveMs + liveElapsed
        val pagesCount = visitedPages.size
        if (totalMs < 10_000L && !(pagesCount >= 2 && totalMs >= 5_000L)) return
        val now = System.currentTimeMillis()
        val startedAt = if (sessionWallStart > 0L) sessionWallStart else (now - totalMs)
        val startPage = if (sessionStartPage >= 0) sessionStartPage else progress.value.page
        val endPage = if (sessionLastPage >= 0) sessionLastPage else progress.value.page
        app.applicationScope.launch {
            sessionFlushMutex.withLock {
                if (totalMs == lastFlushedDurationMs && pagesCount == lastFlushedPagesCount && sessionRowId != 0L) {
                    return@withLock
                }
                val entry = ReadingSessionEntity(
                    id = sessionRowId,
                    bookId = activeBook.id,
                    bookTitle = activeBook.title,
                    startedAt = startedAt,
                    endedAt = now,
                    durationMs = totalMs,
                    pagesRead = pagesCount.coerceAtLeast(1),
                    startPage = startPage,
                    endPage = endPage,
                    dayKey = localDayKey(now),
                )
                runCatching {
                    val savedId = app.repository.saveReadingSession(entry)
                    if (sessionRowId == 0L) sessionRowId = savedId
                    lastFlushedDurationMs = totalMs
                    lastFlushedPagesCount = pagesCount
                }
            }
        }
    }

    private fun prefetchLinksAround(page: Int) {
        val engine = document.value?.engine ?: return
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            // Native links are already extracted during render(); only fill if missing (e.g. disk hit).
            if (engine.cachedLinks(page) != null) return
            linkPrefetchJob?.cancel()
            linkPrefetchJob = viewModelScope.launch(Dispatchers.IO) {
                runCatching { engine.prefetchLinksBatch(listOf(page)) }
            }
            return
        }
        // On API 28–34, batch-load a 16-page window whenever the current/next page is uncached
        // instead of re-opening PDFBox on every single page turn.
        val nextPage = (page + 1).coerceAtMost(engine.pages.lastIndex)
        if (engine.cachedLinks(page) != null && engine.cachedLinks(nextPage) != null) return
        linkPrefetchJob?.cancel()
        linkPrefetchJob = viewModelScope.launch(Dispatchers.IO) {
            val start = (page - 2).coerceAtLeast(0)
            val end = (page + 13).coerceAtMost(engine.pages.lastIndex)
            val targets = (start..end).filter { engine.cachedLinks(it) == null }
            if (targets.isNotEmpty()) {
                runCatching { engine.prefetchLinksBatch(targets) }
            }
        }
    }

    private fun nextTime(): Long = maxOf(System.currentTimeMillis(), clock + 1).also { clock = it }

    fun position(anchor: ReadingAnchor, count: Int, finished: Boolean, persistNow: Boolean = false) {
        val old = progress.value
        val page = anchor.page.coerceIn(0, (count - 1).coerceAtLeast(0))
        val pageChanged = page != old.page
        progress.value = old.copy(
            page = page,
            offset = anchor.fraction.coerceIn(0f, 1f),
            pageCount = count,
            mode = mode.value,
            started = true,
            finished = old.finished || finished,
            lastRead = nextTime(),
        )
        if (sessionStartPage < 0) sessionStartPage = page
        sessionLastPage = page
        visitedPages += page
        if (pageChanged) {
            prefetchLinksAround(page)
            val target = returnTargetPage
            if (target != null && page != target && returnAnchor.value != null) {
                returnAnchor.value = null
                returnTargetPage = null
            }
        }
        // Persist immediately on page turns, finish, or settled positions; avoid 2.5 Hz SQLite churn mid-fling.
        if (persistNow || pageChanged || (finished && !old.finished)) {
            persist()
        }
    }

    fun recordReturnPoint(anchor: ReadingAnchor, destinationPage: Int? = null) {
        returnAnchor.value = anchor
        returnTargetPage = destinationPage
    }

    fun clearReturnPoint() {
        returnAnchor.value = null
        returnTargetPage = null
    }

    fun changeMode(value: ReadingMode, anchor: ReadingAnchor?) {
        if (mode.value == value) return
        mode.value = value
        progress.value = progress.value.copy(
            mode = value,
            page = anchor?.page ?: progress.value.page,
            offset = anchor?.fraction ?: progress.value.offset,
            lastRead = nextTime(),
        )
        persist()
        viewModelScope.launch { app.preferences.mode(value) }
    }

    fun changePageTheme(theme: PageTheme) {
        viewModelScope.launch { app.preferences.pageTheme(theme) }
    }

    fun toggleCropMargins() {
        val next = !preferences.value.cropMargins
        viewModelScope.launch { app.preferences.cropMargins(next) }
    }

    fun setCropMargins(enabled: Boolean) {
        viewModelScope.launch { app.preferences.cropMargins(enabled) }
    }

    fun setTapZones(enabled: Boolean) {
        viewModelScope.launch { app.preferences.pdfTapZones(enabled) }
    }

    fun setDimming(alpha: Float) {
        viewModelScope.launch { app.preferences.pdfDimming(alpha) }
    }

    fun setHighlightColor(argb: Int) {
        viewModelScope.launch { app.preferences.pdfHighlightColor(argb) }
    }

    fun setDrawingColor(argb: Int) {
        viewModelScope.launch { app.preferences.pdfDrawingColor(argb) }
    }

    fun setDrawingStrokeWidth(width: Float) {
        viewModelScope.launch { app.preferences.pdfDrawingStrokeWidth(width) }
    }

    fun setTranslateSourceLang(code: String) {
        viewModelScope.launch { app.preferences.translateSourceLang(code) }
    }

    fun setTranslateTargetLang(code: String) {
        viewModelScope.launch { app.preferences.translateTargetLang(code) }
    }

    fun addDrawing(
        page: Int,
        points: List<DrawingPoint>,
        colorArgb: Int = preferences.value.pdfDrawingColor,
        strokeWidth: Float = preferences.value.pdfDrawingStrokeWidth,
        anchorFraction: Float = 0f,
    ): PdfDrawingEntity? {
        if (points.isEmpty()) return null
        val encoded = DrawingCodec.encodePoints(points)
        if (encoded == "[]") return null
        val entity = PdfDrawingEntity(
            id = java.util.UUID.randomUUID().toString(),
            bookId = id,
            page = page.coerceAtLeast(0),
            colorArgb = DrawingColors.sanitizeColor(colorArgb),
            strokeWidth = DrawingColors.sanitizeStrokeWidth(strokeWidth),
            pointsJson = encoded,
            anchorFraction = anchorFraction.coerceIn(0f, 1f),
            createdAt = System.currentTimeMillis(),
        )
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.dao.putDrawing(entity)
        }
        return entity
    }

    fun removeDrawing(drawingId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.dao.deleteDrawing(drawingId)
        }
    }

    fun undoLastDrawing(page: Int? = null) {
        val list = drawings.value
        val target = if (page != null) list.lastOrNull { it.page == page } ?: list.lastOrNull() else list.lastOrNull()
        if (target != null) {
            removeDrawing(target.id)
        }
    }

    fun addEpubHighlight(
        sectionIndex: Int,
        selectedText: String,
        colorArgb: Int = preferences.value.pdfHighlightColor,
        comment: String = "",
    ): PdfHighlightEntity? {
        val cleanText = selectedText.replace(Regex("\\s+"), " ").trim().take(1200)
        if (cleanText.isEmpty()) return null
        val entity = PdfHighlightEntity(
            id = java.util.UUID.randomUUID().toString(),
            bookId = id,
            page = sectionIndex.coerceAtLeast(0),
            colorArgb = PdfHighlightColors.sanitizeColor(colorArgb),
            text = cleanText,
            comment = comment.trim().take(2000),
            rectsJson = "[]",
            createdAt = System.currentTimeMillis(),
        )
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.dao.putHighlight(entity)
        }
        return entity
    }

    fun addHighlight(
        sel: PdfSelection,
        colorArgb: Int = preferences.value.pdfHighlightColor,
        comment: String = "",
    ): PdfHighlightEntity? {
        val engine = document.value?.engine ?: return null
        val pageSize = engine.pages.getOrNull(sel.page) ?: return null
        val w = pageSize.width.coerceAtLeast(1f)
        val h = pageSize.height.coerceAtLeast(1f)
        val normRects = sel.bounds.mapNotNull { r ->
            val l = (r.left / w).coerceIn(0f, 1f)
            val t = (r.top / h).coerceIn(0f, 1f)
            val ri = (r.right / w).coerceIn(l, 1f)
            val b = (r.bottom / h).coerceIn(t, 1f)
            if (ri - l > 0.0001f && b - t > 0.0001f) HighlightRect(l, t, ri, b) else null
        }
        if (normRects.isEmpty()) return null
        val entity = PdfHighlightEntity(
            id = java.util.UUID.randomUUID().toString(),
            bookId = id,
            page = sel.page,
            colorArgb = PdfHighlightColors.sanitizeColor(colorArgb),
            text = sel.text.replace(Regex("\\s+"), " ").trim().take(1200),
            comment = comment.trim().take(2000),
            rectsJson = PdfHighlightCodec.encodeRects(normRects),
            createdAt = System.currentTimeMillis(),
        )
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.dao.putHighlight(entity)
        }
        return entity
    }

    fun updateHighlightColor(highlightId: String, colorArgb: Int) {
        val clean = PdfHighlightColors.sanitizeColor(colorArgb)
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.dao.updateHighlightColor(highlightId, clean)
        }
    }

    fun updateHighlightComment(highlightId: String, comment: String) {
        val clean = comment.trim().take(2000)
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.dao.updateHighlightComment(highlightId, clean)
        }
    }

    fun removeHighlight(highlightId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.dao.deleteHighlight(highlightId)
        }
    }

    fun setKeepAwake(enabled: Boolean) {
        viewModelScope.launch { app.preferences.keepAwake(enabled) }
    }

    fun setDoublePageLandscape(enabled: Boolean) {
        viewModelScope.launch { app.preferences.pdfDoublePageLandscape(enabled) }
    }

    fun setDoublePageRtl(enabled: Boolean) {
        viewModelScope.launch { app.preferences.pdfDoublePageRtl(enabled) }
    }

    fun setEpubFontFamily(family: String) {
        viewModelScope.launch { app.preferences.epubFontFamily(family) }
    }

    fun setEpubFontSize(sizeSp: Float) {
        viewModelScope.launch { app.preferences.epubFontSizeSp(sizeSp) }
    }

    fun setEpubLineHeight(multiplier: Float) {
        viewModelScope.launch { app.preferences.epubLineHeight(multiplier) }
    }

    fun setEpubMargins(level: Int) {
        viewModelScope.launch { app.preferences.epubMargins(level) }
    }

    fun setEpubJustify(justify: Boolean) {
        viewModelScope.launch { app.preferences.epubJustify(justify) }
    }

    fun setTtsVoice(voice: SupertonicVoice) {
        readAloudController.setVoice(voice)
        viewModelScope.launch { app.preferences.ttsVoice(voice.id) }
    }

    fun setTtsLanguage(mode: TtsLanguageMode) {
        readAloudController.setLanguageMode(mode)
        viewModelScope.launch { app.preferences.ttsLanguage(mode.code) }
    }

    fun setTtsSpeed(speed: Float) {
        readAloudController.setSpeed(speed)
        viewModelScope.launch { app.preferences.ttsSpeed(speed) }
    }

    fun consumeReadAloudPageRequest() {
        _readAloudPageRequest.value = null
    }

    private fun recreateReadAloudController(
        bookLanguageHint: String,
        prefs: AppPreferences,
    ) {
        readAloudControllerFlow.value.stop()
        readAloudControllerFlow.value = ReadAloudController(
            scope = viewModelScope,
            modelManager = app.ttsModelManager,
            audioSink = readAloudAudioSink,
            totalPagesProvider = {
                epubDocument.value?.epub?.sectionCount
                    ?: document.value?.engine?.pages?.size
                    ?: progress.value.pageCount
            },
            pageTextProvider = { pageOrSection -> extractPageTextForReadAloud(pageOrSection) },
            onPageOrSectionChanged = { target -> _readAloudPageRequest.value = target },
            bookLanguageHint = bookLanguageHint,
            initialVoice = SupertonicVoice.fromStored(prefs.ttsVoice),
            initialLanguageMode = TtsLanguageMode.fromStored(prefs.ttsLanguage),
            initialSpeed = prefs.ttsSpeed,
        )
    }

    private fun extractPageTextForReadAloud(pageOrSection: Int): String {
        val epubDoc = epubDocument.value
        if (epubDoc != null) {
            return EpubReadAloudExtractor.extractSectionText(epubDoc.epub, pageOrSection)
        }
        val file = currentPdfFile ?: return ""
        return PdfDocumentTools.extractPageTextForReadAloud(
            file = file,
            pageIndex = pageOrSection,
            password = currentPdfPassword,
            context = app,
        )
    }

    fun toggleBookmark(visiblePages: List<Int> = listOf(progress.value.page)) {
        val pages = visiblePages.ifEmpty { listOf(progress.value.page) }.distinct()
        val currentBookmarked = bookmarks.value.mapTo(HashSet()) { it.page }
        val matching = pages.filter { it in currentBookmarked }
        viewModelScope.launch(Dispatchers.IO) {
            if (matching.isNotEmpty()) {
                matching.forEach { app.repository.dao.deleteBookmark(id, it) }
            } else {
                val targetPage = pages.first().coerceAtLeast(0)
                val label = toc.value.lastOrNull { it.page <= targetPage }?.title.orEmpty()
                app.repository.dao.putBookmark(PdfBookmarkEntity(bookId = id, page = targetPage, label = label))
            }
        }
    }

    fun removeBookmark(page: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.dao.deleteBookmark(id, page)
        }
    }

    fun search(query: String) {
        if (searchState.text.toString() != query) {
            searchState.setTextAndPlaceCursorAtEnd(query)
        }
        performSearch(query)
    }

    private fun performSearch(query: String) {
        searchQuery.value = query
        val generation = searchGeneration.incrementAndGet()
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            searching.value = false
            searchMatches.value = emptyList()
            activeMatchIndex.value = -1
            return
        }
        val engine = document.value?.engine ?: return
        val currentPage = progress.value.page
        searchJob = viewModelScope.launch {
            delay(250)
            if (searchGeneration.get() != generation) return@launch
            searching.value = true
            searchMatches.value = emptyList()
            activeMatchIndex.value = -1
            var jumped = false
            try {
                val results = engine.searchText(trimmed) { batch ->
                    if (searchGeneration.get() != generation) return@searchText
                    searchMatches.value = batch
                    if (!jumped && batch.isNotEmpty()) {
                        val firstIdx = batch.indexOfFirst { it.page >= currentPage }.takeIf { it >= 0 } ?: 0
                        activeMatchIndex.value = firstIdx
                        jumpMatch.value = batch[firstIdx]
                        jumped = true
                    }
                }
                if (searchGeneration.get() != generation) return@launch
                searchMatches.value = results
                if (results.isEmpty()) {
                    activeMatchIndex.value = -1
                } else if (!jumped) {
                    val firstIdx = results.indexOfFirst { it.page >= currentPage }.takeIf { it >= 0 } ?: 0
                    activeMatchIndex.value = firstIdx
                    jumpMatch.value = results[firstIdx]
                }
            } finally {
                if (searchGeneration.get() == generation) {
                    searching.value = false
                }
            }
        }
    }

    fun nextMatch() {
        val list = searchMatches.value
        if (list.isEmpty()) return
        val next = (activeMatchIndex.value + 1) % list.size
        activeMatchIndex.value = next
        jumpMatch.value = list[next]
    }

    fun previousMatch() {
        val list = searchMatches.value
        if (list.isEmpty()) return
        val prev = if (activeMatchIndex.value <= 0) list.lastIndex else activeMatchIndex.value - 1
        activeMatchIndex.value = prev
        jumpMatch.value = list[prev]
    }

    fun clearSearch() {
        searchGeneration.incrementAndGet()
        searchJob?.cancel()
        if (searchState.text.isNotEmpty()) {
            searchState.clearText()
        }
        searchQuery.value = ""
        searching.value = false
        searchMatches.value = emptyList()
        activeMatchIndex.value = -1
        jumpMatch.value = null
    }

    fun selectWord(page: Int, point: PointF) {
        val engine = document.value?.engine ?: return
        selectionJob?.cancel()
        selectionJob = viewModelScope.launch {
            selection.value = engine.selectWordAt(page, point)
        }
    }

    fun updateSelection(page: Int, start: PointF, end: PointF) {
        val engine = document.value?.engine ?: return
        selectionJob?.cancel()
        selectionJob = viewModelScope.launch {
            engine.selectRange(page, start, end)?.let { selection.value = it }
        }
    }

    fun clearSelection() {
        selectionJob?.cancel()
        selection.value = null
    }

    fun saveOpenRouterConfig(config: OpenRouterConfig) {
        viewModelScope.launch(Dispatchers.IO) { app.openRouterStore.save(config) }
    }

    fun clearOpenRouterConfig() {
        viewModelScope.launch(Dispatchers.IO) { app.openRouterStore.clear() }
    }

    suspend fun attachAiPages(zeroBasedPages: List<Int>): Result<Unit> {
        val epubDoc = epubDocument.value
        if (epubDoc != null) {
            return AndroidReaderPageExtractor.extractEpubChapters(epubDoc.epub, zeroBasedPages)
                .map { attachment -> aiController.addAttachment(attachment) }
        }
        val file = currentPdfFile
            ?: return Result.failure(IllegalStateException("PDF file is unavailable."))
        return AndroidReaderPageExtractor.extractPdfPages(
            context = app,
            pdfFile = file,
            zeroBasedPages = zeroBasedPages,
            password = currentPdfPassword,
        ).map { attachment -> aiController.addAttachment(attachment) }
    }

    fun persist() {
        if (!progress.value.started || progress.value.pageCount <= 0) return
        val snap = progress.value
        app.repository.saveProgress(snap)
        val mangaChId = comicMangaChapterId
        if (mangaChId != null) {
            app.applicationScope.launch(Dispatchers.IO) {
                runCatching {
                    app.mangaRepository.updateChapterProgress(
                        chapterId = mangaChId,
                        isRead = snap.finished,
                        lastPageRead = snap.page,
                    )
                }
            }
        }
    }

    override fun onCleared() {
        readAloudControllerFlow.value.dispose()
        aiControllerFlow.value.resetContext()
        unregisterMemoryListener?.invoke()
        unregisterMemoryListener = null
        openJob?.cancel()
        searchGeneration.incrementAndGet()
        searchJob?.cancel()
        selectionJob?.cancel()
        linkPrefetchJob?.cancel()
        onBackground()
        persist()
        document.value?.engine?.let { engine ->
            app.pdfPrewarmer.retainWarm(id, engine)
        }
        epubDocument.value?.epub?.let { epub ->
            runCatching { epub.close() }
        }
    }
}
