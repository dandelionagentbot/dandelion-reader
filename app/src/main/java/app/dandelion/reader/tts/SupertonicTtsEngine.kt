package app.dandelion.reader.tts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin ONNX Runtime engine for Supertonic 3 (99M params, 44.1 kHz, 31 languages, 10 voices).
 * Zero `espeak-ng` or external native library dependencies — runs identically on Android
 * (`onnxruntime-android`) and Desktop Windows/Linux (`onnxruntime`).
 */
class SupertonicTtsEngine(
    private val modelDir: File,
    private val numThreads: Int = defaultThreadCount(),
) : AutoCloseable {

    private data class TtsConfig(
        val sampleRate: Int,
        val baseChunkSize: Int,
        val chunkCompressFactor: Int,
        val latentDim: Int,
    )

    private class LoadedStyle(
        val ttlTensor: OnnxTensor,
        val dpTensor: OnnxTensor,
    ) : AutoCloseable {
        override fun close() {
            runCatching { ttlTensor.close() }
            runCatching { dpTensor.close() }
        }
    }

    private val lock = Mutex()
    @Volatile private var closed = false
    private var env: OrtEnvironment? = null
    private var config: TtsConfig? = null
    private var unicodeIndexer: LongArray? = null
    private var dpSession: OrtSession? = null
    private var textEncSession: OrtSession? = null
    private var vectorEstSession: OrtSession? = null
    private var vocoderSession: OrtSession? = null
    private val loadedStyles = HashMap<SupertonicVoice, LoadedStyle>()

    val sampleRate: Int get() = config?.sampleRate ?: DEFAULT_SAMPLE_RATE

    suspend fun ensureLoaded() {
        lock.withLock {
            check(!closed) { "SupertonicTtsEngine has been closed." }
            if (dpSession != null) return
            val onnxDir = File(modelDir, "onnx")
            val ttsJson = File(onnxDir, "tts.json")
            val indexerJson = File(onnxDir, "unicode_indexer.json")
            require(ttsJson.isFile && indexerJson.isFile) {
                "Supertonic 3 model files are missing in ${modelDir.absolutePath}."
            }
            val cfg = parseConfig(ttsJson)
            val indexer = parseUnicodeIndexer(indexerJson)
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(numThreads)
                setInterOpNumThreads(1)
            }
            try {
                val dp = ortEnv.createSession(File(onnxDir, "duration_predictor.onnx").absolutePath, opts)
                val enc = ortEnv.createSession(File(onnxDir, "text_encoder.onnx").absolutePath, opts)
                val est = ortEnv.createSession(File(onnxDir, "vector_estimator.onnx").absolutePath, opts)
                val voc = ortEnv.createSession(File(onnxDir, "vocoder.onnx").absolutePath, opts)
                this.env = ortEnv
                this.config = cfg
                this.unicodeIndexer = indexer
                this.dpSession = dp
                this.textEncSession = enc
                this.vectorEstSession = est
                this.vocoderSession = voc
            } finally {
                runCatching { opts.close() }
            }
        }
    }

    /**
     * Synthesizes a single utterance (already cleaned/verbalized) into 44.1 kHz 16-bit mono PCM.
     */
    suspend fun synthesizePcm16(
        text: String,
        lang: String,
        voice: SupertonicVoice,
        speed: Float = 1.10f,
        totalSteps: Int = DEFAULT_STEPS,
    ): ShortArray = lock.withLock {
        check(!closed) { "SupertonicTtsEngine has been closed." }
        if (dpSession == null) {
            // Release and re-enter via inline init
            val onnxDir = File(modelDir, "onnx")
            val cfg = parseConfig(File(onnxDir, "tts.json"))
            val indexer = parseUnicodeIndexer(File(onnxDir, "unicode_indexer.json"))
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(numThreads)
                setInterOpNumThreads(1)
            }
            try {
                this.env = ortEnv
                this.config = cfg
                this.unicodeIndexer = indexer
                this.dpSession = ortEnv.createSession(File(onnxDir, "duration_predictor.onnx").absolutePath, opts)
                this.textEncSession = ortEnv.createSession(File(onnxDir, "text_encoder.onnx").absolutePath, opts)
                this.vectorEstSession = ortEnv.createSession(File(onnxDir, "vector_estimator.onnx").absolutePath, opts)
                this.vocoderSession = ortEnv.createSession(File(onnxDir, "vocoder.onnx").absolutePath, opts)
            } finally {
                runCatching { opts.close() }
            }
        }
        val ortEnv = requireNotNull(env)
        val cfg = requireNotNull(config)
        val indexer = requireNotNull(unicodeIndexer)
        val style = loadedStyles.getOrPut(voice) {
            loadVoiceStyle(File(modelDir, voice.styleRelativePath), ortEnv)
        }
        val safeSpeed = speed.coerceIn(0.75f, 1.8f)
        val safeSteps = totalSteps.coerceIn(2, 12)
        val langCode = normalizeLangCode(lang)
        val prepared = preprocessSupertonicText(text, langCode)
        val floatWav = inferSingle(
            processedText = prepared,
            indexer = indexer,
            cfg = cfg,
            style = style,
            totalStep = safeSteps,
            speed = safeSpeed,
            ortEnv = ortEnv,
        )
        floatToPcm16(floatWav)
    }

    private fun inferSingle(
        processedText: String,
        indexer: LongArray,
        cfg: TtsConfig,
        style: LoadedStyle,
        totalStep: Int,
        speed: Float,
        ortEnv: OrtEnvironment,
    ): FloatArray {
        val codePoints = processedText.codePoints().toArray()
        val textLen = codePoints.size.coerceAtLeast(1)
        val textIdsFlat = LongArray(textLen)
        for (i in codePoints.indices) {
            val cp = codePoints[i]
            textIdsFlat[i] = if (cp in indexer.indices) {
                val mapped = indexer[cp]
                if (mapped >= 0L) mapped else 0L
            } else 0L
        }
        val textMaskFlat = FloatArray(textLen) { 1.0f }

        val textIdsTensor = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(textIdsFlat), longArrayOf(1L, textLen.toLong()))
        val textMaskTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(textMaskFlat), longArrayOf(1L, 1L, textLen.toLong()))
        val totalStepTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatArrayOf(totalStep.toFloat())), longArrayOf(1L))

        var dpResult: OrtSession.Result? = null
        var textEncResult: OrtSession.Result? = null
        var vocoderResult: OrtSession.Result? = null

        try {
            dpResult = requireNotNull(dpSession).run(
                mapOf(
                    "text_ids" to textIdsTensor,
                    "style_dp" to style.dpTensor,
                    "text_mask" to textMaskTensor,
                ),
            )
            val dpVal = dpResult.get(0).value
            val rawDuration = when (dpVal) {
                is Array<*> -> (dpVal[0] as FloatArray)[0]
                is FloatArray -> dpVal[0]
                else -> 1.0f
            }
            val durationSec = (rawDuration / speed).coerceAtLeast(0.15f)

            textEncResult = requireNotNull(textEncSession).run(
                mapOf(
                    "text_ids" to textIdsTensor,
                    "style_ttl" to style.ttlTensor,
                    "text_mask" to textMaskTensor,
                ),
            )
            val textEmbTensor = textEncResult.get(0) as OnnxTensor

            val wavLen = (durationSec * cfg.sampleRate).toLong().coerceAtLeast(cfg.baseChunkSize.toLong())
            val chunkSize = cfg.baseChunkSize * cfg.chunkCompressFactor
            val latentLen = ((wavLen + chunkSize - 1L) / chunkSize).toInt().coerceAtLeast(1)
            val latentDim = cfg.latentDim * cfg.chunkCompressFactor

            val rng = Random()
            var xtFlat = FloatArray(latentDim * latentLen)
            for (idx in xtFlat.indices) {
                val u1 = max(1e-10, rng.nextDouble())
                val u2 = rng.nextDouble()
                xtFlat[idx] = (sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)).toFloat()
            }
            val latentMaskFlat = FloatArray(latentLen) { 1.0f }
            val latentMaskTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(latentMaskFlat), longArrayOf(1L, 1L, latentLen.toLong()))

            try {
                val estSession = requireNotNull(vectorEstSession)
                for (step in 0 until totalStep) {
                    val curStepTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatArrayOf(step.toFloat())), longArrayOf(1L))
                    val noisyTensor = OnnxTensor.createTensor(
                        ortEnv,
                        FloatBuffer.wrap(xtFlat),
                        longArrayOf(1L, latentDim.toLong(), latentLen.toLong()),
                    )
                    var stepRes: OrtSession.Result? = null
                    try {
                        stepRes = estSession.run(
                            mapOf(
                                "noisy_latent" to noisyTensor,
                                "text_emb" to textEmbTensor,
                                "style_ttl" to style.ttlTensor,
                                "latent_mask" to latentMaskTensor,
                                "text_mask" to textMaskTensor,
                                "current_step" to curStepTensor,
                                "total_step" to totalStepTensor,
                            ),
                        )
                        val outTensor = stepRes.get(0) as OnnxTensor
                        val outBuf = outTensor.floatBuffer
                        val nextFlat = FloatArray(outBuf.remaining())
                        outBuf.get(nextFlat)
                        xtFlat = nextFlat
                    } finally {
                        stepRes?.close()
                        noisyTensor.close()
                        curStepTensor.close()
                    }
                }
            } finally {
                latentMaskTensor.close()
            }

            val finalLatentTensor = OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(xtFlat),
                longArrayOf(1L, latentDim.toLong(), latentLen.toLong()),
            )
            try {
                vocoderResult = requireNotNull(vocoderSession).run(mapOf("latent" to finalLatentTensor))
                val wavTensor = vocoderResult.get(0) as OnnxTensor
                val wavBuf = wavTensor.floatBuffer
                val rawLen = wavBuf.remaining()
                val actualLen = min(rawLen, wavLen.toInt().coerceAtLeast(1))
                val out = FloatArray(actualLen)
                wavBuf.get(out, 0, actualLen)
                return out
            } finally {
                finalLatentTensor.close()
            }
        } finally {
            runCatching { vocoderResult?.close() }
            runCatching { textEncResult?.close() }
            runCatching { dpResult?.close() }
            runCatching { totalStepTensor.close() }
            runCatching { textMaskTensor.close() }
            runCatching { textIdsTensor.close() }
        }
    }

    override fun close() {
        closed = true
        for (style in loadedStyles.values) {
            runCatching { style.close() }
        }
        loadedStyles.clear()
        runCatching { dpSession?.close() }
        runCatching { textEncSession?.close() }
        runCatching { vectorEstSession?.close() }
        runCatching { vocoderSession?.close() }
        dpSession = null
        textEncSession = null
        vectorEstSession = null
        vocoderSession = null
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 44_100
        const val DEFAULT_STEPS = 5

        private val AVAILABLE_LANGS = setOf(
            "en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr",
            "hi", "hr", "hu", "id", "it", "lt", "lv", "nl", "pl", "pt", "ro", "ru", "sk",
            "sl", "sv", "tr", "uk", "vi", "na",
        )

        private fun defaultThreadCount(): Int =
            (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

        internal fun normalizeLangCode(lang: String): String {
            val code = lang.trim().lowercase(java.util.Locale.ROOT).substringBefore('-').substringBefore('_')
            return if (code in AVAILABLE_LANGS) code else "en"
        }

        /**
         * Matches Supertonic 3's official NFKD + punctuation + `<lang>...</lang>` wrapper.
         */
        internal fun preprocessSupertonicText(raw: String, lang: String): String {
            var text = Normalizer.normalize(raw, Normalizer.Form.NFKD)
            text = stripEmojis(text)
            val replacements = listOf(
                "–" to "-", "‑" to "-", "—" to "-", "_" to " ",
                "\u201C" to "\"", "\u201D" to "\"", "\u2018" to "'", "\u2019" to "'",
                "´" to "'", "`" to "'", "[" to " ", "]" to " ", "|" to " ", "/" to " ",
                "#" to " ", "→" to " ", "←" to " ",
            )
            for ((src, dst) in replacements) {
                text = text.replace(src, dst)
            }
            text = text.replace(Regex("[♥☆♡©\\\\]"), "")
            text = text.replace("@", " at ")
                .replace("e.g.,", "for example, ")
                .replace("i.e.,", "that is, ")
            text = text.replace(" ,", ",")
                .replace(" .", ".")
                .replace(" !", "!")
                .replace(" ?", "?")
                .replace(" ;", ";")
                .replace(" :", ":")
                .replace(" '", "'")
            while (text.contains("\"\"")) text = text.replace("\"\"", "\"")
            while (text.contains("''")) text = text.replace("''", "'")
            text = text.replace(Regex("\\s+"), " ").trim()
            if (text.isNotEmpty() && !text.matches(Regex(".*[.!?;:,'\"\u201C\u201D\u2018\u2019)\\]}…。」』】〉》›»]$"))) {
                text += "."
            }
            val code = normalizeLangCode(lang)
            return "<$code>$text</$code>"
        }

        private fun stripEmojis(text: String): String {
            val sb = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val step = Character.charCount(cp)
                val isEmoji = (cp in 0x1F600..0x1F64F) ||
                    (cp in 0x1F300..0x1F5FF) ||
                    (cp in 0x1F680..0x1F6FF) ||
                    (cp in 0x1F700..0x1F7FF) ||
                    (cp in 0x1F800..0x1FAFF) ||
                    (cp in 0x2600..0x26FF) ||
                    (cp in 0x2700..0x27BF) ||
                    (cp in 0x1F1E6..0x1F1FF)
                if (!isEmoji) sb.appendCodePoint(cp)
                i += step
            }
            return sb.toString()
        }

        internal fun floatToPcm16(samples: FloatArray): ShortArray {
            val pcm = ShortArray(samples.size)
            for (i in samples.indices) {
                val clamped = samples[i].coerceIn(-1.0f, 1.0f)
                pcm[i] = (clamped * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
            }
            return pcm
        }

        private fun parseConfig(file: File): TtsConfig {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val ae = root.getJSONObject("ae")
            val ttl = root.getJSONObject("ttl")
            return TtsConfig(
                sampleRate = ae.getInt("sample_rate"),
                baseChunkSize = ae.getInt("base_chunk_size"),
                chunkCompressFactor = ttl.getInt("chunk_compress_factor"),
                latentDim = ttl.getInt("latent_dim"),
            )
        }

        private fun parseUnicodeIndexer(file: File): LongArray {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            return LongArray(arr.length()) { idx -> arr.getLong(idx) }
        }

        private fun loadVoiceStyle(file: File, env: OrtEnvironment): LoadedStyle {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val ttlObj = root.getJSONObject("style_ttl")
            val dpObj = root.getJSONObject("style_dp")
            val ttlTensor = parseStyleTensor(ttlObj, env)
            val dpTensor = parseStyleTensor(dpObj, env)
            return LoadedStyle(ttlTensor, dpTensor)
        }

        private fun parseStyleTensor(obj: JSONObject, env: OrtEnvironment): OnnxTensor {
            val dimsArr = obj.getJSONArray("dims")
            val shape = LongArray(dimsArr.length()) { dimsArr.getLong(it) }
            val total = shape.fold(1L) { acc, d -> acc * d }.toInt()
            val flat = FloatArray(total)
            var cursor = 0
            fun flatten(node: Any) {
                when (node) {
                    is JSONArray -> {
                        for (i in 0 until node.length()) flatten(node.get(i))
                    }
                    is Number -> {
                        if (cursor < flat.size) flat[cursor++] = node.toFloat()
                    }
                }
            }
            flatten(obj.getJSONArray("data"))
            return OnnxTensor.createTensor(env, FloatBuffer.wrap(flat), shape)
        }
    }
}
