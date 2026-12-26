package app.dandelion.reader

import android.app.Application
import app.dandelion.reader.data.AppPreferences
import app.dandelion.reader.localmanga.BinaryAxmlParser
import app.dandelion.reader.localmanga.ExtensionRepoParser
import app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID
import app.dandelion.reader.localmanga.localMangaRemoteId
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocalMangaModeTest {

    @Test
    fun appPreferencesDefaultsToLocalMangaMode() {
        val prefs = AppPreferences()
        assertTrue("Local manga mode must be enabled by default", prefs.mangaLocalMode)
    }

    @Test
    fun normalizeRepoUrlHandlesDeepLinksGithubAndBareUrls() {
        assertEquals(
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb",
            ExtensionRepoParser.normalizeRepoUrl(
                "tachiyomi://add-repo?url=https%3A%2F%2Fraw.githubusercontent.com%2Fkeiyoushi%2Fextensions%2Frepo%2Findex.pb",
            ),
        )
        assertEquals(
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb",
            ExtensionRepoParser.normalizeRepoUrl(
                "mihon://add-repo?url=https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb",
            ),
        )
        assertEquals(
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb",
            ExtensionRepoParser.normalizeRepoUrl(
                "https://github.com/keiyoushi/extensions/blob/repo/index.pb",
            ),
        )
        assertEquals(
            "https://example.org/repo/index.pb",
            ExtensionRepoParser.normalizeRepoUrl("example.org/repo/index.pb"),
        )
    }

    @Test
    fun buildCandidateUrlsFallsBackFromLegacyJsonToProtobuf() {
        val fromJson = ExtensionRepoParser.buildCandidateUrls("https://example.org/repo/index.min.json")
        assertEquals(
            listOf(
                "https://example.org/repo/index.min.json",
                "https://example.org/repo/index.pb",
            ),
            fromJson,
        )

        val fromDir = ExtensionRepoParser.buildCandidateUrls("https://example.org/repo")
        assertEquals(
            listOf(
                "https://example.org/repo/index.pb",
                "https://example.org/repo/index.min.json",
                "https://example.org/repo/index.json",
            ),
            fromDir,
        )
    }

    @Test
    fun parseIndexPbDecodesGzippedAndRawProtobufIncludingJarUrl() {
        val rawPb = buildSampleIndexPb(
            repoName = "Sample Mihon Repo",
            signingKey = "deadbeef",
            pkgName = "eu.kanade.tachiyomi.extension.en.sample",
            extName = "Sample Reader",
            lang = "en",
            versionName = "1.4.7",
            versionCode = 7L,
            apkUrl = "apk/sample.apk",
            iconUrl = "icon/sample.png",
            jarUrl = "jar/sample.jar",
            nsfw = false,
            sourceId = 123456789L,
            sourceName = "Sample Source",
            sourceBaseUrl = "https://sample.example",
        )
        val gzipped = ByteArrayOutputStream().use { out ->
            GZIPOutputStream(out).use { it.write(rawPb) }
            out.toByteArray()
        }

        for (payload in listOf(rawPb, gzipped)) {
            val (repo, exts) = ExtensionRepoParser.parseIndexPb("https://cdn.example/repo/index.pb", payload)
            assertEquals("Sample Mihon Repo", repo.name)
            assertEquals("deadbeef", repo.signingKey)
            assertEquals(1, repo.extensionCount)
            assertEquals(1, exts.size)
            val ext = exts.single()
            assertEquals("eu.kanade.tachiyomi.extension.en.sample", ext.pkgName)
            assertEquals("Sample Reader", ext.name)
            assertEquals("en", ext.lang)
            assertEquals("1.4.7", ext.versionName)
            assertEquals(7L, ext.versionCode)
            assertEquals("https://cdn.example/repo/apk/sample.apk", ext.apkUrl)
            assertEquals("https://cdn.example/repo/icon/sample.png", ext.iconUrl)
            assertEquals("https://cdn.example/repo/jar/sample.jar", ext.jarUrl)
            assertFalse(ext.isNsfw)
            assertEquals(1, ext.sources.size)
            assertEquals(123456789L, ext.sources.single().id)
            assertEquals("Sample Source", ext.sources.single().name)
        }
    }

    @Test
    fun parseIndexJsonDecodesLegacyTachiyomiRepository() {
        val json = """
            [
              {
                "name": "Tachiyomi: Demo",
                "pkg": "eu.kanade.tachiyomi.extension.all.demo",
                "apk": "tachiyomi-all.demo-v1.4.2.apk",
                "lang": "all",
                "code": 2,
                "version": "1.4.2",
                "nsfw": 1,
                "sources": [
                  { "name": "Demo", "lang": "en", "id": "998877", "baseUrl": "https://demo.invalid" }
                ]
              }
            ]
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val (repo, exts) = ExtensionRepoParser.parseIndexJson("https://legacy.example/ext/index.min.json", json)
        assertEquals(1, repo.extensionCount)
        assertEquals(1, exts.size)
        val ext = exts.single()
        assertEquals("eu.kanade.tachiyomi.extension.all.demo", ext.pkgName)
        assertEquals("Demo", ext.name)
        assertEquals("https://legacy.example/ext/apk/tachiyomi-all.demo-v1.4.2.apk", ext.apkUrl)
        assertEquals("https://legacy.example/ext/icon/eu.kanade.tachiyomi.extension.all.demo.png", ext.iconUrl)
        assertTrue(ext.isNsfw)
        assertEquals(998877L, ext.sources.single().id)
    }

    @Test
    fun fetchRepositoryFallsBackFrom404JsonToGzippedIndexPb() {
        MockWebServer().use { server ->
            val pb = buildSampleIndexPb(
                repoName = "Fallback Repo",
                signingKey = "abc123",
                pkgName = "eu.kanade.tachiyomi.extension.en.fallback",
                extName = "Fallback Source",
                lang = "en",
                versionName = "1.4.1",
                versionCode = 1L,
                apkUrl = "apk/fallback.apk",
                iconUrl = "icon/fallback.png",
                jarUrl = "jar/fallback.jar",
                nsfw = false,
                sourceId = 42L,
                sourceName = "Fallback",
                sourceBaseUrl = "https://fallback.invalid",
            )
            val gz = ByteArrayOutputStream().use { out ->
                GZIPOutputStream(out).use { it.write(pb) }
                out.toByteArray()
            }
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(gz)))

            val (repo, exts) = ExtensionRepoParser.fetchRepository(
                server.url("/repo/index.min.json").toString(),
                OkHttpClient(),
            )
            assertEquals("Fallback Repo", repo.name)
            assertTrue(repo.url.endsWith("/repo/index.pb"))
            assertEquals(1, exts.size)
            assertEquals("eu.kanade.tachiyomi.extension.en.fallback", exts.single().pkgName)
        }
    }

    @Test
    fun binaryAxmlParserHandlesPlainXmlAndBinaryUtf8Axml() {
        val plainXml = """
            <manifest package="eu.kanade.tachiyomi.extension.en.sample"
                      android:versionName="1.4.9"
                      android:versionCode="9">
                <application>
                    <meta-data android:name="tachiyomi.extension.class" android:value=".SampleSource;com.example.OtherSource" />
                    <meta-data android:name="tachiyomi.extension.nsfw" android:value="1" />
                </application>
            </manifest>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val parsedPlain = BinaryAxmlParser.parseBytes(plainXml)
        assertEquals("eu.kanade.tachiyomi.extension.en.sample", parsedPlain.packageName)
        assertEquals("1.4.9", parsedPlain.versionName)
        assertEquals(9L, parsedPlain.versionCode)
        assertTrue(parsedPlain.isNsfw)
        assertEquals(
            listOf("eu.kanade.tachiyomi.extension.en.sample.SampleSource", "com.example.OtherSource"),
            parsedPlain.sourceClasses,
        )

        val binaryAxml = buildSyntheticBinaryAxml(
            pkg = "eu.kanade.tachiyomi.extension.all.xkcd",
            versionName = "1.4.18",
            versionCode = 18,
            extClass = ".Xkcd",
            nsfw = 0,
        )
        val parsedBin = BinaryAxmlParser.parseBytes(binaryAxml)
        assertEquals("eu.kanade.tachiyomi.extension.all.xkcd", parsedBin.packageName)
        assertEquals("1.4.18", parsedBin.versionName)
        assertEquals(18L, parsedBin.versionCode)
        assertFalse(parsedBin.isNsfw)
        assertEquals(listOf("eu.kanade.tachiyomi.extension.all.xkcd.Xkcd"), parsedBin.sourceClasses)
    }

    @Test
    fun localMangaRemoteIdIsStableAndNonZero() {
        val a = localMangaRemoteId("12345", "/manga/1")
        val b = localMangaRemoteId("12345", "/manga/1")
        val c = localMangaRemoteId("12345", "/manga/2")
        assertEquals(a, b)
        assertNotEquals(a, c)
        assertTrue(a > 0)
        assertEquals("__local_manga__", LOCAL_MANGA_SERVER_ID)
    }

    // --- Test binary fixtures ---

    private fun buildSampleIndexPb(
        repoName: String,
        signingKey: String,
        pkgName: String,
        extName: String,
        lang: String,
        versionName: String,
        versionCode: Long,
        apkUrl: String,
        iconUrl: String,
        jarUrl: String,
        nsfw: Boolean,
        sourceId: Long,
        sourceName: String,
        sourceBaseUrl: String,
    ): ByteArray {
        val sourceMsg = protoBytes {
            writeVarintField(1, sourceId)
            writeStringField(2, sourceName)
            writeStringField(3, lang)
            writeStringField(4, sourceBaseUrl)
        }
        val resourcesMsg = protoBytes {
            writeStringField(1, apkUrl)
            writeStringField(2, iconUrl)
            writeStringField(501, jarUrl)
        }
        val extMsg = protoBytes {
            writeStringField(1, extName)
            writeStringField(2, pkgName)
            writeBytesField(3, resourcesMsg)
            writeStringField(4, "1.6")
            writeVarintField(5, versionCode)
            writeStringField(6, versionName)
            if (nsfw) writeVarintField(7, 3L)
            writeBytesField(8, sourceMsg)
        }
        val listMsg = protoBytes {
            writeBytesField(1, extMsg)
        }
        return protoBytes {
            writeStringField(1, repoName)
            writeStringField(3, signingKey)
            writeBytesField(101, listMsg)
        }
    }

    private class ProtoBuilder {
        private val out = ByteArrayOutputStream()
        fun writeVarint(v: Long) {
            var x = v
            while (true) {
                if ((x and 0x7FL.inv()) == 0L) {
                    out.write(x.toInt())
                    return
                }
                out.write(((x.toInt() and 0x7F) or 0x80))
                x = x ushr 7
            }
        }
        fun writeVarintField(field: Int, v: Long) {
            writeVarint((field.toLong() shl 3) or 0L)
            writeVarint(v)
        }
        fun writeBytesField(field: Int, bytes: ByteArray) {
            writeVarint((field.toLong() shl 3) or 2L)
            writeVarint(bytes.size.toLong())
            out.write(bytes)
        }
        fun writeStringField(field: Int, value: String) = writeBytesField(field, value.toByteArray(Charsets.UTF_8))
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun protoBytes(block: ProtoBuilder.() -> Unit): ByteArray = ProtoBuilder().apply(block).toByteArray()

    private fun buildSyntheticBinaryAxml(
        pkg: String,
        versionName: String,
        versionCode: Int,
        extClass: String,
        nsfw: Int,
    ): ByteArray {
        val strings = listOf(
            "manifest",
            "package",
            pkg,
            "versionName",
            versionName,
            "versionCode",
            "meta-data",
            "name",
            "value",
            "tachiyomi.extension.class",
            extClass,
            "tachiyomi.extension.nsfw",
        )
        // UTF-8 string pool chunk
        val strData = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for (i in strings.indices) {
            offsets[i] = strData.size()
            val bytes = strings[i].toByteArray(Charsets.UTF_8)
            strData.write(strings[i].length)
            strData.write(bytes.size)
            strData.write(bytes)
            strData.write(0)
        }
        while (strData.size() % 4 != 0) strData.write(0)
        val poolHeaderSize = 28
        val stringsStart = poolHeaderSize + strings.size * 4
        val poolSize = stringsStart + strData.size()
        val poolChunk = ByteBuffer.allocate(poolSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0001) // RES_STRING_POOL_TYPE
            putShort(poolHeaderSize.toShort())
            putInt(poolSize)
            putInt(strings.size)
            putInt(0) // styleCount
            putInt(0x00000100) // UTF8_FLAG
            putInt(stringsStart)
            putInt(0) // stylesStart
            offsets.forEach { putInt(it) }
            put(strData.toByteArray())
        }.array()

        fun startElemChunk(nameIdx: Int, attrs: List<Triple<Int, Int, Int>>): ByteArray {
            val size = 36 + attrs.size * 20
            return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0x0102) // RES_XML_START_ELEMENT_TYPE
                putShort(16)
                putInt(size)
                putInt(1) // lineNumber
                putInt(-1) // comment
                putInt(-1) // ns
                putInt(nameIdx)
                putShort(20) // attrStart
                putShort(20) // attrSize
                putShort(attrs.size.toShort())
                putShort(0); putShort(0); putShort(0)
                for ((attrNameIdx, valType, valData) in attrs) {
                    putInt(-1) // ns
                    putInt(attrNameIdx)
                    putInt(if (valType == 0x03) valData else -1) // rawValue
                    putShort(8) // resValue size
                    put(0) // res0
                    put(valType.toByte())
                    putInt(valData)
                }
            }.array()
        }

        val manifestElem = startElemChunk(
            0,
            listOf(
                Triple(1, 0x03, 2), // package = pkg
                Triple(3, 0x03, 4), // versionName = versionName
                Triple(5, 0x10, versionCode), // versionCode = int
            ),
        )
        val metaClassElem = startElemChunk(
            6,
            listOf(
                Triple(7, 0x03, 9), // name = tachiyomi.extension.class
                Triple(8, 0x03, 10), // value = extClass
            ),
        )
        val metaNsfwElem = startElemChunk(
            6,
            listOf(
                Triple(7, 0x03, 11), // name = tachiyomi.extension.nsfw
                Triple(8, 0x10, nsfw), // value = int
            ),
        )
        val totalSize = 8 + poolChunk.size + manifestElem.size + metaClassElem.size + metaNsfwElem.size
        return ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0003) // RES_XML_TYPE
            putShort(8)
            putInt(totalSize)
            put(poolChunk)
            put(manifestElem)
            put(metaClassElem)
            put(metaNsfwElem)
        }.array()
    }
}
