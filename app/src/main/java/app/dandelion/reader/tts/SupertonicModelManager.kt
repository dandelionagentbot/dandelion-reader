package app.dandelion.reader.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class SupertonicModelFile(
    val relativePath: String,
    val expectedBytes: Long,
    val sha256: String,
)

sealed interface TtsModelDownloadState {
    data object NotInstalled : TtsModelDownloadState
    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val completedFiles: Int,
        val totalFiles: Int,
        val currentFileName: String,
    ) : TtsModelDownloadState {
        val progress: Float
            get() = if (totalBytes <= 0L) 0f else (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
    }
    data class Installed(val totalBytes: Long) : TtsModelDownloadState
    data class Failed(val message: String, val downloadedBytes: Long = 0L, val totalBytes: Long = SupertonicModelManifest.TOTAL_BYTES) : TtsModelDownloadState
}

/**
 * Exact pinned manifest for Supertonic 3 ONNX weights + all 10 voice style JSONs.
 * Every file is SHA-256 verified before atomic promotion into the local voice pack directory.
 */
object SupertonicModelManifest {
    const val MODEL_ID = "supertonic3"
    const val PRIMARY_BASE_URL = "https://huggingface.co/Supertone/supertonic-3/resolve/3cadd1ee6394adea1bd021217a0e650ede09a323"
    const val MIRROR_BASE_URL = "https://huggingface.co/supertone-oss-archive/supertonic-3/resolve/main"

