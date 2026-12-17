package app.dandelion.reader

import android.app.Application
import app.dandelion.reader.data.ShelfmarkConnectionCodec
import app.dandelion.reader.network.*
import app.dandelion.reader.ui.ShelfmarkReleasesUi
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShelfmarkIntegrationTest {

    @Test
    fun addressParsingNormalizesHttpsAndRejectsUnapprovedHttpOrCredentials() {
        val https = ShelfmarkAddress.parse("shelf.example.com/api/", allowHttp = false)
        assertEquals("https://shelf.example.com/", https.toString())

        val httpAllowed = ShelfmarkAddress.parse("http://192.168.1.5:8084/", allowHttp = true)
        assertEquals("http://192.168.1.5:8084/", httpAllowed.toString())

        assertThrows(IllegalArgumentException::class.java) {
            ShelfmarkAddress.parse("http://192.168.1.5:8084", allowHttp = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ShelfmarkAddress.parse("https://user:pass@shelf.example.com", allowHttp = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ShelfmarkAddress.parse("https://shelf.example.com/?key=123", allowHttp = false)
        }
    }

    @Test
    fun connectionCodecRoundTripsAndRedactsToString() {
        val original = ShelfmarkConnection(
            endpoint = "https://shelf.example.com/",
            apiKey = "super-secret-key",
            allowHttp = false,
            name = "Home Shelfmark",
        )
        assertFalse(original.toString().contains("super-secret-key"))

        val decoded = ShelfmarkConnectionCodec.decode(ShelfmarkConnectionCodec.encode(original))
        assertEquals("https://shelf.example.com", decoded.normalizedEndpoint)
        assertEquals("super-secret-key", decoded.apiKey)
        assertEquals("Home Shelfmark", decoded.name)
        assertFalse(decoded.allowHttp)
    }

    @Test
    fun clientEnforcesApiKeyAndSingleOriginAndParsesSearchReleasesAndErrors() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val conn = ShelfmarkConnection(endpoint = baseUrl, apiKey = "test-api-key", allowHttp = true)
            val client = ShelfmarkClient(conn)

            // 1. testConnection() checks /api/status, /api/config, /api/release-sources
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"queued":{},"downloading":{},"complete":{},"error":{}}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{
                        "release_version":"v1.8.0",
                        "search_mode":"universal",
                        "default_release_source":"prowlarr",
                        "default_language":["en","es"],
                        "supported_formats":["pdf","epub"]
                    }""",
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """[
                        {"name":"prowlarr","display_name":"Prowlarr","enabled":true,"supported_content_types":["ebook","audiobook"]},
                        {"name":"slskd","display_name":"Soulseek (slskd)","enabled":true,"supported_content_types":["ebook"]},
                        {"name":"audiobookbay","display_name":"AudiobookBay","enabled":true,"supported_content_types":["audiobook"]}
                    ]""",
                ),
            )

            val (cfg, sources) = client.testConnection()
            assertEquals("v1.8.0", cfg.releaseVersion)
            assertEquals("prowlarr", cfg.defaultReleaseSource)
            assertEquals(listOf("en", "es"), cfg.defaultLanguages)
            assertEquals(3, sources.size)
            assertEquals(listOf("prowlarr", "slskd"), sources.filter { it.enabled && it.supportsEbooks }.map { it.name })

            val req1 = server.takeRequest()
            assertEquals("/api/status", req1.path)
            assertEquals("test-api-key", req1.getHeader("X-Api-Key"))
            server.takeRequest() // config
            server.takeRequest() // release-sources

            // 2. Metadata search
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{
                        "books":[{
                            "provider":"hardcover",
                            "provider_display_name":"Hardcover",
                            "provider_id":"312460",
                            "title":"Dune",
                            "authors":["Frank Herbert"],
                            "cover_url":"/api/covers/hardcover_312460?url=abc",
                            "publish_year":1965,
                            "series_name":"Dune",
                            "series_position":1.0,
                            "series_count":6,
                            "display_fields":[{"icon":"star","label":"Rating","value":"4.3 (7,276)"}]
                        }],
                        "page":1,
                        "has_more":true,
                        "total_found":975,
                        "provider":"hardcover",
                        "query":"dune"
                    }""",
                ),
            )
            val page = client.searchBooks("dune")
            assertEquals(1, page.books.size)
            assertTrue(page.hasMore)
            assertEquals(975, page.totalFound)
            val book = page.books.first()
            assertEquals("Frank Herbert", book.authorText)
            assertEquals("Dune · #1 of 6", book.seriesLabel)
            assertEquals("4.3 (7,276)", book.ratingLabel)
            server.takeRequest()

            // 3. Releases with PDF inference and provider filtering
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{
                        "releases":[
                            {
                                "source":"prowlarr",
                                "source_id":"7:magnet:pdf",
                                "title":"Dune by Frank Herbert PDF",
                                "format":null,
                                "size":"4.2 MB",
                                "size_bytes":4404019,
                                "indexer":"Tracker A",
                                "protocol":"torrent",
                                "seeders":42,
                                "extra":{"freeleech":true,"files":1}
                            },
                            {
                                "source":"prowlarr",
                                "source_id":"8:magnet:epub",
                                "title":"Dune EPUB",
                                "format":"epub",
                                "size":"1.1 MB",
                                "size_bytes":1153433,
                                "indexer":"Tracker B",
                                "protocol":"torrent",
                                "seeders":12,
                                "extra":{"freeleech":false,"files":1}
                            }
                        ],
                        "sources_searched":["prowlarr"]
                    }""",
                ),
            )
            val rels = client.getReleases(book, source = "prowlarr")
            assertEquals(2, rels.releases.size)
            assertTrue(rels.releases[0].isPdf)
            assertEquals("PDF", rels.releases[0].displayFormat)
            assertEquals("EPUB", rels.releases[1].displayFormat)

            val uiAll = ShelfmarkReleasesUi(book = book, selectedSource = "prowlarr", releases = rels.releases)
            assertEquals(listOf("PDF", "EPUB"), uiAll.availableFormats)
            assertEquals(listOf("Tracker A", "Tracker B"), uiAll.availableIndexers)
            assertEquals(1, uiAll.copy(formatFilter = "PDF").filteredReleases.size)
            assertEquals("Tracker B", uiAll.copy(indexerFilter = "Tracker B").filteredReleases.single().indexer)
            server.takeRequest()

            // 4. Queue download sends exact payload including extra JSON
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"queued"}"""))
            client.queueDownload(book, rels.releases[0])
            val dlReq = server.takeRequest()
            assertEquals("POST", dlReq.method)
            assertEquals("/api/releases/download", dlReq.path)
            val sent = JSONObject(dlReq.body.readUtf8())
            assertEquals("prowlarr", sent.getString("source"))
            assertEquals("7:magnet:pdf", sent.getString("source_id"))
            assertEquals("Dune", sent.getString("title"))
            assertEquals("Frank Herbert", sent.getString("author"))
            assertEquals("ebook", sent.getString("content_type"))
            assertTrue(sent.getJSONObject("extra").getBoolean("freeleech"))

            // 5. Activity snapshot parsing filters dismissed terminal entries and prioritizes errors
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{
                        "status":{
                            "downloading":{
                                "slskd:active":{"id":"slskd:active","title":"Dune Messiah","author":"Frank Herbert","progress":45,"status_message":"Downloading 45%","source":"slskd","source_display_name":"Soulseek (slskd)","extra":{"username":"peer1"}}
                            },
                            "error":{
                                "7:magnet:pdf":{"id":"7:magnet:pdf","title":"Dune","author":"Frank Herbert","status_message":"Tracker returned 503 timeout","source":"prowlarr","source_display_name":"Prowlarr","indexer":"Tracker A","retry_available":true}
                            },
                            "complete":{
                                "slskd:dismissed":{"id":"slskd:dismissed","title":"Already Dismissed","author":"Author","source":"slskd"},
                                "slskd:visible":{"id":"slskd:visible","title":"Visible Complete","author":"Author","source":"slskd"}
                            },
                            "queued":{},
                            "resolving":{},
                            "locating":{},
                            "cancelled":{}
                        },
                        "dismissed":[
                            {"item_type":"download","item_key":"download:slskd:dismissed"}
                        ]
                    }""",
                ),
            )
            val snap = client.getStatus()
            assertEquals(1, snap.errorCount)
            assertEquals(1, snap.activeCount)
            assertEquals(listOf("slskd:visible"), snap.completed.map { it.id })
            val err = snap.errors.single()
            assertEquals("Tracker returned 503 timeout", err.statusMessage)
            assertEquals("Prowlarr · Tracker A", err.sourceLabel)
            assertTrue(err.retryAvailable)
            assertEquals(0.45f, snap.active.single().progress!!, 0.001f)
            assertEquals("Soulseek (slskd) · peer1", snap.active.single().sourceLabel)
            val snapReq = server.takeRequest()
            assertEquals("/api/activity/snapshot", snapReq.path)

            // 5b. dismissActivity prefixes download: on item_key
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
            client.dismissActivity("slskd:visible")
            val dismissReq = server.takeRequest()
            assertEquals("POST", dismissReq.method)
            assertEquals("/api/activity/dismiss", dismissReq.path)
            val dismissBody = JSONObject(dismissReq.body.readUtf8())
            assertEquals("download", dismissBody.getString("item_type"))
            assertEquals("download:slskd:visible", dismissBody.getString("item_key"))

            // 6. Unauthorized returns AuthenticationException
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"Unauthorized"}"""))
            var gotAuth = false
            try {
                client.getStatus()
            } catch (_: AuthenticationException) {
                gotAuth = true
            }
            assertTrue(gotAuth)
            server.takeRequest()

            // 7. Cross-origin redirect is blocked so API key never leaks
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "https://evil.example.com/steal"))
            var blocked = false
            try {
                client.getStatus()
            } catch (_: CatalogException) {
                blocked = true
            }
            assertTrue(blocked)
        } finally {
            server.shutdown()
        }
    }
}
