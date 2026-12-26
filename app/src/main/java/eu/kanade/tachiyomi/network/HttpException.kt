package eu.kanade.tachiyomi.network

import okio.buffer

class HttpException(val code: Int) : IllegalStateException("HTTP error $code")

interface ProgressListener {
    fun update(bytesRead: Long, contentLength: Long, done: Boolean)
}

class ProgressResponseBody(
    private val responseBody: okhttp3.ResponseBody,
    private val progressListener: ProgressListener,
    private val existingSize: Long = 0L,
) : okhttp3.ResponseBody() {
    private var bufferedSource: okio.BufferedSource? = null

    override fun contentType(): okhttp3.MediaType? = responseBody.contentType()

    override fun contentLength(): Long = responseBody.contentLength()

    override fun source(): okio.BufferedSource {
        if (bufferedSource == null) {
            bufferedSource = source(responseBody.source()).buffer()
        }
        return bufferedSource!!
    }

    private fun source(source: okio.Source): okio.Source = object : okio.ForwardingSource(source) {
        var totalBytesRead = existingSize

        override fun read(sink: okio.Buffer, byteCount: Long): Long {
            val bytesRead = super.read(sink, byteCount)
            val done = bytesRead == -1L
            if (!done) totalBytesRead += bytesRead
            val total = responseBody.contentLength().let { if (it > 0L) it + existingSize else it }
            progressListener.update(totalBytesRead, total, done)
            return bytesRead
        }
    }
}
