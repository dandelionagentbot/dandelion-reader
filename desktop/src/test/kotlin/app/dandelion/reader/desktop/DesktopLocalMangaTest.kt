package app.dandelion.reader.desktop

import app.dandelion.reader.data.*
import app.dandelion.reader.localmanga.DesktopExtensionLoader
import app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID
import app.dandelion.reader.network.RemoteMangaSeries
import app.dandelion.reader.network.SourceFetchType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopLocalMangaTest {
    @get:Rule val temp = TemporaryFolder()

    private fun withContainer(block: suspend DesktopAppContainer.() -> Unit) = runBlocking {
        val paths = DesktopPaths(temp.newFolder("app"), temp.newFolder("docs"))
        DesktopAppContainer(paths).use { it.block() }
    }

    @Test
    fun localModeIsDefaultAndPersistsAcrossRestarts() {
        val file = temp.newFile("prefs.json")
        file.delete()
        val prefs = DesktopPreferences(file)
        assertTrue("Desktop must default to local manga mode", prefs.current.mangaLocalMode)

        prefs.update { it.copy(mangaLocalMode = false) }
        assertFalse(DesktopPreferences(file).current.mangaLocalMode)

        prefs.update { it.copy(mangaLocalMode = true) }
        assertTrue(DesktopPreferences(file).current.mangaLocalMode)
    }

    @Test
    fun serverFeaturesAreDisabledInLocalModeAndLocalShelvesWork() = withContainer {
        assertTrue(mangaRepo.isLocalMode)
        assertTrue(runCatching { mangaRepo.removeServerDownloads(LOCAL_MANGA_SERVER_ID) }.isFailure)
        assertTrue(runCatching { mangaRepo.controlQueue(LOCAL_MANGA_SERVER_ID, true) }.isFailure)
        assertTrue(runCatching { mangaRepo.dequeueChapter(LOCAL_MANGA_SERVER_ID, 1) }.isFailure)
        assertTrue(mangaRepo.fetchServerDownloadStatus().getOrThrow().queue.isEmpty())

        // Create local shelves and assign series without any Suwayomi server connected
        mangaRepo.ensureLocalReady()
        mangaRepo.createCategory("Action").getOrThrow()
        mangaRepo.createCategory("Comedy").getOrThrow()
        assertTrue(mangaRepo.createCategory("action").isFailure)

        val cats = db.queryMangaCategories(LOCAL_MANGA_SERVER_ID)
        assertEquals(3, cats.size)
        val actionId = cats.first { it.name == "Action" }.id

        val saved = mangaRepo.ensureRemoteSeriesSaved(
            RemoteMangaSeries(
                remoteId = 42,
                title = "Local Test Comic",
                sourceId = "1001",
                sourceName = "Test Source",
                url = "/comic/42",
            ),
        ).getOrThrow()
        assertTrue(saved.isLocalManga)
        assertEquals("/comic/42", saved.remoteUrl)

        mangaRepo.toggleSeriesInLibrary(saved.remoteId, true).getOrThrow()
        mangaRepo.updateSeriesCategories(saved.remoteId, listOf(actionId), emptyList()).getOrThrow()
        val lib = mangaRepo.library.first { it.isNotEmpty() }
        assertEquals(1, lib.size)
        assertTrue(actionId in lib.single().categoryIds)

        // Updating local chapter state writes to SQLite and never queues a Suwayomi pending sync
        val ch = MangaChapterEntity(
            id = mangaChapterId(LOCAL_MANGA_SERVER_ID, 700),
            seriesId = saved.id,
            remoteId = 700,
            name = "Chapter 1",
            chapterNumber = 1f,
            remoteUrl = "/comic/42/ch1",
        )
        db.upsertMangaChapters(listOf(ch))
        mangaRepo.updateChapterState(ch, isRead = true, lastPageRead = 4, isBookmarked = true)
        val updatedCh = db.queryMangaChapters(saved.id).single()
        assertTrue(updatedCh.isRead)
        assertTrue(updatedCh.isBookmarked)
        assertEquals(4, updatedCh.lastPageRead)
        assertTrue(db.getPendingMangaSync(LOCAL_MANGA_SERVER_ID).isEmpty())
    }

    @Test
    fun liveKeiyoushiRepoInstallSearchReadAndDex2JarFallback() = withContainer {
        // 1. Add real Keiyoushi repo using legacy index.min.json URL -> verifies auto-fallback to index.pb!
        val repo = mangaRepo.addLocalExtensionRepo(
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json",
        ).getOrThrow()
        assertTrue("Expected >500 extensions from Keiyoushi repo, got ${repo.extensionCount}", repo.extensionCount > 500)
        assertTrue("Expected auto-fallback to index.pb, got ${repo.url}", repo.url.endsWith("/index.pb"))
        assertEquals(1, mangaRepo.localRepos.value.size)

        val exts = mangaRepo.fetchExtensions(refreshOnline = false).getOrThrow()
        val xkcdExt = exts.firstOrNull { it.pkgName == "eu.kanade.tachiyomi.extension.all.xkcd" }
            ?: exts.firstOrNull { it.pkgName.contains("xkcd", ignoreCase = true) }
        assertNotNull("xkcd extension should be present in Keiyoushi index", xkcdExt)

        // 2. Install xkcd (uses pre-compiled .jar on Desktop!)
        mangaRepo.updateExtension(xkcdExt!!.pkgName, install = true).getOrThrow()
        val sources = mangaRepo.fetchSources().getOrThrow()
        val xkcdSource = sources.firstOrNull { it.name.contains("xkcd", ignoreCase = true) }
        assertNotNull("xkcd source should be loaded after installation", xkcdSource)

        // 3. Browse Popular & Search directly via installed Mihon extension
        val popular = mangaRepo.browseSource(xkcdSource!!.id, SourceFetchType.POPULAR, page = 1).getOrThrow()
        assertTrue("Popular results should be non-empty", popular.mangas.isNotEmpty())
        val entry = popular.mangas.first()
        assertTrue("Entry must preserve remote URL", entry.url.isNotBlank())

        // 4. Save entry to local library, fetch details & chapters, and run local refresh (rechecking sources)
        val saved = mangaRepo.ensureRemoteSeriesSaved(entry).getOrThrow()
        mangaRepo.toggleSeriesInLibrary(saved.remoteId, true).getOrThrow()
        val (refreshedSeries, chapters) = mangaRepo.syncSeriesDetailAndChapters(saved, fetchOnline = true).getOrThrow()
        assertTrue("Expected real chapters from xkcd, got ${chapters.size}", chapters.isNotEmpty())
        assertTrue(refreshedSeries.totalChapters >= chapters.size)

        // Local syncLibrary rechecks installed sources (not Suwayomi)
        val rechecked = mangaRepo.syncLibrary().getOrThrow()
        assertEquals(1, rechecked)

        // 5. Load a real chapter page image and verify Skia can decode it
        val firstChapter = chapters.first()
        val pages = mangaRepo.loadChapterPages(firstChapter).getOrThrow()
        assertTrue("Expected >=1 page in chapter", pages.count >= 1)
        val imgFile = pages.fileAt(0)
        assertTrue("Downloaded page file should exist and be non-empty", imgFile.isFile && imgFile.length() > 100L)
        imgFile.openImage().use { img ->
            assertTrue("Decoded page image must have positive dimensions", img.width > 0 && img.height > 0)
        }

        // 6. Verify legacy dex2jar APK translation produces a valid JAR with JVM .class files + manifest
        val repoExtEntry = localMangaEngine.available.value.first { it.pkgName == xkcdExt.pkgName }
        assertTrue("APK URL should be present", repoExtEntry.apkUrl.isNotBlank())
        assertTrue("JAR URL (field 501) should be present for Desktop JVM", !repoExtEntry.jarUrl.isNullOrBlank())
        val apkFile = File(temp.newFolder("apk-test"), "xkcd.apk")
        localMangaEngine.httpClient.newCall(okhttp3.Request.Builder().url(repoExtEntry.apkUrl).build()).execute().use { resp ->
            assertTrue("APK download should succeed (${resp.code})", resp.isSuccessful)
            apkFile.writeBytes(resp.body.bytes())
        }
        val manifestFromApk = app.dandelion.reader.localmanga.BinaryAxmlParser.parseArchive(apkFile)
        assertEquals(xkcdExt.pkgName, manifestFromApk.packageName)
        assertTrue("Binary AXML manifest must declare source classes", manifestFromApk.sourceClasses.isNotEmpty())

        val dexLoader = DesktopExtensionLoader()
        val workDir = temp.newFolder("apk-work")
        // Verify dex2jar translates classes.dex into converted.jar with .class entries + preserved AndroidManifest.xml
        runCatching { dexLoader.loadExtension(xkcdExt.pkgName, apkFile, workDir) }
        val convertedJar = File(workDir, "converted.jar")
        assertTrue("dex2jar must emit converted.jar", convertedJar.isFile && convertedJar.length() > 1024L)
        java.util.zip.ZipFile(convertedJar).use { zf ->
            assertNotNull("Converted JAR must retain AndroidManifest.xml", zf.getEntry("AndroidManifest.xml"))
            val classEntries = zf.entries().toList().count { it.name.endsWith(".class") }
            assertTrue("Converted JAR must contain translated JVM .class files, found $classEntries", classEntries > 5)
        }

        // 7. Also verify a complex OkHttp5 + Kotlinx Serialization extension (MangaDex) loads and searches live!
        val mdExt = exts.firstOrNull { it.pkgName == "eu.kanade.tachiyomi.extension.all.mangadex" }
        assertNotNull("MangaDex extension should be in Keiyoushi repo", mdExt)
        mangaRepo.updateExtension(mdExt!!.pkgName, install = true).getOrThrow()
        val allSources = mangaRepo.fetchSources().getOrThrow()
        val mdEn = allSources.firstOrNull { it.name.contains("MangaDex", ignoreCase = true) && it.lang.equals("en", ignoreCase = true) }
        assertNotNull("MangaDex (EN) should load cleanly with OkHttp 5 + Kotlinx Serialization", mdEn)
        val mdSearch = mangaRepo.browseSource(mdEn!!.id, SourceFetchType.SEARCH, query = "Witch Hat Atelier", page = 1).getOrThrow()
        assertTrue("MangaDex search should return entries", mdSearch.mangas.isNotEmpty())
        mangaRepo.updateExtension(mdExt.pkgName, uninstall = true).getOrThrow()

        // 8. Uninstall xkcd and remove repository cleanly
        mangaRepo.updateExtension(xkcdExt.pkgName, uninstall = true).getOrThrow()
        assertTrue(mangaRepo.fetchSources().getOrThrow().none { it.name.contains("xkcd", ignoreCase = true) })
        mangaRepo.removeLocalExtensionRepo(repo.url).getOrThrow()
        assertTrue(mangaRepo.localRepos.value.isEmpty())
    }
}
