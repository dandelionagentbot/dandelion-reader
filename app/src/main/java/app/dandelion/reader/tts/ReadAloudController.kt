package app.dandelion.reader.tts

import app.dandelion.reader.epub.EpubBlock
import app.dandelion.reader.epub.EpubBook
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class ReadAloudStatus {
    IDLE,
    LOADING_ENGINE,
    SYNTHESIZING,
    PLAYING,
    PAUSED,
    ERROR,
}

data class ReadAloudState(
    val modelState: TtsModelDownloadState = TtsModelDownloadState.NotInstalled,
    val status: ReadAloudStatus = ReadAloudStatus.IDLE,
    val voice: SupertonicVoice = SupertonicVoice.DEFAULT,
    val languageMode: TtsLanguageMode = TtsLanguageMode.AUTO,
    val detectedLanguage: String = "en",
    val speed: Float = 1.10f,
    val currentPageOrSection: Int = 0,
    val totalPagesOrSections: Int = 0,
    val currentChunkIndex: Int = 0,
    val totalChunksInPage: Int = 0,
    val currentSentenceText: String = "",
    val errorMessage: String? = null,
) {
    val isActive: Boolean
        get() = status == ReadAloudStatus.LOADING_ENGINE ||
            status == ReadAloudStatus.SYNTHESIZING ||
            status == ReadAloudStatus.PLAYING ||
            status == ReadAloudStatus.PAUSED
}

/**
 * Platform audio output abstraction (Android AudioTrack / Desktop SourceDataLine).
 */
interface TtsAudioSink {
    /**
     * Plays 16-bit mono PCM at [sampleRate] Hz. Suspends until finished or cancelled.
     * While [isPaused] returns true, playback pauses cleanly without dropping remaining samples.
     */
    suspend fun playPcm16(
        samples: ShortArray,
        sampleRate: Int,
        isPaused: () -> Boolean,
    )

    fun stopImmediately()
    fun release()
}

/**
 * Shared Read Aloud playback controller with 1-sentence lookahead synthesis and automatic
 * page/chapter progression for both PDF and EPUB readers.
 */
