package app.dandelion.reader.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.work.*
import app.dandelion.reader.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutionException

data class SyncStatus(val active: Boolean = false, val count: Int = 0, val error: String? = null, val needsAuthentication: Boolean = false)

class LibraryRepository(
    private val context: Context,
    val dao: LibraryDao,
    val connections: SecureConnectionStore,
    val preferences: Preferences,
    private val scope: CoroutineScope,
) {
    private val syncMutex = Mutex()
    private val progressMutex = Mutex()
    private val downloadMutation = Mutex()
    private val downloadOwners = HashMap<String, String>()
    private var refreshJob: Job? = null
    private val coversInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val mutableSync = MutableStateFlow(SyncStatus())
    val sync = mutableSync.asStateFlow()
    private val pdfDirectory = File(context.filesDir, "pdfs").apply { mkdirs() }
    private val coverDirectory = File(context.filesDir, "covers").apply { mkdirs() }
    private val work get() = WorkManager.getInstance(context)

    suspend fun connect(address: String, username: String, password: String, allowHttp: Boolean): Connection = withContext(Dispatchers.IO) {
        val candidates = ServerAddress.candidates(address, allowHttp)
        var failure: Exception? = null
        for (url in candidates) {
            val tentative = Connection(url.toString(), username.trim(), password, allowHttp)
            try {
                val (connection, _) = OpdsClient(TrustedHttp(tentative)).validate()
                refreshJob?.cancelAndJoin()
                connections.save(connection)
                return@withContext connection
            } catch (e: CancellationException) { throw e }
            catch (e: AuthenticationException) { throw e }
            catch (e: Exception) { if (failure == null) failure = e }
        }
        throw failure ?: CatalogException("Could not connect to the OPDS catalog.")
    }

    @Synchronized fun refresh() {
        if (refreshJob?.isActive == true || mutableSync.value.active) return
        refreshJob = scope.launch { synchronize() }
    }

    suspend fun synchronize() = syncMutex.withLock {
        val connection = connections.connection.value ?: return@withLock
        val generation = System.currentTimeMillis()
        mutableSync.value = SyncStatus(active = true)
        try {
            withContext(Dispatchers.IO) {
                val old = dao.books(connection.libraryKey).associateBy { it.id }
                val covers = ArrayList<BookEntity>()
                var count = 0
                val http = TrustedHttp(connection)
                val template = OpdsClient(http).synchronize(generation) { batch ->
                    currentCoroutineContext().ensureActive()
                    val merged = batch.map { book -> book.copy(coverPath = old[book.id]?.coverPath?.takeIf { File(it).isFile }) }
                    dao.upsertBooks(merged)
                    count += batch.size
                    mutableSync.value = SyncStatus(active = true, count = count)
                    covers += merged.filter { it.coverUrl != null && it.coverPath != coverFile(it).path }
                }
                dao.finishSync(connection.libraryKey, generation)
                if (connections.connection.value?.endpoint == connection.endpoint && template != connection.searchTemplate)
                    connections.save(connection.at(connection.endpoint, template))
                // Durable private cover files, independent of Coil's evictable memory cache.
                val queue = kotlinx.coroutines.channels.Channel<BookEntity>(3)
                val uniqueCovers = covers.distinctBy { it.id }
                coroutineScope {
                    repeat(3) { launch { for (book in queue) cacheCover(http, book) } }
                    uniqueCovers.forEach { queue.send(it) }
                    queue.close()
                }
                preferences.synced(connection.libraryKey)
                mutableSync.value = SyncStatus(count = count)
            }
        } catch (e: CancellationException) { mutableSync.value = SyncStatus(); throw e }
        catch (e: Exception) { mutableSync.value = SyncStatus(error = userMessage(e), needsAuthentication = e is AuthenticationException) }
    }

    suspend fun searchServer(query: String) = withContext(Dispatchers.IO) {
        val connection = connections.connection.value ?: return@withContext
        val http = TrustedHttp(connection)
        OpdsClient(http).search(query) { batch ->
            val merged = batch.map { incoming -> dao.book(incoming.id)?.let {
                incoming.copy(coverPath = it.coverPath?.takeIf { path -> File(path).isFile }, seenAt = it.seenAt)
            } ?: incoming }
            dao.upsertBooks(merged)
            merged.filter { it.coverUrl != null && it.coverPath == null }.forEach { cacheCover(http, it) }
        }
    }

    private fun coverFile(book: BookEntity) = File(coverDirectory, "${book.id}-${stableHash(book.revision).take(12)}.webp")

    private suspend fun cacheCover(http: TrustedHttp, book: BookEntity) {
        val url = book.coverUrl ?: return
        if (!coversInFlight.add(book.id)) return
        val target = coverFile(book)
        val raw = File(coverDirectory, "${book.id}.incoming")
        val partial = File(coverDirectory, "${book.id}.part")
        try {
            http.get(url, "image/*").consume { response ->
                val body = response.body ?: throw IOException("Empty cover.")
                if (body.contentLength() > 8 * 1024 * 1024) throw IOException("Cover is too large.")
                body.byteStream().use { input -> raw.outputStream().use { output ->
                    var count = 0L
                    val buffer = ByteArray(8192)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n == -1) break
                        count += n
                        if (count > 8 * 1024 * 1024) throw IOException("Cover is too large.")
                        output.write(buffer, 0, n)
                    }
                } }
            }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(raw.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return
            var sample = 1
            while (maxOf(options.outWidth, options.outHeight) / sample > 1200) sample *= 2
            options.inJustDecodeBounds = false; options.inSampleSize = sample
            val bitmap = BitmapFactory.decodeFile(raw.path, options) ?: return
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            try { partial.outputStream().use { bitmap.compress(format, 88, it) } }
            finally { bitmap.recycle() }
            if (partial.renameTo(target)) {
                dao.setCover(book.id, target.path)
                book.coverPath?.takeIf { it != target.path }?.let { File(it).delete() }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* A missing cover never blocks the catalog. Retry on next synchronization. */ }
        finally { raw.delete(); partial.delete(); coversInFlight.remove(book.id) }
    }

    fun pdfFile(id: String): File = File(pdfDirectory, "${stableHash(id)}.pdf")

    suspend fun localPdf(id: String): File? = withContext(Dispatchers.IO) {
        downloadMutation.withLock { localPdfLocked(id) }
    }

    private suspend fun localPdfLocked(id: String): File? {
        val download = dao.download(id) ?: return null
        val file = pdfFile(id)
        return if (download.state == DownloadEntity.READY && download.path == file.path && file.isFile && file.length() > 0) file
        else if (file.isFile && download.active && runCatching { AndroidPdfValidator().validate(file) }.isSuccess) {
            // Recover the narrow crash window between atomic file promotion and the Room commit.
            dao.putDownload(DownloadEntity(id, DownloadEntity.READY, file.length(), file.length(), file.path))
            file
        } else { if (download.state == DownloadEntity.READY) dao.deleteDownload(id); null }
    }

    suspend fun enqueue(book: BookEntity) = withContext(Dispatchers.IO) {
        if (book.pdfUrl == null) return@withContext
        downloadMutation.withLock {
            if (localPdfLocked(book.id) != null) return@withLock
            val existing = dao.download(book.id)
            if (existing?.active != true) dao.putDownload(DownloadEntity(book.id))
            val request = OneTimeWorkRequestBuilder<PdfDownloadWorker>()
                .setInputData(workDataOf("bookId" to book.id))
                // CONNECTED requires Android internet validation on modern WorkManager. A LAN-only
                // Calibre server can be reachable without public internet; try the approved server directly.
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, java.util.concurrent.TimeUnit.SECONDS)
                .addTag("pdf-download").build()
            work.enqueueUniqueWork(workName(book.id), ExistingWorkPolicy.KEEP, request).result.awaitResult()
        }
    }

    suspend fun cancelDownload(id: String) {
        work.cancelUniqueWork(workName(id)).result.awaitResult()
        downloadMutation.withLock {
            downloadOwners.remove(id)
            // Keep a successfully promoted file if cancellation raced completion.
            val file = pdfFile(id)
            if (file.isFile) dao.putDownload(DownloadEntity(id, DownloadEntity.READY, file.length(), file.length(), file.path))
            else dao.deleteDownload(id)
        }
    }

    suspend fun removeDownload(id: String) = withContext(Dispatchers.IO) {
        cancelDownload(id)
        downloadMutation.withLock {
            val file = pdfFile(id)
            if (file.exists() && !file.delete()) throw IOException("Could not remove this local PDF.")
            dao.deleteDownload(id)
        }
    }

    suspend fun commitPdf(id: String, owner: String, partial: File, destination: File) = downloadMutation.withLock {
        currentCoroutineContext().ensureActive()
        if (downloadOwners[id] != owner || dao.download(id)?.state != DownloadEntity.RUNNING) throw CancellationException("Download cancelled")
        if (!partial.renameTo(destination)) throw IOException("Could not store the downloaded PDF.")
        dao.putDownload(DownloadEntity(id, DownloadEntity.READY, destination.length(), destination.length(), destination.path))
        downloadOwners.remove(id)
    }

    suspend fun beginDownload(id: String, owner: String) = downloadMutation.withLock {
        currentCoroutineContext().ensureActive()
        if (dao.download(id)?.active != true) throw CancellationException("Download cancelled")
        downloadOwners[id] = owner
        dao.putDownload(DownloadEntity(id, DownloadEntity.RUNNING))
    }

    suspend fun downloadProgress(id: String, owner: String, bytes: Long, total: Long) = downloadMutation.withLock {
        currentCoroutineContext().ensureActive()
        if (downloadOwners[id] != owner || dao.download(id)?.state != DownloadEntity.RUNNING) throw CancellationException("Download cancelled")
        dao.putDownload(DownloadEntity(id, DownloadEntity.RUNNING, bytes, total))
    }

    suspend fun cleanupCancelledDownload(id: String, owner: String) = downloadMutation.withLock {
        if (downloadOwners[id] != owner) return@withLock
        downloadOwners.remove(id)
        if (dao.download(id)?.active == true) {
            val file = pdfFile(id)
            if (file.isFile) dao.putDownload(DownloadEntity(id, DownloadEntity.READY, file.length(), file.length(), file.path))
            else dao.deleteDownload(id)
        }
    }

    suspend fun failDownload(id: String, owner: String, record: DownloadEntity) = downloadMutation.withLock {
        if (downloadOwners[id] == owner) {
            downloadOwners.remove(id)
            dao.putDownload(record)
        }
    }

    suspend fun reconcileDownloads() = withContext(Dispatchers.IO) {
        pdfDirectory.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { partial ->
            val owner = runCatching { java.util.UUID.fromString(partial.name.removeSuffix(".part").substringAfterLast('.')) }.getOrNull()
            // Check each owner immediately before deletion: work may start during reconciliation.
            if (owner == null || work.getWorkInfoById(owner).awaitResult()?.state?.isFinished != false) partial.delete()
        }
        coverDirectory.listFiles()?.filter { it.name.endsWith(".incoming") || it.name.endsWith(".part") }?.forEach { temp ->
            val bookId = temp.name.substringBeforeLast('.')
            if (bookId !in coversInFlight) temp.delete()
        }
        for (snapshot in dao.downloads()) {
            downloadMutation.withLock {
                val download = dao.download(snapshot.bookId) ?: return@withLock
                val file = pdfFile(download.bookId)
                if (download.state == DownloadEntity.READY) {
                    if (!file.isFile) dao.deleteDownload(download.bookId)
                    else if (file.length() != download.bytes || runCatching { PdfIntegrity.check(file) }.isFailure) {
                        file.delete()
                        dao.putDownload(download.copy(state = DownloadEntity.FAILED, path = null, error = "The saved PDF is damaged. Download it again."))
                    }
                } else if (download.active && download.bookId !in downloadOwners) {
                    val infos = work.getWorkInfosForUniqueWork(workName(download.bookId)).awaitResult()
                    if (infos.none { !it.state.isFinished }) {
                        if (file.isFile) {
                            val valid = runCatching { AndroidPdfValidator().validate(file) }.isSuccess
                            if (valid) dao.putDownload(download.copy(state = DownloadEntity.READY, bytes = file.length(), total = file.length(), path = file.path, error = null))
                            else { file.delete(); dao.putDownload(download.copy(state = DownloadEntity.FAILED, path = null, error = "The PDF is damaged. Download it again.")) }
                        } else dao.putDownload(download.copy(state = DownloadEntity.FAILED, path = null, error = "Download interrupted. Tap to retry."))
                    }
                }
            }
        }
    }

    fun saveProgress(progress: ReadingProgress) {
        scope.launch { progressMutex.withLock { dao.saveProgress(progress) } }
    }

    suspend fun markUnread(id: String) = progressMutex.withLock { dao.markUnread(id) }

    suspend fun invalidatePdf(id: String) = downloadMutation.withLock {
        val old = dao.download(id) ?: return@withLock
        if (!old.active) {
            pdfFile(id).delete()
            dao.putDownload(old.copy(state = DownloadEntity.FAILED, path = null, error = "The saved PDF could not be opened. Download it again."))
        }
    }

    companion object {
        fun workName(id: String) = "pdf-${stableHash(id)}"
        fun userMessage(error: Throwable): String = when (error) {
            is AuthenticationException -> "Check your username and password."
            is InsufficientStorageException -> "Not enough storage for this PDF."
            is InvalidPdfException -> "The server returned an incomplete or invalid PDF. Try downloading it again."
            is javax.net.ssl.SSLException -> "The server's TLS certificate could not be verified."
            is java.net.UnknownHostException -> "Server not found. Check the address and your network."
            is java.net.SocketTimeoutException -> "The server took too long to respond. Try again."
            is CatalogException, is IllegalArgumentException -> error.message ?: "Could not read the catalog."
            is java.io.IOException -> if (error.message?.contains("space", true) == true || error.message?.contains("storage", true) == true)
                "Not enough storage for this PDF." else "Connection interrupted. Your saved books are still available."
            else -> "Something went wrong. Try again."
        }
    }
}

private suspend fun <T> com.google.common.util.concurrent.ListenableFuture<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addListener({
        if (!continuation.isActive) return@addListener
        try { continuation.resumeWith(Result.success(get())) }
        catch (e: ExecutionException) { continuation.resumeWith(Result.failure(e.cause ?: e)) }
        catch (e: Exception) { continuation.resumeWith(Result.failure(e)) }
    }, java.util.concurrent.Executor { it.run() })
}