    val FILES: List<SupertonicModelFile> = listOf(
        SupertonicModelFile("onnx/tts.json", 8_253L, "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09"),
        SupertonicModelFile("onnx/unicode_indexer.json", 277_676L, "9bf7346e43883a81f8645c81224f786d43c5b57f3641f6e7671a7d6c493cb24f"),
        SupertonicModelFile("onnx/duration_predictor.onnx", 3_700_147L, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
        SupertonicModelFile("onnx/text_encoder.onnx", 36_416_150L, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
        SupertonicModelFile("onnx/vocoder.onnx", 101_424_195L, "085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba"),
        SupertonicModelFile("onnx/vector_estimator.onnx", 256_534_781L, "883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c"),
        SupertonicModelFile("voice_styles/F1.json", 292_046L, "bbdec6ee00231c2c742ad05483df5334cab3b52fda3ba38e6a07059c4563dbc2"),
        SupertonicModelFile("voice_styles/F2.json", 292_423L, "7c722c6a72707b1a77f035d67f0d1351ba187738e06f7683e8c72b1df3477fc6"),
        SupertonicModelFile("voice_styles/F3.json", 290_794L, "12f6ef2573baa2defa1128069cb59f203e3ab67c92af77b42df8a0e3a2f7c6ab"),
        SupertonicModelFile("voice_styles/F4.json", 291_808L, "c2fa764c1225a76dfc3e2c73e8aa4f70d9ee48793860eb34c295fff01c2e032b"),
        SupertonicModelFile("voice_styles/F5.json", 291_479L, "45966e73316415626cf41a7d1c6f3b4c70dbc1ba2bee5c1978ef0ce33244fc8d"),
        SupertonicModelFile("voice_styles/M1.json", 291_748L, "e35604687f5d23694b8e91593a93eec0e4eca6c0b02bb8ed69139ab2ea6b0a5b"),
        SupertonicModelFile("voice_styles/M2.json", 292_055L, "b76cbf62bac707c710cf0ae5aba5e31eea1a6339a9734bfae33ab98499534a50"),
        SupertonicModelFile("voice_styles/M3.json", 290_198L, "ea1ac35ccb91b0d7ecad533a2fbd0eec10c91513d8951e3b25fbba99954e159b"),
        SupertonicModelFile("voice_styles/M4.json", 291_522L, "ca8eefad4fcd989c9379032ff3e50738adc547eeb5e221b82593a6d7b3bac303"),
        SupertonicModelFile("voice_styles/M5.json", 291_469L, "dd22b92740314321f8ae11c5e87f8dd60d060f15dd3a632b5adf77f471f77af2"),
    )

    val TOTAL_BYTES: Long = FILES.sumOf { it.expectedBytes }
}

/**
 * Manages optional on-demand downloading, SHA-256 verification, and deletion of the Supertonic 3
 * voice engine in app-private storage (shared across Android and Desktop).
 */
class SupertonicModelManager(
    val modelDir: File,
    private val baseUrls: List<String> = listOf(
        SupertonicModelManifest.PRIMARY_BASE_URL,
        SupertonicModelManifest.MIRROR_BASE_URL,
    ),
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    private val opMutex = Mutex()
    @Volatile private var activeDownloadJob: Job? = null

    private val _state = MutableStateFlow(computeDiskState())
    val state: StateFlow<TtsModelDownloadState> = _state.asStateFlow()

    fun isInstalled(): Boolean = SupertonicModelManifest.FILES.all { entry ->
        val f = File(modelDir, entry.relativePath)
        f.isFile && f.length() == entry.expectedBytes
    }

    fun installedBytes(): Long = SupertonicModelManifest.FILES.sumOf { entry ->
        val f = File(modelDir, entry.relativePath)
        if (f.isFile) f.length() else 0L
    }

    fun refreshState(): TtsModelDownloadState {
        val current = _state.value
        if (current is TtsModelDownloadState.Downloading) return current
        val disk = computeDiskState()
        _state.value = disk
        return disk
    }

    private fun computeDiskState(): TtsModelDownloadState =
        if (isInstalled()) TtsModelDownloadState.Installed(installedBytes())
        else TtsModelDownloadState.NotInstalled

    fun cancelDownload() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
    }

    suspend fun downloadModel(): Result<File> = opMutex.withLock {
        if (isInstalled()) {
            val installed = TtsModelDownloadState.Installed(installedBytes())
            _state.value = installed
            return Result.success(modelDir)
        }
        return runCatching {
            coroutineScope {
                activeDownloadJob = coroutineContext[Job]
                withContext(Dispatchers.IO) {
                    modelDir.mkdirs()
                    val files = SupertonicModelManifest.FILES
                    val totalBytes = SupertonicModelManifest.TOTAL_BYTES
                    var completedBytes = 0L
                    var completedFiles = 0

                    // Count already-verified files so retries resume seamlessly.
                    val pending = ArrayList<SupertonicModelFile>(files.size)
                    for (entry in files) {
                        val target = File(modelDir, entry.relativePath)
                        if (target.isFile && target.length() == entry.expectedBytes && sha256Of(target) == entry.sha256) {
                            completedBytes += entry.expectedBytes
                            completedFiles += 1
                        } else {
                            pending += entry
                        }
                    }

                    for (entry in pending) {
                        ensureActive()
                        val displayName = entry.relativePath.substringAfterLast('/')
                        _state.value = TtsModelDownloadState.Downloading(
                            downloadedBytes = completedBytes,
                            totalBytes = totalBytes,
                            completedFiles = completedFiles,
                            totalFiles = files.size,
                            currentFileName = displayName,
                        )
                        downloadAndVerifyFile(entry) { fileProgressBytes ->
                            _state.value = TtsModelDownloadState.Downloading(
                                downloadedBytes = (completedBytes + fileProgressBytes).coerceAtMost(totalBytes),
                                totalBytes = totalBytes,
                                completedFiles = completedFiles,
                                totalFiles = files.size,
                                currentFileName = displayName,
                            )
                        }
                        completedBytes += entry.expectedBytes
                        completedFiles += 1
                    }

                    val installed = TtsModelDownloadState.Installed(installedBytes())
                    _state.value = installed
                    modelDir
                }
            }
        }.onFailure { err ->
            if (err is CancellationException) {
                _state.value = computeDiskState()
                throw err
            }
            _state.value = TtsModelDownloadState.Failed(
                message = err.message ?: "Download failed.",
                downloadedBytes = installedBytes(),
                totalBytes = SupertonicModelManifest.TOTAL_BYTES,
            )
        }.also {
            activeDownloadJob = null
        }
    }

    suspend fun deleteModel(): Boolean = opMutex.withLock {
        cancelDownload()
        withContext(Dispatchers.IO) {
            val ok = if (modelDir.exists()) modelDir.deleteRecursively() else true
            _state.value = TtsModelDownloadState.NotInstalled
            ok
        }
    }

    private suspend fun downloadAndVerifyFile(
        entry: SupertonicModelFile,
        onProgress: (Long) -> Unit,
    ) {
        val target = File(modelDir, entry.relativePath)
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, "${target.name}.part")
        var lastError: Throwable? = null

        for (base in baseUrls) {
            val url = "${base.trimEnd('/')}/${entry.relativePath}"
            try {
                if (part.exists()) part.delete()
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "DandelionReader/3.13.0")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("HTTP ${resp.code} downloading ${entry.relativePath}")
                    }
                    val body = resp.body ?: throw IOException("Empty response for ${entry.relativePath}")
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(64 * 1024)
                    var written = 0L
                    var lastEmit = 0L
                    body.byteStream().use { inp ->
                        part.outputStream().use { out ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = inp.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                digest.update(buf, 0, n)
                                written += n
                                if (written - lastEmit >= 256 * 1024L || written == entry.expectedBytes) {
                                    lastEmit = written
                                    onProgress(written)
                                }
                            }
                        }
                    }
                    val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                    if (actualHash != entry.sha256) {
                        part.delete()
                        throw IOException("Checksum mismatch for ${entry.relativePath}")
                    }
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                    part.delete()
                }
                return
            } catch (ce: CancellationException) {
                if (part.exists()) part.delete()
                throw ce
            } catch (t: Throwable) {
                if (part.exists()) part.delete()
                lastError = t
            }
        }
        throw lastError ?: IOException("Failed to download ${entry.relativePath}")
    }

    companion object {
        fun sha256Of(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            file.inputStream().use { inp ->
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun formatBytesMb(bytes: Long): String {
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 100.0) String.format(java.util.Locale.US, "%.0f MB", mb)
            else String.format(java.util.Locale.US, "%.1f MB", mb)
        }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
