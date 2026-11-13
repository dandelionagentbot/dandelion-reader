package app.dandelion.reader

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.dandelion.reader.data.*
import app.dandelion.reader.network.Connection
import app.dandelion.reader.reader.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class CoreDeviceTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun fixture(name: String): File = File(context.cacheDir, name).also { file ->
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input -> file.outputStream().use(input::copyTo) }
    }
    @Test fun platformXmlParserReadsCalibreMetadataAndRejectsDeclarations() {
        val xml = InstrumentationRegistry.getInstrumentation().context.assets.open("books.xml").bufferedReader().use { it.readText() }
        val parser = app.dandelion.reader.network.OpdsParser()
        val feed = parser.parse(xml, "https://fixture.example/calibre/opds", "device-test")
        assertEquals(2, feed.books.size)
        assertTrue(feed.books[0].pdfUrl!!.endsWith("/1/pdf")); assertNull(feed.books[1].pdfUrl)
        val unsafe = "<!DOCTYPE feed [<!ENTITY x SYSTEM 'file:///etc/passwd'>]>" + xml.substringAfter("?>")
        assertTrue(runCatching { parser.parse(unsafe, "https://fixture.example/opds", "device-test") }.isFailure)
    }
    @Test fun actualPlatformRendererValidatesMixedSizePdf() = runBlocking {
        val file = fixture("field-notes.pdf")
        assertEquals(24, withContext(Dispatchers.IO) { AndroidPdfValidator().validate(file) })
        val engine = PdfEngine.open(file)
        try {
            assertEquals(24, engine.pages.size)
            assertTrue(engine.pages[0].height > engine.pages[0].width)
            assertTrue(engine.pages[5].width > engine.pages[5].height)
            val level = PdfEngine.levelForScale(1f)
            engine.request(listOf(RenderKey(0), RenderKey(0, level, 0, 0)))
            withTimeout(30_000) { while (engine.bitmap(RenderKey(0, level, 0, 0)) == null) delay(50) }
            assertTrue(engine.bitmap(RenderKey(0))!!.width > 0)
            assertNotEquals("The rendered fixture is blank", android.graphics.Color.WHITE, engine.bitmap(RenderKey(0))!!.getPixel(10, 10))
        } finally { engine.close(); file.delete() }
    }
    @Test fun thousandPageDocumentKeepsBitmapMemoryWithinBudget() = runBlocking {
        val file = fixture("thousand-pages.pdf")
        val engine = PdfEngine.open(file)
        try {
            assertEquals(1000, engine.pages.size)
            for (page in listOf(0, 1, 10, 50, 100, 200, 300, 400, 500, 600, 700, 800, 900, 999)) {
                val level = PdfEngine.levelForScale(2f)
                val keys = listOf(RenderKey(page), RenderKey(page, level, 0, 0), RenderKey(page, level, 1, 1))
                engine.request(keys)
                withTimeout(30_000) { while (engine.bitmap(keys.last()) == null) delay(50) }
                assertTrue("${engine.cacheBytes} > ${engine.cacheLimit}", engine.cacheBytes <= engine.cacheLimit)
            }
        } finally { engine.close(); file.delete() }
    }
    @Test fun keystoreCiphertextRoundTripsWithoutPlaintextCredentials() = runBlocking {
        (context as DandelionApplication).initialized.await()
        val prefs = context.getSharedPreferences("connection.v1", Context.MODE_PRIVATE)
        val previous = prefs.getString("sealed", null)
        try {
            val connection = Connection("https://shelf.tail123.ts.net:8443/books/opds", "device-reader", "device-test-password", false)
            withContext(Dispatchers.IO) { SecureConnectionStore(context).save(connection) }
            val serialized = prefs.getString("sealed", "").orEmpty()
            assertFalse(serialized.contains(connection.username)); assertFalse(serialized.contains(connection.password)); assertFalse(serialized.contains("https"))
            val reloaded = SecureConnectionStore(context)
            withContext(Dispatchers.IO) { reloaded.load() }
            assertEquals(connection.endpoint, reloaded.connection.value?.endpoint)
            assertEquals(connection.password, reloaded.connection.value?.password)
        } finally { prefs.edit().apply { if (previous == null) remove("sealed") else putString("sealed", previous) }.commit() }
    }
    @Test fun roomOnDeviceRetainsProgressAfterFileRemovalAndReopen() = runBlocking {
        val name = "device-test.db"
        context.deleteDatabase(name)
        var db = Room.databaseBuilder(context, LibraryDatabase::class.java, name).build()
        try {
            val progress = ReadingProgress("book", 57, 1000, .487f, ReadingMode.BOOK, lastRead = 4000)
            db.library().saveProgress(progress)
            db.library().putDownload(DownloadEntity("book", DownloadEntity.READY, path = "/private/file"))
            db.library().deleteDownload("book")
            db.close(); db = Room.databaseBuilder(context, LibraryDatabase::class.java, name).build()
            assertEquals(progress, db.library().progress("book"))
            assertNull(db.library().download("book"))
        } finally { db.close(); context.deleteDatabase(name) }
    }
}
