package app.dandelion.reader.reader

import android.app.Application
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
    val preferences = app.preferences.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())
    private var clock = 0L

    init {
        viewModelScope.launch {
            app.initialized.await()
            var opened: PdfEngine? = null
            try {
                val book = app.repository.dao.book(id) ?: throw IllegalArgumentException("This book is no longer in your library.")
                val file = app.repository.localPdf(id) ?: throw IllegalArgumentException("Download this PDF again to read it.")
                val old = app.repository.dao.progress(id)
                clock = maxOf(clock, old?.lastRead ?: 0)
                val preferred = old?.mode ?: app.preferences.values.first().mode
                val engine = try { PdfEngine.open(file) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { app.repository.invalidatePdf(id); throw e }
                opened = engine
                ensureActive()
                mode.value = preferred
                progress.value = (old ?: ReadingProgress(id, mode = preferred)).copy(
                    page = (old?.page ?: 0).coerceIn(engine.pages.indices), pageCount = engine.pages.size,
                    offset = (old?.offset ?: 0f).coerceIn(0f, 1f), started = true, lastRead = nextTime(),
                )
                engine.onError = { pageError.value = true }
                document.value = ReaderDocument(book, engine)
                opened = null
                persist()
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
    fun persist() {
        if (!progress.value.started || progress.value.pageCount <= 0) return
        app.repository.saveProgress(progress.value)
    }
    override fun onCleared() { persist(); document.value?.engine?.close() }
}
