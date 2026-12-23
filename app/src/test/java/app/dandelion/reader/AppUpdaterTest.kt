package app.dandelion.reader

import android.app.Application
import app.dandelion.reader.network.AppUpdateState
import app.dandelion.reader.network.AppVersion
import app.dandelion.reader.network.GitHubReleaseClient
import app.dandelion.reader.network.ReleaseAsset
import app.dandelion.reader.network.ReleaseUpdateInfo
import app.dandelion.reader.network.UpdateCheckResult
import app.dandelion.reader.network.UpdatePlatform
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AppUpdaterTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun semverComparisonHandlesTagsAndPrereleases() {
        assertTrue(AppVersion.isNewer("v3.0.2", "3.0.1"))
        assertTrue(AppVersion.isNewer("3.1.0", "3.0.9"))
        assertTrue(AppVersion.isNewer("4.0.0", "3.9.9"))
        assertTrue(AppVersion.isNewer("3.0.2", "3.0.2-beta.1"))
        assertFalse(AppVersion.isNewer("v3.0.2", "3.0.2"))
        assertFalse(AppVersion.isNewer("3.0.1", "3.0.2"))
        assertFalse(AppVersion.isNewer("3.0.2-rc.1", "3.0.2"))
        assertNull(AppVersion.parse("not-a-version"))
    }

    @Test
    fun assetSelectionMatchesEachPlatformAndParsesSha256Sums() {
        val assets = listOf(
            ReleaseAsset("DandelionReader-Android.apk", "https://github.com/a/b/releases/download/v3.0.3/DandelionReader-Android.apk", 4_000_000),
            ReleaseAsset("DandelionReader-Setup-Windows-x64.exe", "https://github.com/a/b/releases/download/v3.0.3/DandelionReader-Setup-Windows-x64.exe", 60_000_000),
            ReleaseAsset("DandelionReader-Linux-x64.AppImage", "https://github.com/a/b/releases/download/v3.0.3/DandelionReader-Linux-x64.AppImage", 70_000_000),
            ReleaseAsset("DandelionReader-Linux-x64.deb", "https://github.com/a/b/releases/download/v3.0.3/DandelionReader-Linux-x64.deb", 71_000_000),
            ReleaseAsset("SHA256SUMS", "https://github.com/a/b/releases/download/v3.0.3/SHA256SUMS", 512),
        )
        assertEquals("DandelionReader-Android.apk", GitHubReleaseClient.selectAsset(assets, UpdatePlatform.ANDROID)?.name)
        assertEquals("DandelionReader-Setup-Windows-x64.exe", GitHubReleaseClient.selectAsset(assets, UpdatePlatform.WINDOWS_EXE)?.name)
        assertEquals("DandelionReader-Linux-x64.AppImage", GitHubReleaseClient.selectAsset(assets, UpdatePlatform.LINUX_APPIMAGE)?.name)
        assertEquals("DandelionReader-Linux-x64.deb", GitHubReleaseClient.selectAsset(assets, UpdatePlatform.LINUX_DEB)?.name)

        val sums = GitHubReleaseClient.parseSha256Sums(
            """
            ${"a".repeat(64)}  DandelionReader-Android.apk
            ${"B".repeat(64)} *path/DandelionReader-Setup-Windows-x64.exe
            """.trimIndent(),
        )
        assertEquals("a".repeat(64), sums["DandelionReader-Android.apk"])
        assertEquals("b".repeat(64), sums["DandelionReader-Setup-Windows-x64.exe"])
    }

    @Test
    fun updateStateClickabilityAndRingProgressRules() {
        val sampleRelease = ReleaseUpdateInfo(
            tagName = "v3.0.3",
            version = "3.0.3",
            title = "Dandelion Reader v3.0.3",
            htmlUrl = "https://github.com/dandelionagentbot/dandelion-reader/releases/tag/v3.0.3",
            asset = ReleaseAsset("DandelionReader-Android.apk", "https://github.com/dl/a.apk", 1024),
        )

        assertFalse(AppUpdateState.Idle.canStartUpdate)
        assertFalse(AppUpdateState.Checking.canStartUpdate)
        assertFalse(AppUpdateState.UpToDate("3.0.2", "3.0.2").canStartUpdate)
        assertFalse(AppUpdateState.Error("Offline", null).canStartUpdate)

        assertTrue(AppUpdateState.UpdateAvailable(sampleRelease).canStartUpdate)
        assertTrue(AppUpdateState.NeedsPermission(sampleRelease, "Allow installs").canStartUpdate)
        assertTrue(AppUpdateState.Error("Retry", sampleRelease).canStartUpdate)

        val dlHalf = AppUpdateState.Downloading(sampleRelease, progress = 0.5f, bytesRead = 512, totalBytes = 1024)
        assertFalse(dlHalf.canStartUpdate)
        assertTrue(dlHalf.isBusy)
        assertEquals(0.425f, dlHalf.ringProgress!!, 0.001f)

        val installingDone = AppUpdateState.Installing(sampleRelease, progress = 1f)
        assertEquals(1.0f, installingDone.ringProgress!!, 0.001f)
    }

    @Test
    fun endToEndCheckDownloadAndSha256VerificationAgainstMockGitHub() = runBlocking {
        val payload = ByteArray(128 * 1024) { (it % 251).toByte() }
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }

        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/repos/dandelionagentbot/dandelion-reader/releases/latest" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            {
                              "tag_name": "v3.1.0",
                              "name": "Dandelion Reader v3.1.0",
                              "html_url": "https://github.com/dandelionagentbot/dandelion-reader/releases/tag/v3.1.0",
                              "assets": [
                                {
                                  "name": "DandelionReader-Android.apk",
                                  "browser_download_url": "$baseUrl/assets/DandelionReader-Android.apk",
                                  "size": ${payload.size}
                                },
                                {
                                  "name": "SHA256SUMS",
                                  "browser_download_url": "$baseUrl/assets/SHA256SUMS",
                                  "size": 120
                                }
                              ]
                            }
                            """.trimIndent(),
                        )
                    "/assets/SHA256SUMS" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("$expectedSha  DandelionReader-Android.apk\n")
                    "/assets/DandelionReader-Android.apk" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(okio.Buffer().write(payload))
                    else -> MockResponse().setResponseCode(404)
                }
            }

            val client = GitHubReleaseClient(apiBaseUrl = baseUrl)

            // Up-to-date check when already on 3.1.0
            val upToDate = client.checkLatestRelease("3.1.0", UpdatePlatform.ANDROID).getOrThrow()
            assertTrue(upToDate is UpdateCheckResult.UpToDate)

            // Newer release check from 3.0.2
            val available = client.checkLatestRelease("3.0.2", UpdatePlatform.ANDROID).getOrThrow()
            assertTrue(available is UpdateCheckResult.Available)
            val release = (available as UpdateCheckResult.Available).release
            assertEquals("3.1.0", release.version)
            assertEquals(expectedSha, release.expectedSha256)

            // Streaming download + progress + SHA-256 verification
            val reportedProgress = mutableListOf<Float>()
            val dest = File(temp.root, "update.apk")
            val file = client.downloadAsset(release, dest, "3.0.2") { frac, _, _ ->
                reportedProgress.add(frac)
            }.getOrThrow()
            assertTrue(file.isFile)
            assertArrayEquals(payload, file.readBytes())
            assertTrue("Expected multiple progress callbacks", reportedProgress.size >= 2)
            assertEquals(1f, reportedProgress.last(), 0.001f)

            // Tampered SHA-256 must fail and clean up
            val badRelease = release.copy(expectedSha256 = "0".repeat(64))
            val badDest = File(temp.root, "bad-update.apk")
            val failed = client.downloadAsset(badRelease, badDest, "3.0.2")
            assertTrue(failed.isFailure)
            assertFalse(badDest.exists())
        } finally {
            server.shutdown()
        }
    }
}
