package app.dandelion.reader.reader

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import app.dandelion.reader.tts.TtsAudioSink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Android streaming PCM audio sink backed by [AudioTrack] for Supertonic 3 Read Aloud.
 * Writes short frames (~45 ms) so pause/resume/stop respond immediately.
 */
class AndroidAudioSink : TtsAudioSink {
    private val lock = Any()
    private var track: AudioTrack? = null
    private var currentSampleRate: Int = 0
    @Volatile private var stopped = false

    override suspend fun playPcm16(
        samples: ShortArray,
        sampleRate: Int,
        isPaused: () -> Boolean,
    ) = withContext(Dispatchers.IO) {
        if (samples.isEmpty()) return@withContext
        stopped = false
        val audioTrack = ensureTrack(sampleRate)
        var offset = 0
        val frameSize = 2048
        var wasPaused = false

        synchronized(lock) {
            if (audioTrack.playState != AudioTrack.PLAYSTATE_PLAYING && !isPaused()) {
                runCatching { audioTrack.play() }
            }
        }

        while (offset < samples.size && !stopped) {
            currentCoroutineContext().ensureActive()
            if (isPaused()) {
                if (!wasPaused) {
                    wasPaused = true
                    synchronized(lock) { runCatching { audioTrack.pause() } }
                }
                delay(35L)
                continue
            } else if (wasPaused) {
                wasPaused = false
                synchronized(lock) { runCatching { audioTrack.play() } }
            }

            val count = minOf(frameSize, samples.size - offset)
            val written = audioTrack.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
            if (written < 0) break
            offset += written.coerceAtLeast(1)
        }
    }

    private fun ensureTrack(sampleRate: Int): AudioTrack = synchronized(lock) {
        val existing = track
        if (existing != null && currentSampleRate == sampleRate && existing.state == AudioTrack.STATE_INITIALIZED) {
            return existing
        }
        releaseLocked()
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(8192)
        val built = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = built
        currentSampleRate = sampleRate
        built
    }

    override fun stopImmediately() {
        stopped = true
        synchronized(lock) {
            val t = track ?: return
            runCatching {
                if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.pause()
                t.flush()
            }
        }
    }

    override fun release() {
        stopped = true
        synchronized(lock) { releaseLocked() }
    }

    private fun releaseLocked() {
        val t = track ?: return
        track = null
        currentSampleRate = 0
        runCatching {
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
            t.flush()
            t.release()
        }
    }
}
