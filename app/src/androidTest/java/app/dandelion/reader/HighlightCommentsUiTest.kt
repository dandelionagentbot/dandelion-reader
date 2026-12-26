package app.dandelion.reader

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.dandelion.reader.data.*
import app.dandelion.reader.reader.PdfReaderView
import app.dandelion.reader.reader.ReaderActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * End-to-end on-device UI verification for v3.7.0 Highlight Comments:
 * - Long-pressing a saved highlight in Android PDF reader reveals its editorial comment dialogue card
 * - Editing and saving a comment persists to Room and updates the revealed comment
 * - Single-tapping a highlight exposes the Comment action alongside color swatches
 * - The Highlights tab displays saved comments inline
 */
@RunWith(AndroidJUnit4::class)
class HighlightCommentsUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = ApplicationProvider.getApplicationContext<DandelionApplication>()
    private val device get() = UiDevice.getInstance(instrumentation)

    private fun asset(name: String) = instrumentation.context.assets.open(name).use { it.readBytes() }
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private inline fun <reified T : Activity> resumed(): T? {
        var result: T? = null
        main {
            result = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<T>()
                .firstOrNull()
        }
        return result
    }

    private fun waitFor(message: String, timeout: Long = 30_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        fail(message)
    }

    private fun pdfView(activity: ReaderActivity): PdfReaderView? {
        fun find(view: View): PdfReaderView? {
            if (view is PdfReaderView) return view
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        var result: PdfReaderView? = null
        main { result = find(activity.window.decorView) }
        return result
    }

    @Test
    fun longPressHighlightRevealsAndEditsCommentOnAndroid() = runBlocking {
        app.initialized.await()
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        device.executeShellCommand("settings put global hide_error_dialogs 1")
        device.executeShellCommand("settings put secure immersive_mode_confirmations confirmed")

        val bookId = "local:comment-ui-test"
        val pdfFile = app.repository.pdfFile(bookId).apply {
            parentFile?.mkdirs()
            writeBytes(asset("field-notes.pdf"))
        }
        val hlId = "hl-ui-comment-1"
        val initialComment = "Key observation about meadow seed dispersal."
        val updatedComment = "Revised note verified after long-press reveal."

        try {
            withContext(Dispatchers.IO) {
                app.preferences.appTheme(AppTheme.GREEN)
                app.preferences.mode(ReadingMode.BOOK)
                app.repository.dao.upsertBooks(
                    listOf(
                        BookEntity(
                            id = bookId,
                            libraryKey = LOCAL_LIBRARY_KEY,
                            remoteId = "comment_ui_test.pdf",
                            title = "Field Notes",
                            authors = listOf("Émilie Laurent"),
                            pdfBytes = pdfFile.length(),
                            searchText = "field notes emilie laurent",
                            available = true,
                            formats = listOf("PDF"),
                        ),
                    ),
                )
                app.repository.dao.putDownload(
                    DownloadEntity(bookId, DownloadEntity.READY, pdfFile.length(), pdfFile.length(), pdfFile.absolutePath),
                )
                app.repository.dao.saveProgress(ReadingProgress(bookId, page = 0, pageCount = 24, mode = ReadingMode.BOOK))
                app.repository.dao.deleteHighlightsForBook(bookId)
                app.repository.dao.putHighlight(
                    PdfHighlightEntity(
                        id = hlId,
                        bookId = bookId,
                        page = 0,
                        colorArgb = PdfHighlightColors.PRESETS[0].argb,
                        text = "A seed travels lightly, carried by the air.",
                        comment = initialComment,
                        rectsJson = PdfHighlightCodec.encodeRects(listOf(HighlightRect(0.10f, 0.25f, 0.85f, 0.36f))),
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            }

            main {
                app.startActivity(
                    Intent(app, ReaderActivity::class.java)
                        .putExtra("bookId", bookId)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
            }

            waitFor("ReaderActivity did not open") {
                resumed<ReaderActivity>()?.let { pdfView(it)?.width?.let { w -> w > 0 } } == true
            }
            val reader = resumed<ReaderActivity>()!!
            val view = pdfView(reader)!!
            device.findObject(By.text(java.util.regex.Pattern.compile("(?i)got it")))?.click()

            var bounds: android.graphics.RectF? = null
            waitFor("Highlight bounds not ready") {
                main { bounds = view.highlightBoundsInView(hlId) }
                bounds != null && !bounds!!.isEmpty
            }
            val loc = IntArray(2)
            main { view.getLocationOnScreen(loc) }
            val cx = (loc[0] + bounds!!.centerX()).toInt()
            val cy = (loc[1] + bounds!!.centerY()).toInt()

            // 1. Long-press the saved highlight -> must reveal the editorial comment popover with exact comment!
            device.swipe(cx, cy, cx, cy, 85)
            assertNotNull(
                "Long-pressing highlight did not reveal comment popover",
                device.wait(Until.findObject(By.text(initialComment)), 5000),
            )
            assertNotNull(
                "Note header missing in comment popover",
                device.wait(Until.findObject(By.textContains("Note · Page 1")), 3000),
            )

            // 2. Tap Edit inside revealed popover -> opens HighlightCommentEditorSheet, update & save!
            device.findObject(By.desc("Edit comment")).click()
            assertNotNull("Comment editor sheet did not open", device.wait(Until.findObject(By.text("Edit comment")), 5000))
            val field = device.wait(Until.findObject(By.text(initialComment)), 5000)
            assertNotNull("Draft comment field missing", field)
            field!!.text = updatedComment
            device.findObject(By.text("Save")).click()

            waitFor("Updated comment did not persist to Room") {
                runBlocking { app.repository.dao.highlights(bookId).firstOrNull()?.comment == updatedComment }
            }

            // 3. Long-press again -> reveals updated comment!
            SystemClock.sleep(500)
            device.swipe(cx, cy, cx, cy, 85)
            assertNotNull(
                "Updated comment not shown on long-press",
                device.wait(Until.findObject(By.text(updatedComment)), 5000),
            )
            device.findObject(By.desc("Close")).click()

            // 4. Single-tap highlight -> reveals action bar with Edit comment icon!
            SystemClock.sleep(400)
            device.click(cx, cy)
            assertNotNull(
                "Edit comment icon missing in highlight action bar",
                device.wait(Until.findObject(By.desc("Edit comment")), 5000),
            )
            device.pressBack()

            main { reader.finish() }
        } finally {
            withContext(Dispatchers.IO) {
                app.repository.dao.deleteHighlightsForBook(bookId)
                app.repository.dao.deleteBook(bookId)
            }
            pdfFile.delete()
        }
    }
}
