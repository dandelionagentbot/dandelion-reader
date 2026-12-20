package app.dandelion.reader

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.PdfExport
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PdfExportTest {
    @get:Rule val directory = TemporaryFolder()
    private val context: Application get() = ApplicationProvider.getApplicationContext()
    private val samplePdf get() = requireNotNull(javaClass.getResourceAsStream("/fixtures/valid.pdf")).use { it.readBytes() }

    @Test fun `sanitizePdfFileName cleans unsafe characters and normalizes extension`() {
        assertEquals("Dune.pdf", PdfExport.sanitizePdfFileName("Dune"))
        assertEquals("Field Notes Vol. 1 Draft.pdf", PdfExport.sanitizePdfFileName("Field Notes: Vol. 1 / Draft?"))
        assertEquals("paper.pdf", PdfExport.sanitizePdfFileName("paper.PDF"))
        assertEquals("book.pdf", PdfExport.sanitizePdfFileName("   ...///???   "))
        assertEquals("book.pdf", PdfExport.sanitizePdfFileName(".pdf"))

        val longTitle = "A".repeat(150)
        val sanitizedLong = PdfExport.sanitizePdfFileName(longTitle)
        assertTrue(sanitizedLong.endsWith(".pdf"))
        assertEquals(104, sanitizedLong.length)

        // Ensure surrogate pair at boundary is never split.
        val emojiBoundary = "B".repeat(99) + "\uD83D\uDCD6" + "extra"
        val sanitizedEmoji = PdfExport.sanitizePdfFileName(emojiBoundary)
        assertEquals("B".repeat(99) + ".pdf", sanitizedEmoji)
    }

    @Test fun `stageForShare exposes human readable filename and prunes stale cache entries`() {
        val source = directory.newFile("a1b2c3d4e5.pdf").apply { writeBytes(samplePdf) }
        val sharedRoot = File(context.cacheDir, "shared").apply { mkdirs() }
        val now = 10_000_000_000L

        val staleBucket = File(sharedRoot, "stale1234567").apply { mkdirs() }
        val staleFile = File(staleBucket, "Old.pdf").apply { writeText("old") }
        staleBucket.setLastModified(now - 25L * 60 * 60 * 1000)

        val recentBucket = File(sharedRoot, "recent123456").apply { mkdirs() }
        val recentFile = File(recentBucket, "Recent.pdf").apply { writeText("recent") }
        recentBucket.setLastModified(now - 60_000L)

        val staged = PdfExport.stageForShare(context, source, "Botanical Notes: Vol. 2", "book-42", nowMs = now)
        assertEquals("Botanical Notes Vol. 2.pdf", staged.name)
        assertArrayEquals(samplePdf, staged.readBytes())
        assertFalse("Stale shared cache should be pruned", staleFile.exists())
        assertTrue("Recent shared cache should be kept", recentFile.exists())

        // Re-staging the same book with a new title cleans up the prior staged file in that bucket.
        val restaged = PdfExport.stageForShare(context, source, "Botanical Notes Revised", "book-42", nowMs = now + 1000L)
        assertEquals("Botanical Notes Revised.pdf", restaged.name)
        assertFalse(staged.exists())
        assertArrayEquals(samplePdf, restaged.readBytes())
    }

    @Test fun `shareIntent builds FileProvider chooser with read grant and clipData`() {
        val source = directory.newFile("hashed.pdf").apply { writeBytes(samplePdf) }
        val staged = PdfExport.stageForShare(context, source, "Cedar Woods", "book-99")
        val chooser = PdfExport.shareIntent(context, staged, "Cedar Woods")

        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertTrue(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)

        val target = if (Build.VERSION.SDK_INT >= 33) {
            chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            chooser.getParcelableExtra(Intent.EXTRA_INTENT)
        }
        assertNotNull(target)
        assertEquals(Intent.ACTION_SEND, target!!.action)
        assertEquals("application/pdf", target.type)
        assertEquals("Cedar Woods", target.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals("Cedar Woods.pdf", target.getStringExtra(Intent.EXTRA_TITLE))
        assertTrue(target.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)

        val streamUri = if (Build.VERSION.SDK_INT >= 33) {
            target.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            target.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        assertNotNull(streamUri)
        assertEquals("content", streamUri!!.scheme)
        assertEquals("${context.packageName}.fileprovider", streamUri.authority)
        assertTrue(streamUri.toString().endsWith("Cedar%20Woods.pdf"))
        assertEquals(streamUri, target.clipData?.getItemAt(0)?.uri)
    }

    @Test fun `exportToUri copies exact PDF bytes and rejects missing sources`() {
        val source = directory.newFile("source.pdf").apply { writeBytes(samplePdf) }
        val output = directory.newFile("exported.pdf")
        PdfExport.exportToUri(context, source, Uri.fromFile(output))
        assertArrayEquals(samplePdf, output.readBytes())

        val missing = File(directory.root, "does-not-exist.pdf")
        assertThrows(IOException::class.java) {
            PdfExport.exportToUri(context, missing, Uri.fromFile(output))
        }
    }
}
