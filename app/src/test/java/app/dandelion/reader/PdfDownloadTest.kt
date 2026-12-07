package app.dandelion.reader

import android.app.Application
import app.dandelion.reader.data.*
import app.dandelion.reader.network.*
import kotlinx.coroutines.*
import okhttp3.Credentials
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PdfDownloadTest {
    @get:Rule val directory = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val bytes get() = requireNotNull(javaClass.getResourceAsStream("/fixtures/valid.pdf")).use { it.readBytes() }
    private fun book() = BookEntity("id", "home", "uuid", "Field Notes", listOf("Émilie"), pdfUrl = server.url("/calibre/opds/download/1/pdf").toString())
    private fun http() = TrustedHttp(Connection(server.url("/calibre/opds").toString(), "reader", "test-password", true))
    private val validator = PdfValidator { file -> PdfIntegrity.check(file); 24 }
    @Before fun start() { server = MockWebServer(); server.start() }
    @After fun stop() { server.shutdown() }

    @Test fun `authenticated validated PDF promotes atomically and reports final bytes`() = runBlocking {
        val destination = File(directory.root, "book.pdf")
        server.enqueue(MockResponse().setHeader("Content-Type", "application/pdf").setBody(Buffer().write(bytes)))
        var progress = 0L
        val count = PdfDownload(validator).fetch(http(), book(), destination) { received, _ ->
            if (received < bytes.size) assertFalse(destination.exists())
            progress = received
        }
        assertEquals(24, count); assertArrayEquals(bytes, destination.readBytes())
        assertEquals(bytes.size.toLong(), progress); assertFalse(directory.root.listFiles().orEmpty().any { it.name.endsWith(".part") })
        val request = server.takeRequest()
        assertEquals("/calibre/opds/download/1/pdf", request.path)
        assertEquals(Credentials.basic("reader", "test-password"), request.getHeader("Authorization"))
        assertEquals("application/pdf", request.getHeader("Accept"))
    }
    @Test fun `interrupted transfer never creates an available PDF or leaves partial bytes`() = runBlocking {
        val destination = File(directory.root, "book.pdf")
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertTrue(runCatching { PdfDownload(validator).fetch(http(), book(), destination) { _, _ -> } }.isFailure)
        assertFalse(destination.exists()); assertFalse(directory.root.listFiles().orEmpty().any { it.name.endsWith(".part") })
    }
    @Test fun `HTML login responses and non PDF books cannot become downloads`() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>login</html>"))
        val destination = File(directory.root, "book.pdf")
        assertTrue(runCatching { PdfDownload(validator).fetch(http(), book(), destination) { _, _ -> } }.isFailure)
        assertTrue(runCatching { PdfDownload(validator).fetch(http(), book().copy(pdfUrl = null), destination) { _, _ -> } }.exceptionOrNull() is CatalogException)
        assertFalse(destination.exists()); assertEquals(1, server.requestCount)
    }
    @Test fun `corrupt and truncated documents fail validation before promotion`() = runBlocking {
        val destination = File(directory.root, "book.pdf")
        for (data in listOf("not a pdf file at all".toByteArray(), bytes.copyOf(bytes.size / 2))) {
            server.enqueue(MockResponse().setHeader("Content-Type", "application/pdf").setBody(Buffer().write(data)))
            assertTrue(runCatching { PdfDownload(validator).fetch(http(), book(), destination) { _, _ -> } }.isFailure)
            assertFalse(destination.exists())
        }
    }
    @Test fun `cancellation interrupts a stalled download and removes its partial file`() = runBlocking {
        val destination = File(directory.root, "book.pdf")
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)).throttleBody(64, 100, TimeUnit.MILLISECONDS))
        val job = launch { PdfDownload(validator).fetch(http(), book(), destination) { _, _ -> } }
        withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
        delay(150); withTimeout(3000) { job.cancelAndJoin() }
        assertFalse(destination.exists()); assertFalse(directory.root.listFiles().orEmpty().any { it.name.endsWith(".part") })
    }
    @Test fun `complete file integrity can be checked after app restart without a server`() {
        val destination = directory.newFile("book.pdf"); destination.writeBytes(bytes)
        PdfIntegrity.check(destination)
    }
    @Test fun `insufficient space fails before writing the PDF`() = runBlocking {
        val destination = File(directory.root, "book.pdf")
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val result = runCatching { PdfDownload(validator, freeSpace = { 0 }).fetch(http(), book(), destination) { _, _ -> } }
        assertTrue(result.exceptionOrNull() is InsufficientStorageException)
        assertEquals("Not enough storage for this PDF.", LibraryRepository.userMessage(result.exceptionOrNull()!!))
        assertFalse(destination.exists()); assertFalse(directory.root.listFiles().orEmpty().any { it.name.endsWith(".part") })
    }
    @Test fun `chunked transfer with stale OPDS length still validates and succeeds`() = runBlocking {
        val destination = File(directory.root, "book.pdf")
        server.enqueue(MockResponse().setHeader("Content-Type", "application/pdf").setChunkedBody(Buffer().write(bytes), 256))
        val staleLengthBook = book().copy(pdfBytes = bytes.size.toLong() + 1024)
        val count = PdfDownload(validator).fetch(http(), staleLengthBook, destination) { _, _ -> }
        assertEquals(24, count)
        assertArrayEquals(bytes, destination.readBytes())
    }
    @Test fun `invalid PDF responses raise InvalidPdfException`() = runBlocking {
        val destination = File(directory.root, "book.pdf")
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>login</html>"))
        val htmlErr = runCatching { PdfDownload(validator).fetch(http(), book(), destination) { _, _ -> } }.exceptionOrNull()
        assertTrue(htmlErr is InvalidPdfException)
        server.enqueue(MockResponse().setHeader("Content-Type", "application/pdf").setBody(Buffer().write(bytes.copyOf(bytes.size / 2))))
        val truncatedErr = runCatching { PdfDownload(validator).fetch(http(), book(), destination) { _, _ -> } }.exceptionOrNull()
        assertTrue(truncatedErr is InvalidPdfException)
    }

    @Test fun `resumable download resumes with Range and If-Range on 206 Partial Content`() = runBlocking {
        val destination = File(directory.root, "resumed.pdf")
        val full = bytes
        val split = full.size / 2
        // First response drops midway after sending half the bytes + ETag.
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/pdf")
                .setHeader("ETag", "\"v1-etag\"")
                .setBody(Buffer().write(full.copyOfRange(0, split)))
                .setHeader("Content-Length", full.size)
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END),
        )
        // Second response serves the remaining slice with 206 Partial Content.
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Type", "application/pdf")
                .setHeader("ETag", "\"v1-etag\"")
                .setHeader("Content-Range", "bytes $split-${full.size - 1}/${full.size}")
                .setBody(Buffer().write(full.copyOfRange(split, full.size))),
        )
        assertTrue(runCatching { PdfDownload(validator, resumable = true).fetch(http(), book(), destination) { _, _ -> } }.isFailure)
        assertFalse(destination.exists())
        assertTrue(PdfDownload.resumablePartialFile(destination).isFile)
        assertEquals(split.toLong(), PdfDownload.resumablePartialFile(destination).length())

        val count = PdfDownload(validator, resumable = true).fetch(http(), book(), destination) { _, _ -> }
        assertEquals(24, count)
        assertArrayEquals(full, destination.readBytes())
        assertFalse(PdfDownload.resumablePartialFile(destination).exists())
        assertFalse(PdfDownload.resumableMetaFile(destination).exists())

        val req1 = server.takeRequest()
        assertNull(req1.getHeader("Range"))
        val req2 = server.takeRequest()
        assertEquals("bytes=$split-", req2.getHeader("Range"))
        assertEquals("\"v1-etag\"", req2.getHeader("If-Range"))
    }

    @Test fun `resumable download falls back cleanly on 200 OK and 416 Range Not Satisfiable`() = runBlocking {
        val destination = File(directory.root, "fallback.pdf")
        val full = bytes
        val partial = PdfDownload.resumablePartialFile(destination)
        val meta = PdfDownload.resumableMetaFile(destination)
        partial.writeBytes(full.copyOfRange(0, full.size / 2))
        meta.writeText("""{"owner":"test","url":"${book().pdfUrl}","validator":"\"old\""}""")

        // Server rejects range with 416; client must clear partial and retry from 0.
        server.enqueue(MockResponse().setResponseCode(416))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/pdf").setBody(Buffer().write(full)))
        val count = PdfDownload(validator, resumable = true).fetch(http(), book(), destination) { _, _ -> }
        assertEquals(24, count)
        assertArrayEquals(full, destination.readBytes())
        assertEquals(2, server.requestCount)
        assertNotNull(server.takeRequest().getHeader("Range"))
        assertNull(server.takeRequest().getHeader("Range"))
    }

    @Test fun `ContentRangeParser parses valid ranges and rejects invalid headers`() {
        assertEquals(ContentRange(100, 199, 500), ContentRangeParser.parse("bytes 100-199/500"))
        assertEquals(ContentRange(0, 99, null), ContentRangeParser.parse("bytes 0-99/*"))
        assertNull(ContentRangeParser.parse("bytes 200-100/500"))
        assertNull(ContentRangeParser.parse("bytes 0-500/500"))
        assertNull(ContentRangeParser.parse("items 0-10/20"))
        assertNull(ContentRangeParser.parse(null))
    }
}
