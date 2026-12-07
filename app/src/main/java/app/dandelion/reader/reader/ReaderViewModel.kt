package app.dandelion.reader.reader

import android.app.Application
import android.graphics.PointF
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
    val searchQuery = MutableStateFlow("")
    val searching = MutableStateFlow(false)
    val searchMatches = MutableStateFlow<List<PdfSearchMatch>>(emptyList())
    val activeMatchIndex = MutableStateFlow(-1)
    val jumpMatch = MutableStateFlow<PdfSearchMatch?>(null)
    val selection = MutableStateFlow<PdfSelection?>(null)
    val preferences = app.preferences.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())
    private var clock = 0L
    private var searchJob: Job? = null
    private var selectionJob: Job? = null

    init {
        viewModelScope.launch {
            app.initialized.await()
            var opened: PdfEngine? = null
            try {
                val book = app.repository.dao.book(id) ?: throw IllegalArgumentException("This book is no longer in your library.")
                val file = app.repository.localPdf(id) ?: throw IllegalArgumentException("Download this PDF again to read it.")
                val old = app.repository.dao.progress(id)
                clock = maxOf(clock, old?.lastRead ?: 0)
                val prefs = app.preferences.values.first()
                val preferred = old?.mode ?: prefs.mode
                val initialPage = (old?.page ?: 0).coerceAtLeast(0)
                val engine = try { PdfEngine.open(file, app, initialPage, prefs.cropMargins) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { app.repository.invalidatePdf(id); throw e }
                opened = engine
                ensureActive()
                mode.value = preferred
                progress.value = (old ?: ReadingProgress(id, mode = preferred)).copy(
                    page = initialPage.coerceIn(engine.pages.indices), pageCount = engine.pages.size,
                    offset = (old?.offset ?: 0f).coerceIn(0f, 1f), started = true, lastRead = nextTime(),
                )
                engine.onError = { pageError.value = true }
                document.value = ReaderDocument(book, engine)
                opened = null
                persist()
                launch(Dispatchers.IO) {
                    val entries = PdfDocumentTools.readOutline(file, engine.pages.size, app)
                    toc.value = entries
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                error.value = when (e) {
                    is SecurityException -> "This PDF is password-protected or uses unsupported security."
                    is IllegalArgumentException -> e.message ?: "This PDF could not be opened."
                    else -> "This PDF could not be opened. Remove its download and try again."
                }
            } finally { opened?.close() }
        }
    }

    private fun nextTime(): Long = maxOf(System.currentTimeMillis(), clock + 1).also { clock = it }

    fun position(anchor: ReadingAnchor, count: Int, finished: Boolean) {
        val old = progress.value
        progress.value = old.copy(page = anchor.page.coerceIn(0, (count - 1).coerceAtLeast(0)), offset = anchor.fraction.coerceIn(0f, 1f),
            pageCount = count, mode = mode.value, started = true, finished = old.finished || finished, lastRead = nextTime())
        // Page turns are durable immediately; intra-page motion is limited by the surface to 2.5 Hz.
        persist()
    }

    fun changeMode(value: ReadingMode, anchor: ReadingAnchor?) {
        if (mode.value == value) return
        mode.value = value
        progress.value = progress.value.copy(mode = value, page = anchor?.page ?: progress.value.page,
            offset = anchor?.fraction ?: progress.value.offset, lastRead = nextTime())
        persist()
        viewModelScope.launch { app.preferences.mode(value) }
    }

    fun search(query: String) {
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
    override fun onCleared() { searchJob?.cancel(); selectionJob?.cancel(); persist(); document.value?.engine?.close() }
}
