package app.dandelion.reader.desktop

import app.dandelion.reader.data.DesktopPreferences
import app.dandelion.reader.network.SuwayomiAuthMode
import app.dandelion.reader.network.SuwayomiConnection
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class DesktopV3150Test {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun mangaPullUpdatesServerPreferenceDefaultsFalseAndPersists() {
        val prefsFile = File(temp.newFolder("prefs"), "preferences.json")
        val prefs1 = DesktopPreferences(prefsFile)
        assertFalse(prefs1.current.mangaPullUpdatesServer)

        prefs1.update { it.copy(mangaPullUpdatesServer = true) }
        assertTrue(prefs1.current.mangaPullUpdatesServer)

        val prefs2 = DesktopPreferences(prefsFile)
        assertTrue("mangaPullUpdatesServer should persist across restarts", prefs2.current.mangaPullUpdatesServer)

        prefs2.update { it.copy(mangaPullUpdatesServer = false) }
        val prefs3 = DesktopPreferences(prefsFile)
        assertFalse(prefs3.current.mangaPullUpdatesServer)
    }

    @Test
    fun syncLibraryOnlyTriggersSuwayomiUpdateWhenToggleEnabledAndUserInitiated() = runBlocking {
        val updateLibraryCalls = CopyOnWriteArrayList<List<Int>?>()
        val librarySyncCalls = CopyOnWriteArrayList<Boolean>()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                val query = body.getString("query")
                val vars = body.optJSONObject("variables") ?: JSONObject()
                return when {
                    query.contains("mutation UpdateLibrary") -> {
                        val input = vars.optJSONObject("input")
                        val cats = input?.optJSONArray("categories")?.let { arr ->
                            (0 until arr.length()).map { arr.getInt(it) }
                        }
                        updateLibraryCalls += cats
                        jsonResponse("""{"data":{"updateLibrary":{"clientMutationId":null}}}""")
                    }
                    query.contains("GetLibraryUpdateStatus") -> jsonResponse(
                        """{"data":{"libraryUpdateStatus":{"jobsInfo":{"isRunning":false,"totalJobs":1,"finishedJobs":1},"failedJobs":{"mangas":{"totalCount":0}},"skippedJobs":{"mangas":{"totalCount":0}}}}}""",
                    )
                    query.contains("GetCategories") -> jsonResponse(
                        """{"data":{"categories":{"nodes":[{"id":2,"name":"Manhwa","order":1,"default":false,"mangas":{"totalCount":1}}]}}}""",
                    )
                    query.contains("GetLibraryMangas") -> {
                        librarySyncCalls += true
                        jsonResponse(
                            """{"data":{"mangas":{"pageInfo":{"hasNextPage":false},"nodes":[
                                {"id":77,"title":"Omniscient Reader","author":"singNsong","artist":"","description":"","status":"ONGOING","genre":["Fantasy"],"sourceId":"101","source":{"id":"101","displayName":"MangaDex","lang":"en"},"thumbnailUrl":null,"inLibrary":true,"unreadCount":3,"downloadCount":0,"lastReadChapter":null,"latestUploadedChapter":null,"chapters":{"totalCount":15},"categories":{"nodes":[{"id":2}]}}
                            ]}}}""",
                        )
                    }
                    query.contains("GetRecentUpdates") -> jsonResponse("""{"data":{"chapters":{"nodes":[]}}}""")
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }
        server.start()
        try {
            val paths = DesktopPaths(temp.newFolder("app"), temp.newFolder("docs"))
            DesktopAppContainer(paths).use { container ->
                container.preferences.update { it.copy(mangaLocalMode = false, mangaPullUpdatesServer = false) }
                container.suwayomiStore.save(
                    SuwayomiConnection(
                        endpoint = server.url("/").toString().trimEnd('/'),
                        authMode = SuwayomiAuthMode.NONE,
                        allowHttp = true,
                        id = "suw-v3150",
                        name = "Test Suwayomi",
                    ),
                    makeActive = true,
                )

                // 1. Toggle OFF (default): manual refresh only syncs with Suwayomi.
                val r1 = container.mangaRepo.syncLibrary(categoryId = 2, userInitiated = true)
                assertTrue(r1.isSuccess)
                assertTrue("UpdateLibrary must not run when toggle is OFF", updateLibraryCalls.isEmpty())
                assertEquals(1, librarySyncCalls.size)

                // 2. Toggle ON + background sync (userInitiated = false): still syncs only.
                container.preferences.update { it.copy(mangaPullUpdatesServer = true) }
                val r2 = container.mangaRepo.syncLibrary(categoryId = 2, userInitiated = false)
                assertTrue(r2.isSuccess)
                assertTrue("Background sync must not trigger UpdateLibrary", updateLibraryCalls.isEmpty())
                assertEquals(2, librarySyncCalls.size)

                // 3. Toggle ON + manual refresh on shelf 2: triggers UpdateLibrary([2]) AND syncs.
                val r3 = container.mangaRepo.syncLibrary(categoryId = 2, userInitiated = true)
                assertTrue(r3.isSuccess)
                assertEquals(listOf(listOf(2)), updateLibraryCalls.toList())
                assertEquals(3, librarySyncCalls.size)

                // 4. Toggle ON + manual refresh on All (categoryId = null): triggers global UpdateLibrary AND syncs.
                val r4 = container.mangaRepo.syncLibrary(categoryId = null, userInitiated = true)
                assertTrue(r4.isSuccess)
                assertEquals(listOf(listOf(2), null), updateLibraryCalls.toList())
                assertEquals(4, librarySyncCalls.size)
            }
        } finally {
            server.shutdown()
        }
    }

    private fun jsonResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}
