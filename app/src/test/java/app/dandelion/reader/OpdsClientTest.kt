package app.dandelion.reader

import app.dandelion.reader.data.BookEntity
import app.dandelion.reader.network.*
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*

class OpdsClientTest {
    private lateinit var server: MockWebServer
    private fun connection(path: String = "/calibre/opds") = Connection(server.url(path).toString(), "reader", "test-password", true)
    @Before fun start() { server = MockWebServer(); server.start() }
    @After fun stop() { server.shutdown() }

    @Test fun `authenticated discovery follows advertised all link and every next page without category duplication`() = runBlocking {
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request.path.orEmpty()
                if (request.getHeader("Authorization") != Credentials.basic("reader", "test-password")) return MockResponse().setResponseCode(401)
                val fixture = when (request.path) {
                    "/calibre/opds" -> "index.xml"
                    "/calibre/opds/books" -> "alphabetical.xml"
                    "/calibre/opds/books/letter/00" -> "books.xml"
                    "/calibre/opds/books/letter/00?offset=2" -> "books-next.xml"
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setHeader("Content-Type", "application/atom+xml").setBody(OpdsParserTest.fixture(fixture))
            }
        }
        val client = OpdsClient(TrustedHttp(connection()))
        val (validated, _) = client.validate()
        assertEquals(server.url("/calibre/opds/search/{searchTerms}").toString().replace("%7B", "{").replace("%7D", "}"), validated.searchTemplate)
        val books = mutableListOf<BookEntity>()
        client.synchronize(12) { books += it }
        assertEquals(3, books.size)
        assertEquals(3, books.map { it.id }.distinct().size)
        assertEquals(2, books.count { it.pdfUrl != null })
        assertFalse(seen.contains("/calibre/opds/author"))
        assertFalse(seen.contains("/calibre/opds/books/letter/F"))
        assertEquals("José Wilder", books.last().author)
    }
    @Test fun `same origin redirect retains authentication`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/calibre/catalog"))
        server.enqueue(MockResponse().setBody(OpdsParserTest.fixture("index.xml")))
        TrustedHttp(connection()).get(connection().endpoint).close()
        repeat(2) { assertEquals(Credentials.basic("reader", "test-password"), server.takeRequest().getHeader("Authorization")) }
    }
    @Test fun `cross origin redirect is refused before any credential can leave server`() = runBlocking {
        val other = MockWebServer(); other.start()
        try {
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.url("/steal")))
            val result = runCatching { TrustedHttp(connection()).get(connection().endpoint).close() }
            assertTrue(result.exceptionOrNull() is CatalogException)
            assertEquals(0, other.requestCount)
        } finally { other.shutdown() }
    }
    @Test fun `external acquisition links and embedded URL credentials are refused`() {
        val http = TrustedHttp(connection())
        assertThrows(CatalogException::class.java) { http.checkedUrl("https://evil.example/collect.pdf") }
        assertThrows(CatalogException::class.java) { http.checkedUrl(server.url("/pdf").newBuilder().username("secret").build().toString()) }
    }
    @Test fun `expired credentials produce authentication state`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        assertTrue(runCatching { TrustedHttp(connection()).get(connection().endpoint).close() }.exceptionOrNull() is AuthenticationException)
    }
    @Test fun `server search uses template and percent encodes accents and slashes`() = runBlocking {
        server.enqueue(MockResponse().setBody(OpdsParserTest.fixture("books-next.xml")))
        val base = connection().at(connection().endpoint, server.url("/calibre/opds/search").toString() + "/{searchTerms}")
        val books = mutableListOf<BookEntity>()
        OpdsClient(TrustedHttp(base)).search("José / garden") { books += it }
        val recorded = server.takeRequest()
        assertEquals("/calibre/opds/search/Jos%C3%A9%20%2F%20garden", recorded.path)
        assertEquals("DandelionReader/${BuildConfig.VERSION_NAME}", recorded.getHeader("User-Agent"))
        assertEquals(1, books.size)
    }
    @Test fun `server search strips optional OpenSearch parameters while rejecting unknown required ones`() = runBlocking {
        server.enqueue(MockResponse().setBody(OpdsParserTest.fixture("books-next.xml")))
        val optionalTemplate = server.url("/calibre/opds/search").toString() + "?q={searchTerms}&lang={language?}&enc={inputEncoding?}"
        val books = mutableListOf<BookEntity>()
        OpdsClient(TrustedHttp(connection().at(connection().endpoint, optionalTemplate))).search("garden") { books += it }
        assertEquals("/calibre/opds/search?q=garden&lang=&enc=", server.takeRequest().path)
        assertEquals(1, books.size)

        val requiredUnknown = server.url("/calibre/opds/search").toString() + "?q={searchTerms}&tenant={tenantId}"
        OpdsClient(TrustedHttp(connection().at(connection().endpoint, requiredUnknown))).search("garden") { books += it }
        assertEquals(1, server.requestCount)
    }
    @Test fun `404 distinguishes catalog lookups from binary downloads`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404))
        val http = TrustedHttp(connection())
        val catalogErr = runCatching { http.text(connection().endpoint) }.exceptionOrNull()
        val fileErr = runCatching { http.get(server.url("/calibre/opds/download/1/pdf").toString(), "application/pdf").close() }.exceptionOrNull()
        assertTrue(catalogErr?.message.orEmpty().contains("OPDS catalog"))
        assertTrue(fileErr?.message.orEmpty().contains("requested file"))
    }
    @Test fun `HTTP must be explicitly approved and URL normalization preserves ports prefixes and Tailscale hosts`() {
        assertThrows(IllegalArgumentException::class.java) { ServerAddress.candidates("http://shelf.tail123.ts.net:8083/calibre", false) }
        val urls = ServerAddress.candidates("http://shelf.tail123.ts.net:8083/calibre/", true)
        assertEquals("http://shelf.tail123.ts.net:8083/calibre/opds", urls[0].toString())
        assertEquals("https://shelf.tail123.ts.net/opds", ServerAddress.candidates("shelf.tail123.ts.net", false).first().toString())
        assertEquals(1, ServerAddress.candidates("https://shelf/books/opds/", false).size)
        assertThrows(IllegalArgumentException::class.java) { ServerAddress.candidates("https://reader:password@host/", false) }
    }
    @Test fun `catalog body limit protects parser from unlimited responses`() = runBlocking {
        server.enqueue(MockResponse().setBody("a".repeat(2048)))
        assertTrue(runCatching { TrustedHttp(connection()).text(connection().endpoint, 1024) }.exceptionOrNull() is CatalogException)
    }
    @Test fun `untrusted TLS certificates fail rather than being bypassed`() = runBlocking {
        val secure = MockWebServer()
        val loopback = java.net.InetAddress.getByName("127.0.0.1")
        val held = okhttp3.tls.HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
        val certificates = okhttp3.tls.HandshakeCertificates.Builder().heldCertificate(held).build()
        secure.useHttps(certificates.sslSocketFactory(), false)
        secure.start(loopback, 0)
        try {
            secure.enqueue(MockResponse().setBody(OpdsParserTest.fixture("index.xml")))
            val connection = Connection("https://127.0.0.1:${secure.port}/opds", "reader", "test-password", false)
            val err = runCatching { TrustedHttp(connection).get(connection.endpoint).close() }.exceptionOrNull()
            assertTrue("Expected SSLException, got: $err", err is javax.net.ssl.SSLException)
        } finally { secure.shutdown() }
    }
}
