package app.dandelion.reader

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import app.dandelion.reader.network.*
import kotlinx.coroutines.*
import okhttp3.Credentials
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MultiServerRoutingTest {
    private lateinit var db: LibraryDatabase
    private lateinit var repository: LibraryRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).allowMainThreadQueries().build()
        repository = LibraryRepository(context, db.library(), SecureConnectionStore(context), Preferences(context), scope)
    }

    @After fun tearDown() {
        scope.cancel()
        db.close()
    }

    @Test fun `v1 legacy single connection migrates cleanly preserving exact libraryKey`() {
        val v1Json = """{"endpoint":"https://shelf.ts.net/calibre/opds","username":"reader","password":"secret","allowHttp":false,"search":"https://shelf.ts.net/calibre/opds/search/{searchTerms}"}"""
        val decoded = ConnectionCodec.decode(v1Json)
        assertEquals(1, decoded.servers.size)
        val conn = decoded.active!!
        assertEquals(stableHash("https://shelf.ts.net/calibre/opds"), conn.libraryKey)
        assertEquals("https://shelf.ts.net/calibre/opds", conn.endpoint)
        assertEquals(1, conn.allRoutes.size)
        assertEquals("https://shelf.ts.net/calibre/opds/search/{searchTerms}", conn.searchTemplate)
    }

    @Test fun `v2 multi-server and multi-route catalog round-trips through codec`() {
        val homeRoutes = listOf(
            ServerRoute("http://192.168.1.50:8083/opds", allowHttp = true),
            ServerRoute("https://home.tail123.ts.net/calibre/opds", allowHttp = false, searchTemplate = "https://home.tail123.ts.net/calibre/opds/search/{searchTerms}"),
        )
        val home = Connection(
            endpoint = homeRoutes[1].endpoint,
            username = "alice",
            password = "pw1",
            allowHttp = false,
            searchTemplate = homeRoutes[1].searchTemplate,
            id = "server-home",
            name = "Home Library",
            routes = homeRoutes,
        )
        val work = Connection(
            endpoint = "https://docs.work.example/opds",
            username = "bob",
            password = "pw2",
            allowHttp = false,
            id = "server-work",
            name = "Work Docs",
        )
        val encoded = ConnectionCodec.encode(StoredServerCatalog(activeId = work.id, servers = listOf(home, work)))
        val decoded = ConnectionCodec.decode(encoded)
        assertEquals(2, decoded.servers.size)
        assertEquals("server-work", decoded.active?.id)
        assertEquals("Work Docs", decoded.active?.displayName)
        val restoredHome = decoded.servers.first { it.id == "server-home" }
        assertEquals("Home Library", restoredHome.displayName)
        assertEquals(2, restoredHome.allRoutes.size)
        assertTrue(restoredHome.allRoutes[0].allowHttp)
        assertFalse(restoredHome.allRoutes[1].allowHttp)
    }

    @Test fun `rewriteUrlForRoute rewrites links across approved routes with differing prefixes and refuses external hosts`() {
        val lan = ServerRoute("http://192.168.1.50:8083/opds", allowHttp = true)
        val proxy = ServerRoute("https://shelf.example.com/calibre/opds", allowHttp = false)
        val conn = Connection(
            endpoint = proxy.endpoint,
            username = "reader",
            password = "pw",
            allowHttp = false,
            id = "home",
            routes = listOf(lan, proxy),
        )
        assertEquals(
            "https://shelf.example.com/calibre/opds/download/42/pdf?v=2",
            conn.rewriteUrlForRoute("http://192.168.1.50:8083/opds/download/42/pdf?v=2", proxy),
        )
        assertEquals(
            "http://192.168.1.50:8083/opds/cover/42",
            conn.rewriteUrlForRoute("https://shelf.example.com/calibre/opds/cover/42", lan),
        )
        // Untrusted third-party URL must stay unchanged so TrustedHttp rejects it.
        val external = "https://evil.example/opds/download/42/pdf"
        assertEquals(external, conn.rewriteUrlForRoute(external, proxy))
    }

    @Test fun `withFailover switches to working backup route on transport failure and stops on auth error`() = runBlocking {
        val deadServer = MockWebServer()
        deadServer.start()
        val deadUrl = deadServer.url("/calibre/opds").toString()
        deadServer.shutdown() // Immediately closed so connection refuses fast.

        val liveServer = MockWebServer()
        liveServer.start()
        try {
            liveServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.getHeader("Authorization") != Credentials.basic("reader", "test-password")) {
                        return MockResponse().setResponseCode(401)
                    }
                    return MockResponse().setHeader("Content-Type", "application/atom+xml")
                        .setBody(OpdsParserTest.fixture("index.xml"))
                }
            }
            val liveUrl = liveServer.url("/calibre/opds").toString()
            val conn = Connection(
                endpoint = deadUrl,
                username = "reader",
                password = "test-password",
                allowHttp = true,
                id = "home",
                routes = listOf(ServerRoute(deadUrl, true), ServerRoute(liveUrl, true)),
            )

            val usedEndpoint = repository.withFailover(conn) { routed, http ->
                http.text(routed.endpoint)
                routed.endpoint
            }
            assertEquals(liveUrl, usedEndpoint)

            // Auth failure on the primary route must NOT silently fail over to a secondary route.
            val authFailPrimary = MockWebServer()
            authFailPrimary.start()
            try {
                authFailPrimary.enqueue(MockResponse().setResponseCode(401))
                val badAuthConn = Connection(
                    endpoint = authFailPrimary.url("/calibre/opds").toString(),
                    username = "reader",
                    password = "wrong",
                    allowHttp = true,
                    id = "auth-check",
                    routes = listOf(
                        ServerRoute(authFailPrimary.url("/calibre/opds").toString(), true),
                        ServerRoute(liveUrl, true),
                    ),
                )
                val beforeLiveCount = liveServer.requestCount
                val err = runCatching {
                    repository.withFailover(badAuthConn) { routed, http -> http.text(routed.endpoint) }
                }.exceptionOrNull()
                assertTrue(err is AuthenticationException)
                assertEquals(beforeLiveCount, liveServer.requestCount)
            } finally {
                authFailPrimary.shutdown()
            }
        } finally {
            liveServer.shutdown()
        }
    }
}
