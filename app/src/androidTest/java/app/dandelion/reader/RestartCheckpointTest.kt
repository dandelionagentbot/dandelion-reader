package app.dandelion.reader

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.dandelion.reader.reader.PdfReaderView
import app.dandelion.reader.reader.ReaderActivity
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Run after ReaderJourneyTest, force-stop from the host, then invoke this class separately. */
@RunWith(AndroidJUnit4::class)
class RestartCheckpointTest {
    @Test fun checkpointSurvivesForceStopWithoutServer() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<DandelionApplication>()
        app.initialized.await()
        val connection = app.connections.connection.value
        assumeNotNull(connection)
        val book = app.repository.dao.books(connection!!.libraryKey).firstOrNull { it.title == "Wild Gardens" }
        assumeNotNull(book)
        val saved = app.repository.dao.progress(book!!.id)
        assumeNotNull(saved)
        // A normal fresh connectedDebugAndroidTest run can skip this dependent host-only check.
        org.junit.Assume.assumeTrue(saved!!.page == 17)
        assertNotNull(app.repository.localPdf(book.id))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync { app.startActivity(Intent(app, ReaderActivity::class.java).putExtra("bookId", book.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        fun find(view: View): PdfReaderView? {
            if (view is PdfReaderView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        var view: PdfReaderView? = null
        val end = SystemClock.elapsedRealtime() + 90_000
        while (view == null && SystemClock.elapsedRealtime() < end) {
            instrumentation.runOnMainSync {
                val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<ReaderActivity>().firstOrNull()
                view = activity?.let { find(it.window.decorView) }?.takeIf { it.width > 0 }
            }
            delay(100)
        }
        assertNotNull("Offline PDF failed to reopen after force-stop", view)
        assertEquals(17, view!!.position().page)
        assertEquals(saved.offset, view!!.position().fraction, .01f)
    }
}