class ReadAloudController(
    private val scope: CoroutineScope,
    private val modelManager: SupertonicModelManager,
    private val audioSink: TtsAudioSink,
    private val totalPagesProvider: () -> Int,
    private val pageTextProvider: suspend (Int) -> String,
    private val onPageOrSectionChanged: (Int) -> Unit,
    private val bookLanguageHint: String = "",
    initialVoice: SupertonicVoice = SupertonicVoice.DEFAULT,
    initialLanguageMode: TtsLanguageMode = TtsLanguageMode.AUTO,
    initialSpeed: Float = 1.10f,
    private val engineFactory: (File) -> SupertonicTtsEngine = { dir -> SupertonicTtsEngine(dir) },
) {
    private val _state = MutableStateFlow(
        ReadAloudState(
            modelState = modelManager.refreshState(),
            voice = initialVoice,
            languageMode = initialLanguageMode,
            detectedLanguage = TtsLanguageDetector.resolveLanguage(
                mode = initialLanguageMode,
                sampleText = "",
                bookLanguageHint = bookLanguageHint,
                fallbackAppLang = AppI18n.currentLanguage,
            ),
            speed = initialSpeed.coerceIn(0.8f, 1.6f),
            totalPagesOrSections = totalPagesProvider().coerceAtLeast(0),
        ),
    )
    val state: StateFlow<ReadAloudState> = _state.asStateFlow()

    @Volatile private var paused = false
    @Volatile private var engine: SupertonicTtsEngine? = null
    private var playbackJob: Job? = null
    private var downloadJob: Job? = null

    init {
        scope.launch {
            modelManager.state.collect { mState ->
                _state.update { it.copy(modelState = mState) }
            }
        }
    }

    fun startDownload() {
        if (downloadJob?.isActive == true) return
        downloadJob = scope.launch {
            runCatching { modelManager.downloadModel() }
        }
    }

    fun cancelDownload() {
        modelManager.cancelDownload()
        downloadJob?.cancel()
        downloadJob = null
    }

    fun deleteModel() {
        stop()
        releaseEngine()
        scope.launch {
            modelManager.deleteModel()
        }
    }

    fun setVoice(voice: SupertonicVoice) {
        val wasPlaying = _state.value.status == ReadAloudStatus.PLAYING || _state.value.status == ReadAloudStatus.SYNTHESIZING
        val page = _state.value.currentPageOrSection
        val chunk = _state.value.currentChunkIndex
        _state.update { it.copy(voice = voice) }
        if (wasPlaying) {
            playFrom(page, startChunkIndex = chunk)
        }
    }

    fun setLanguageMode(mode: TtsLanguageMode) {
        val wasPlaying = _state.value.status == ReadAloudStatus.PLAYING || _state.value.status == ReadAloudStatus.SYNTHESIZING
        val page = _state.value.currentPageOrSection
        val chunk = _state.value.currentChunkIndex
        _state.update {
            it.copy(
                languageMode = mode,
                detectedLanguage = TtsLanguageDetector.resolveLanguage(
                    mode = mode,
                    sampleText = it.currentSentenceText,
                    bookLanguageHint = bookLanguageHint,
                ),
            )
        }
        if (wasPlaying) {
            playFrom(page, startChunkIndex = chunk)
        }
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.80f, 1.60f)
        _state.update { it.copy(speed = clamped) }
    }

    fun togglePlayPause(currentVisiblePageOrSection: Int) {
        val cur = _state.value
        when (cur.status) {
            ReadAloudStatus.PLAYING, ReadAloudStatus.SYNTHESIZING, ReadAloudStatus.LOADING_ENGINE -> pause()
            ReadAloudStatus.PAUSED -> resume()
            ReadAloudStatus.IDLE, ReadAloudStatus.ERROR -> {
                playFrom(currentVisiblePageOrSection, startChunkIndex = 0)
            }
        }
    }

    fun pause() {
        if (_state.value.status == ReadAloudStatus.PLAYING ||
            _state.value.status == ReadAloudStatus.SYNTHESIZING ||
            _state.value.status == ReadAloudStatus.LOADING_ENGINE
        ) {
            paused = true
            _state.update { it.copy(status = ReadAloudStatus.PAUSED) }
        }
    }

    fun resume() {
        if (_state.value.status == ReadAloudStatus.PAUSED) {
            paused = false
            _state.update { it.copy(status = ReadAloudStatus.PLAYING) }
        }
    }

    fun stop() {
        paused = false
        playbackJob?.cancel()
        playbackJob = null
        audioSink.stopImmediately()
        _state.update {
            it.copy(
                status = ReadAloudStatus.IDLE,
                errorMessage = null,
            )
        }
    }

    fun skipNext(currentVisiblePageOrSection: Int) {
        val cur = _state.value
        if (!cur.isActive) {
            playFrom(currentVisiblePageOrSection, startChunkIndex = 0)
            return
        }
        val nextChunk = cur.currentChunkIndex + 1
        if (nextChunk < cur.totalChunksInPage) {
            playFrom(cur.currentPageOrSection, startChunkIndex = nextChunk)
        } else {
            val total = totalPagesProvider().coerceAtLeast(1)
            val nextPage = (cur.currentPageOrSection + 1).coerceAtMost(total - 1)
            if (nextPage != cur.currentPageOrSection) {
                playFrom(nextPage, startChunkIndex = 0)
            } else {
                stop()
            }
        }
    }

    fun skipPrevious(currentVisiblePageOrSection: Int) {
        val cur = _state.value
        if (!cur.isActive) {
            playFrom(currentVisiblePageOrSection, startChunkIndex = 0)
            return
        }
        if (cur.currentChunkIndex > 0) {
            playFrom(cur.currentPageOrSection, startChunkIndex = cur.currentChunkIndex - 1)
        } else if (cur.currentPageOrSection > 0) {
            playFrom(cur.currentPageOrSection - 1, startChunkIndex = 0)
        } else {
            playFrom(0, startChunkIndex = 0)
        }
    }

    fun playFrom(startPageOrSection: Int, startChunkIndex: Int = 0) {
        if (!modelManager.isInstalled()) {
            _state.update {
                it.copy(
                    modelState = modelManager.refreshState(),
                    status = ReadAloudStatus.IDLE,
                    errorMessage = null,
                )
            }
            return
        }

        paused = false
        playbackJob?.cancel()
        audioSink.stopImmediately()

        playbackJob = scope.launch {
            try {
                val totalPages = totalPagesProvider().coerceAtLeast(0)
                if (totalPages == 0) {
                    _state.update {
                        it.copy(
                            status = ReadAloudStatus.ERROR,
                            errorMessage = tr("This book has no readable pages.", "Este libro no tiene páginas legibles."),
                        )
                    }
                    return@launch
                }

                val tts = ensureEngineLoaded()
                var pageIdx = startPageOrSection.coerceIn(0, totalPages - 1)
                var chunkIdx = startChunkIndex.coerceAtLeast(0)
                var consecutiveEmptyPages = 0

                while (isActive && pageIdx < totalPages) {
                    val rawText = withContext(Dispatchers.IO) { pageTextProvider(pageIdx) }
                    val resolvedLang = TtsLanguageDetector.resolveLanguage(
                        mode = _state.value.languageMode,
                        sampleText = rawText,
                        bookLanguageHint = bookLanguageHint,
                    )
                    val chunks = withContext(Dispatchers.Default) {
                        MathSpeechVerbalizer.splitIntoSpeechChunks(rawText, resolvedLang)
                    }

                    if (chunks.isEmpty()) {
                        consecutiveEmptyPages++
                        if (consecutiveEmptyPages >= 12 || pageIdx + 1 >= totalPages) {
                            _state.update {
                                it.copy(
                                    status = ReadAloudStatus.ERROR,
                                    errorMessage = tr(
                                        "No selectable text found on this page (it may be a scanned image).",
                                        "No se ha encontrado texto legible en esta página (puede ser una imagen escaneada).",
                                    ),
                                )
                            }
                            return@launch
                        }
                        pageIdx++
                        chunkIdx = 0
                        withContext(Dispatchers.Main.immediate) { onPageOrSectionChanged(pageIdx) }
                        continue
                    }
                    consecutiveEmptyPages = 0

                    if (pageIdx != startPageOrSection) {
                        withContext(Dispatchers.Main.immediate) { onPageOrSectionChanged(pageIdx) }
                    }

                    var i = chunkIdx.coerceIn(0, chunks.lastIndex)
                    var prefetchedDeferred: kotlinx.coroutines.Deferred<ShortArray>? = null

                    try {
                        while (isActive && i < chunks.size) {
                            while (paused && isActive) {
                                delay(40L)
                            }
                            ensureActive()

                            val curChunk = chunks[i]
                            val voice = _state.value.voice
                            val speed = _state.value.speed
                            _state.update {
                                it.copy(
                                    status = if (prefetchedDeferred == null) ReadAloudStatus.SYNTHESIZING else ReadAloudStatus.PLAYING,
                                    detectedLanguage = resolvedLang,
                                    currentPageOrSection = pageIdx,
                                    totalPagesOrSections = totalPages,
                                    currentChunkIndex = i,
                                    totalChunksInPage = chunks.size,
                                    currentSentenceText = curChunk.displayText,
                                    errorMessage = null,
                                )
                            }

                            val pcm = if (prefetchedDeferred != null) {
                                val ready = prefetchedDeferred.await()
                                prefetchedDeferred = null
                                ready
                            } else {
                                withContext(Dispatchers.Default) {
                                    tts.synthesizePcm16(
                                        text = curChunk.spokenText,
                                        lang = resolvedLang,
                                        voice = voice,
                                        speed = speed,
                                    )
                                }
                            }

                            // Pre-synthesize next sentence in parallel while current sentence plays!
                            if (i + 1 < chunks.size) {
                                val nextChunk = chunks[i + 1]
                                val nextVoice = _state.value.voice
                                val nextSpeed = _state.value.speed
                                prefetchedDeferred = async(Dispatchers.Default) {
                                    tts.synthesizePcm16(
                                        text = nextChunk.spokenText,
                                        lang = resolvedLang,
                                        voice = nextVoice,
                                        speed = nextSpeed,
                                    )
                                }
                            }

                            if (!paused) {
                                _state.update { it.copy(status = ReadAloudStatus.PLAYING) }
                            }
                            audioSink.playPcm16(pcm, tts.sampleRate) { paused }
                            i++
                        }
                    } finally {
                        prefetchedDeferred?.cancel()
                    }

                    pageIdx++
                    chunkIdx = 0
                }

                _state.update { it.copy(status = ReadAloudStatus.IDLE, errorMessage = null) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        status = ReadAloudStatus.ERROR,
                        errorMessage = t.message ?: tr("Unable to synthesize audio.", "No se ha podido generar el audio."),
                    )
                }
            }
        }
    }

    private suspend fun ensureEngineLoaded(): SupertonicTtsEngine {
        engine?.let { return it }
        _state.update { it.copy(status = ReadAloudStatus.LOADING_ENGINE, errorMessage = null) }
        return withContext(Dispatchers.IO) {
            val created = engineFactory(modelManager.modelDir)
            created.ensureLoaded()
            engine = created
            created
        }
    }

    private fun releaseEngine() {
        val current = engine
        engine = null
        if (current != null) {
            runCatching { current.close() }
        }
    }

    fun dispose() {
        stop()
        cancelDownload()
        audioSink.release()
        releaseEngine()
    }
}

/**
 * Extracts clean readable prose from an [EpubBook] section for Read Aloud, preserving headings,
 * paragraphs, blockquotes, and list items while skipping code blocks and decorative rules.
 */
object EpubReadAloudExtractor {
    fun extractSectionText(book: EpubBook, sectionIndex: Int): String {
        if (sectionIndex !in 0 until book.sectionCount) return ""
        val sec = book.section(sectionIndex)
        return buildString {
            for (block in sec.blocks) {
                val text = when (block) {
                    is EpubBlock.Heading -> block.text.text.trim()
                    is EpubBlock.Paragraph -> block.text.text.trim()
                    is EpubBlock.Blockquote -> block.text.text.trim()
                    is EpubBlock.ListItem -> block.text.text.trim()
                    is EpubBlock.Image -> block.caption?.trim().orEmpty()
                    else -> ""
                }
                if (text.isNotEmpty()) {
                    if (isNotEmpty()) append("\n\n")
                    append(text)
                }
            }
        }
    }
}
