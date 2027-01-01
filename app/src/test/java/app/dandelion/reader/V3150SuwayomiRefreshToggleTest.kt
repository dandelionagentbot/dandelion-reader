package app.dandelion.reader

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.LibraryDatabase
import app.dandelion.reader.data.MangaRepository
import app.dandelion.reader.data.Preferences
import app.dandelion.reader.data.SecureSuwayomiStore
import app.dandelion.reader.network.SuwayomiAuthMode
import app.dandelion.reader.network.SuwayomiConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class V3150SuwayomiRefreshToggleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `mangaPullUpdatesServer defaults to false and toggles cleanly`(): Unit = runBlocking {
        val prefs = Preferences(context)
        assertFalse(prefs.values.first().mangaPullUpdatesServer)

        prefs.mangaPullUpdatesServer(true)
        assertTrue(prefs.values.first().mangaPullUpdatesServer)

        prefs.mangaPullUpdatesServer(false)
        assertFalse(prefs.values.first().mangaPullUpdatesServer)
    }

    @Test
    fun `pull to refresh only triggers Suwayomi library update when toggle is enabled and user-initiated`(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).allowMainThreadQueries().build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SecureSuwayomiStore(context)
        val prefs = Preferences(context)
        prefs.mangaLocalMode(false)
        prefs.mangaPullUpdatesServer(false)
        val repo = MangaRepository(context, db.manga(), db.library(), store, prefs, scope)

        val updateLibraryCalls = CopyOnWriteArrayList<List<Int>?>()
        val librarySyncCalls = CopyOnWriteArrayList<Boolean>()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                val query = body.getString("query")
                val vars = body.optJSONObject("variables") ?: JSONObject()
                return when {
                    query.contains("aboutServer") -> jsonResponse(
                        """{"data":{"aboutServer":{"name":"Suwayomi","version":"2.1"}}}""",
                    )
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
                        """{"data":{"categories":{"nodes":[{"id":1,"name":"Manga","order":1,"default":false,"mangas":{"totalCount":1}}]}}}""",
                    )
                    query.contains("GetLibraryMangas") -> {
                        librarySyncCalls += true
                        jsonResponse(
                            """{"data":{"mangas":{"pageInfo":{"hasNextPage":false},"nodes":[
                                {"id":42,"title":"Witch Hat Atelier","author":"Kamome Shirahama","artist":"","description":"","status":"ONGOING","genre":["Fantasy"],"sourceId":"101","source":{"id":"101","displayName":"MangaDex","lang":"en"},"thumbnailUrl":null,"inLibrary":true,"unreadCount":2,"downloadCount":0,"lastReadChapter":null,"latestUploadedChapter":null,"chapters":{"totalCount":10},"categories":{"nodes":[{"id":1}]}}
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
            val conn = SuwayomiConnection(
                endpoint = server.url("/").toString().trimEnd('/'),
                authMode = SuwayomiAuthMode.NONE,
                allowHttp = true,
                id = "suw-v3150-test",
                name = "Test Suwayomi",
            )
            store.setInMemoryForTest(conn)

            // 1. Toggle OFF (default): manual pull-to-refresh syncs ONLY, never triggers UpdateLibrary.
            repo.refreshLibrary(userInitiated = true, categoryId = 1)
            withTimeout(5_000) { repo.sync.first { !it.active } }
            assertTrue("UpdateLibrary must not run when toggle is OFF", updateLibraryCalls.isEmpty())
            assertEquals(1, librarySyncCalls.size)
            assertNull(repo.sync.value.error)

            // 2. Toggle ON + automatic (non-user-initiated) refresh: still syncs ONLY.
            prefs.mangaPullUpdatesServer(true)
            repo.refreshLibrary(userInitiated = false, categoryId = 1)
            withTimeout(5_000) { repo.sync.first { !it.active } }
            assertTrue("Background sync must not trigger UpdateLibrary", updateLibraryCalls.isEmpty())
            assertEquals(2, librarySyncCalls.size)

            // 3. Toggle ON + user-initiated pull-to-refresh on shelf 1: triggers UpdateLibrary([1]) AND syncs.
            repo.refreshLibrary(userInitiated = true, categoryId = 1)
            withTimeout(5_000) { repo.sync.first { !it.active } }
            assertEquals(listOf(listOf(1)), updateLibraryCalls.toList())
            assertEquals(3, librarySyncCalls.size)
            assertNull(repo.sync.value.error)

            // 4. Toggle ON + user-initiated pull-to-refresh on All (categoryId = null): triggers global UpdateLibrary AND syncs.
            repo.refreshLibrary(userInitiated = true, categoryId = null)
            withTimeout(5_000) { repo.sync.first { !it.active } }
            assertEquals(listOf(listOf(1), null), updateLibraryCalls.toList())
            assertEquals(4, librarySyncCalls.size)
            assertNull(repo.sync.value.error)
        } finally {
            server.shutdown()
            scope.cancel()
            db.close()
        }
    }

    private fun jsonResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}
