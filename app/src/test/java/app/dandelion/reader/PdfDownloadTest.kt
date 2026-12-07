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
}
