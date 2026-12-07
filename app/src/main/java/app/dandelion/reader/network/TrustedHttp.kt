package app.dandelion.reader.network

import app.dandelion.reader.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class RangeNotSatisfiableException : IOException("The requested byte range is no longer valid.")

/** A single approved origin is the entire credential boundary, including every redirect. */
class TrustedHttp(val connection: Connection, private val client: OkHttpClient = baseClient) {
    fun checkedUrl(value: String): HttpUrl {
        val url = value.toHttpUrlOrNull() ?: throw CatalogException("The server returned an invalid link.")
        if (url.username.isNotEmpty() || url.password.isNotEmpty() ||
            !ServerAddress.sameOrigin(connection.url, url) || (!url.isHttps && !connection.allowHttp)) {
            throw CatalogException("The server linked to an untrusted address. Check the reverse-proxy configuration.")
        }
        return url
    }

    suspend fun get(value: String, accept: String? = null, headers: Map<String, String> = emptyMap()): TrustedResponse {
        var url = checkedUrl(value)
        repeat(6) {
            val request = Request.Builder().url(url)
                .header("Authorization", Credentials.basic(connection.username, connection.password, Charsets.UTF_8))
                .header("User-Agent", "DandelionReader/${BuildConfig.VERSION_NAME}")
                .apply {
                    if (accept != null) header("Accept", accept)
                    headers.forEach { (k, v) -> header(k, v) }
                }.build()
            val call = client.newCall(request)
            val response = call.await()
            if (response.code in listOf(301, 302, 303, 307, 308)) {
                val next = response.header("Location")?.let(url::resolve)
                response.close()
                url = checkedUrl(next?.toString() ?: throw CatalogException("The server returned an invalid redirect."))
            } else {
                if (response.code == 401 || response.code == 403) {
                    response.close(); throw AuthenticationException()
                }
                if (response.code == 416) {
                    response.close(); throw RangeNotSatisfiableException()
                }
                if (!response.isSuccessful) {
                    val code = response.code; response.close()
                    val notFound = if (accept?.contains("xml") == true || accept == null)
                        "OPDS catalog not found at this address." else "The requested file was not found on the server."
                    throw CatalogException(if (code == 404) notFound else "The server returned HTTP $code.")
                }
                return TrustedResponse(response, call)
            }
        }
        throw CatalogException("The server redirected too many times.")
    }

    suspend fun text(value: String, limit: Long = 12L * 1024 * 1024): Pair<String, String> =
        get(value, "application/atom+xml, application/opensearchdescription+xml, application/xml").consume { response ->
            val body = response.body ?: throw CatalogException("The catalog is empty.")
            if (body.contentLength() > limit) throw CatalogException("The catalog response is too large.")
            val source = body.source()
            val buffer = okio.Buffer()
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = source.read(buffer, 8192)
                if (n == -1L) break
                if (buffer.size > limit) throw CatalogException("The catalog response is too large.")
            }
            response.request.url.toString() to buffer.readString(body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
        }

    companion object {
        val baseClient: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS).build()
        val probeClient: OkHttpClient = baseClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    }
}

/** Socket cancellation is thread-safe; response-body close/read must remain on one consumer. */
class TrustedResponse(private val response: Response, private val call: Call) : java.io.Closeable {
    val code get() = response.code
    val body get() = response.body
    val request get() = response.request
    fun header(name: String): String? = response.header(name)
    override fun close() = response.close()
    suspend fun <T> consume(block: suspend (TrustedResponse) -> T): T = coroutineScope {
        val cancellation = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try { block(this@TrustedResponse) }
        catch (error: Exception) {
            // Cancelling a socket wakes a blocked read with IOException; preserve coroutine cancellation.
            currentCoroutineContext().ensureActive()
            throw error
        }
        finally { response.close(); cancellation.cancel() }
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!continuation.isCancelled) continuation.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, value, _ -> value.close() }
        }
    })
}
