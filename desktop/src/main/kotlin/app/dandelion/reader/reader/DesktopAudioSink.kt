package app.dandelion.reader.reader

import app.dandelion.reader.tts.TtsAudioSink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine

/**
 * Desktop JVM streaming PCM audio sink backed by `javax.sound.sampled.SourceDataLine`
 * (included in the `java.desktop` JLink module on both Windows and Linux).
 */
class DesktopAudioSink : TtsAudioSink {
    private val lock = Any()
    private var line: SourceDataLine? = null
    private var currentSampleRate: Int = 0
    @Volatile private var stopped = false

    override suspend fun playPcm16(
        samples: ShortArray,
        sampleRate: Int,
        isPaused: () -> Boolean,
    ) = withContext(Dispatchers.IO) {
        if (samples.isEmpty()) return@withContext
        stopped = false
        val outLine = ensureLine(sampleRate)
        val frameSamples = 2048
        val byteBuf = ByteArray(frameSamples * 2)
        var offset = 0
        var wasPaused = false

        synchronized(lock) {
            if (!outLine.isRunning && !isPaused()) {
                outLine.start()
            }
        }

        while (offset < samples.size && !stopped) {
            currentCoroutineContext().ensureActive()
            if (isPaused()) {
                if (!wasPaused) {
                    wasPaused = true
                    synchronized(lock) { runCatching { outLine.stop() } }
                }
                delay(35L)
                continue
            } else if (wasPaused) {
                wasPaused = false
                synchronized(lock) { runCatching { outLine.start() } }
            }

            val count = minOf(frameSamples, samples.size - offset)
            var bi = 0
            for (i in 0 until count) {
                val s = samples[offset + i].toInt()
                byteBuf[bi++] = (s and 0xFF).toByte()
                byteBuf[bi++] = ((s ushr 8) and 0xFF).toByte()
            }
            outLine.write(byteBuf, 0, count * 2)
            offset += count
        }

        if (!stopped && !isPaused()) {
            synchronized(lock) { runCatching { outLine.drain() } }
        }
    }

    private fun ensureLine(sampleRate: Int): SourceDataLine = synchronized(lock) {
        val existing = line
        if (existing != null && currentSampleRate == sampleRate && existing.isOpen) {
            return existing
        }
        releaseLocked()
        val format = AudioFormat(sampleRate.toFloat(), 16, 1, true, false)
        val info = DataLine.Info(SourceDataLine::class.java, format)
        val created = (AudioSystem.getLine(info) as SourceDataLine).apply {
            open(format, sampleRate / 2)
            start()
        }
        line = created
        currentSampleRate = sampleRate
        created
    }

    override fun stopImmediately() {
        stopped = true
        synchronized(lock) {
            val l = line ?: return
            runCatching {
                l.stop()
                l.flush()
            }
        }
    }

    override fun release() {
        stopped = true
        synchronized(lock) { releaseLocked() }
    }

    private fun releaseLocked() {
        val l = line ?: return
        line = null
        currentSampleRate = 0
        runCatching {
            l.stop()
            l.flush()
            l.close()
        }
    }
}
