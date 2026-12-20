package app.dandelion.reader.reader

import android.app.Application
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
import app.dandelion.reader.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

data class ReaderDocument(val book: BookEntity, val engine: PdfEngine)

class ReaderViewModel(application: Application, saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as DandelionApplication
    private val id: String = saved.get<String>("bookId").orEmpty()
    val document = MutableStateFlow<ReaderDocument?>(null)
    val progress = MutableStateFlow(ReadingProgress(id, started = false))
    val mode = MutableStateFlow(ReadingMode.CONTINUOUS)
    val error = MutableStateFlow<String?>(null)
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
    val bookmarks = app.repository.dao.observeBookmarks(id)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val preferences = app.preferences.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())
    private var clock = 0L
    private var searchJob: Job? = null
    private var selectionJob: Job? = null
    private var linkPrefetchJob: Job? = null

    // Reading session tracking (active foreground time only).
    private var sessionRowId: Long = 0L
    private var sessionWallStart: Long = 0L
    private var activeStartElapsed: Long = 0L
    private var accumulatedActiveMs: Long = 0L
    private var sessionStartPage: Int = -1
    private var sessionLastPage: Int = -1
    private val visitedPages = HashSet<Int>()

    init {
        viewModelScope.launch {
            snapshotFlow { searchState.text.toString() }
                .distinctUntilChanged()
                .drop(1)
                .collect { text ->
                    if (searchQuery.value != text) performSearch(text)
                }
        }
        viewModelScope.launch {
            app.initialized.await()
            var opened: PdfEngine? = null
            try {
                val prepared = app.pdfPrewarmer.takeOrOpen(id)
                val book = prepared.book
                val file = prepared.file
                val old = prepared.oldProgress
                val preferred = prepared.preferredMode
                val engine = prepared.engine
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
                document.value = ReaderDocument(book, engine)
                opened = null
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
                error.value = when (e) {
                    is SecurityException -> "This PDF is password-protected or uses unsupported security."
                    is IllegalArgumentException -> e.message ?: "This PDF could not be opened."
                    else -> "This PDF could not be opened. Remove its download and try again."
                }
            } finally {
                opened?.close()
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
        val doc = document.value ?: return
        startSessionIfNeeded(progress.value.page.coerceIn(doc.engine.pages.indices))
    }

    fun onBackground() {
        if (activeStartElapsed > 0L) {
            accumulatedActiveMs += (SystemClock.elapsedRealtime() - activeStartElapsed).coerceAtLeast(0L)
            activeStartElapsed = 0L
        }
        flushSession()
    }

    private fun flushSession() {
        val doc = document.value ?: return
        val liveElapsed = if (activeStartElapsed > 0L) (SystemClock.elapsedRealtime() - activeStartElapsed).coerceAtLeast(0L) else 0L
        val totalMs = accumulatedActiveMs + liveElapsed
        val pagesCount = visitedPages.size
        if (totalMs < 10_000L && !(pagesCount >= 2 && totalMs >= 5_000L)) return
        val now = System.currentTimeMillis()
        val startedAt = if (sessionWallStart > 0L) sessionWallStart else (now - totalMs)
        val startPage = if (sessionStartPage >= 0) sessionStartPage else progress.value.page
        val endPage = if (sessionLastPage >= 0) sessionLastPage else progress.value.page
        val entry = ReadingSessionEntity(
            id = sessionRowId,
            bookId = doc.book.id,
            bookTitle = doc.book.title,
            startedAt = startedAt,
            endedAt = now,
            durationMs = totalMs,
            pagesRead = pagesCount.coerceAtLeast(1),
            startPage = startPage,
            endPage = endPage,
            dayKey = localDayKey(now),
        )
        app.applicationScope.launch {
            runCatching {
                val savedId = app.repository.saveReadingSession(entry)
                if (sessionRowId == 0L) sessionRowId = savedId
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

    fun position(anchor: ReadingAnchor, count: Int, finished: Boolean) {
        val old = progress.value
        val page = anchor.page.coerceIn(0, (count - 1).coerceAtLeast(0))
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
        if (page != old.page) prefetchLinksAround(page)
        // Page turns are durable immediately; intra-page motion is limited by the surface to 2.5 Hz.
        persist()
    }

    fun recordReturnPoint(anchor: ReadingAnchor) {
        returnAnchor.value = anchor
    }

    fun clearReturnPoint() {
        returnAnchor.value = null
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

    fun setKeepAwake(enabled: Boolean) {
        viewModelScope.launch { app.preferences.keepAwake(enabled) }
    }

    fun setDoublePageLandscape(enabled: Boolean) {
        viewModelScope.launch { app.preferences.pdfDoublePageLandscape(enabled) }
    }

    fun setDoublePageRtl(enabled: Boolean) {
        viewModelScope.launch { app.preferences.pdfDoublePageRtl(enabled) }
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
            searching.value = true
            searchMatches.value = emptyList()
            activeMatchIndex.value = -1
            var jumped = false
            try {
                val results = engine.searchText(trimmed) { batch ->
                    searchMatches.value = batch
                    if (!jumped && batch.isNotEmpty()) {
                        val firstIdx = batch.indexOfFirst { it.page >= currentPage }.takeIf { it >= 0 } ?: 0
                        activeMatchIndex.value = firstIdx
                        jumpMatch.value = batch[firstIdx]
                        jumped = true
                    }
                }
                searchMatches.value = results
                if (results.isEmpty()) {
                    activeMatchIndex.value = -1
                } else if (!jumped) {
                    val firstIdx = results.indexOfFirst { it.page >= currentPage }.takeIf { it >= 0 } ?: 0
                    activeMatchIndex.value = firstIdx
                    jumpMatch.value = results[firstIdx]
                }
            } finally {
                searching.value = false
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

    fun persist() {
        if (!progress.value.started || progress.value.pageCount <= 0) return
        app.repository.saveProgress(progress.value)
    }

    override fun onCleared() {
        searchJob?.cancel()
        selectionJob?.cancel()
        linkPrefetchJob?.cancel()
        onBackground()
        persist()
        document.value?.engine?.let { engine ->
            app.pdfPrewarmer.retainWarm(id, engine)
        }
    }
}
