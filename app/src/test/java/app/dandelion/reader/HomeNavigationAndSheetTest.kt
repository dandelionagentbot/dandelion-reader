package app.dandelion.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import app.dandelion.reader.data.BookEntity
import app.dandelion.reader.data.DownloadEntity
import app.dandelion.reader.data.LibraryBook
import app.dandelion.reader.data.ReadingMode
import app.dandelion.reader.data.ReadingProgress
import app.dandelion.reader.ui.Destination
import app.dandelion.reader.ui.LibraryQuery
import app.dandelion.reader.ui.LibraryUi
import app.dandelion.reader.ui.partitionBooksByDestination
import app.dandelion.reader.ui.sheetScrollGuard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeNavigationAndSheetTest {

    @Test
    fun sheetScrollGuardAbsorbsBottomEdgeScrollAndFling() = runBlocking {
        val guard = sheetScrollGuard()

        // Scrolling down past the lowest setting (finger drags up -> negative Y)
        assertEquals(
            Offset(0f, -120f),
            guard.onPostScroll(
                consumed = Offset(0f, -40f),
                available = Offset(0f, -120f),
                source = NestedScrollSource.UserInput,
            ),
        )
        assertEquals(
            Offset(0f, -85f),
            guard.onPostScroll(
                consumed = Offset.Zero,
                available = Offset(0f, -85f),
                source = NestedScrollSource.SideEffect,
            ),
        )
        assertEquals(
            Velocity(0f, -2400f),
            guard.onPostFling(
                consumed = Velocity(0f, -1200f),
                available = Velocity(0f, -2400f),
            ),
        )
        assertEquals(
            Velocity(0f, -1800f),
            guard.onPostFling(
                consumed = Velocity.Zero,
                available = Velocity(0f, -1800f),
            ),
        )
    }

    @Test
    fun sheetScrollGuardAllowsTopDismissDragButBlocksTopFlingOvershoot() = runBlocking {
        val guard = sheetScrollGuard()

        // Pulling down at the top of the sheet with a finger must pass through to dismiss the sheet.
        assertEquals(
            Offset.Zero,
            guard.onPostScroll(
                consumed = Offset.Zero,
                available = Offset(0f, 90f),
                source = NestedScrollSource.UserInput,
            ),
        )
        // Releasing a downward sheet drag (inner scroll consumed 0 velocity) must pass through.
        assertEquals(
            Velocity.Zero,
            guard.onPostFling(
                consumed = Velocity.Zero,
                available = Velocity(0f, 1500f),
            ),
        )
        // Flinging back to the top of the list (SideEffect scroll & non-zero consumed fling velocity)
        // must be absorbed so it does not jolt or accidentally dismiss the sheet.
        assertEquals(
            Offset(0f, 60f),
            guard.onPostScroll(
                consumed = Offset(0f, 100f),
                available = Offset(0f, 60f),
                source = NestedScrollSource.SideEffect,
            ),
        )
        assertEquals(
            Velocity(0f, 1400f),
            guard.onPostFling(
                consumed = Velocity(0f, 900f),
                available = Velocity(0f, 1400f),
            ),
        )

        // If the user dragged the sheet downward via UserInput at the top edge, downward fling
        // velocity must pass straight through to dismiss even if some inner velocity was consumed.
        assertEquals(
            Offset.Zero,
            guard.onPostScroll(
                consumed = Offset(0f, 12f),
                available = Offset(0f, 110f),
                source = NestedScrollSource.UserInput,
            ),
        )
        assertEquals(
            Velocity.Zero,
            guard.onPostFling(
                consumed = Velocity(0f, 40f),
                available = Velocity(0f, 800f),
            ),
        )
    }

    @Test
    fun partitionBooksByDestinationPreparesAllThreeTabsIndependently() {
        val alpha = libraryBook(
            id = "alpha",
            title = "Botanical Notes",
            author = "Ada",
            available = true,
            progress = ReadingProgress("alpha", page = 4, pageCount = 20, offset = 0.25f, mode = ReadingMode.CONTINUOUS, lastRead = 1000L),
            downloaded = true,
        )
        val beta = libraryBook(
            id = "beta",
            title = "Alpine Field Guide",
            author = "Zoe",
            available = true,
            progress = ReadingProgress("beta", page = 12, pageCount = 40, offset = 0.3f, mode = ReadingMode.BOOK, lastRead = 5000L),
            downloaded = false,
        )
        val finished = libraryBook(
            id = "finished",
            title = "Cedar Woods",
            author = "Ada",
            available = true,
            progress = ReadingProgress("finished", page = 19, pageCount = 20, offset = 1f, mode = ReadingMode.CONTINUOUS, finished = true, lastRead = 9000L),
            downloaded = true,
        )
        val offlineOnly = libraryBook(
            id = "offline",
            title = "Archived Monograph",
            author = "Ada",
            available = false,
            progress = null,
            downloaded = true,
        )

        val partitioned = partitionBooksByDestination(
            all = listOf(alpha, beta, finished, offlineOnly),
            filter = LibraryQuery(destination = Destination.LIBRARY),
        )

        // Library tab: available books sorted alphabetically by title.
        assertEquals(listOf("beta", "alpha", "finished"), partitioned[Destination.LIBRARY]?.map { it.book.id })
        // Reading tab: in-progress (started & !finished) sorted by most recently read.
        assertEquals(listOf("beta", "alpha"), partitioned[Destination.READING]?.map { it.book.id })
        // Downloaded tab: READY downloads (including removed-from-server books) sorted alphabetically.
        assertEquals(listOf("offline", "alpha", "finished"), partitioned[Destination.DOWNLOADED]?.map { it.book.id })

        val ui = LibraryUi(
            books = partitioned[Destination.LIBRARY].orEmpty(),
            allBooks = listOf(alpha, beta, finished, offlineOnly),
            query = LibraryQuery(destination = Destination.LIBRARY),
            booksByDestination = partitioned,
        )
        assertEquals(listOf("beta", "alpha"), ui.booksFor(Destination.READING).map { it.book.id })
        assertEquals(listOf("offline", "alpha", "finished"), ui.booksFor(Destination.DOWNLOADED).map { it.book.id })
    }

    @Test
    fun partitionBooksByDestinationAppliesSearchAndFiltersAcrossAllTabs() {
        val ada = libraryBook(
            id = "ada",
            title = "Moss Atlas",
            author = "Ada",
            tags = listOf("botany"),
            available = true,
            progress = ReadingProgress("ada", page = 2, pageCount = 10, offset = 0.2f, mode = ReadingMode.CONTINUOUS, lastRead = 2000L),
            downloaded = true,
        )
        val zoe = libraryBook(
            id = "zoe",
            title = "Star Charts",
            author = "Zoe",
            tags = listOf("astronomy"),
            available = true,
            progress = ReadingProgress("zoe", page = 5, pageCount = 10, offset = 0.5f, mode = ReadingMode.CONTINUOUS, lastRead = 4000L),
            downloaded = true,
        )

        val byTag = partitionBooksByDestination(
            all = listOf(ada, zoe),
            filter = LibraryQuery(destination = Destination.LIBRARY, filterKind = "tag", filter = "botany"),
        )
        assertEquals(listOf("ada"), byTag[Destination.LIBRARY]?.map { it.book.id })
        assertEquals(listOf("ada"), byTag[Destination.READING]?.map { it.book.id })
        assertEquals(listOf("ada"), byTag[Destination.DOWNLOADED]?.map { it.book.id })

        val bySearch = partitionBooksByDestination(
            all = listOf(ada, zoe),
            filter = LibraryQuery(destination = Destination.DOWNLOADED, text = "star"),
        )
        assertEquals(listOf("zoe"), bySearch[Destination.LIBRARY]?.map { it.book.id })
        assertEquals(listOf("zoe"), bySearch[Destination.READING]?.map { it.book.id })
        assertEquals(listOf("zoe"), bySearch[Destination.DOWNLOADED]?.map { it.book.id })
    }

    private fun libraryBook(
        id: String,
        title: String,
        author: String,
        tags: List<String> = emptyList(),
        available: Boolean = true,
        progress: ReadingProgress? = null,
        downloaded: Boolean = false,
    ): LibraryBook = LibraryBook(
        book = BookEntity(
            id = id,
            libraryKey = "lib",
            remoteId = id,
            title = title,
            authors = listOf(author),
            tags = tags,
            pdfUrl = "https://example.test/$id.pdf",
            pdfBytes = 1024L,
            searchText = "$title $author ${tags.joinToString(" ")}".lowercase(),
            available = available,
        ),
        download = if (downloaded) DownloadEntity(id, DownloadEntity.READY, bytes = 1024L, total = 1024L, path = "/tmp/$id.pdf") else null,
        progress = progress,
    )
}
