package app.dandelion.reader

import app.dandelion.reader.data.*
import app.dandelion.reader.ui.Destination
import app.dandelion.reader.ui.LibraryQuery
import app.dandelion.reader.ui.partitionBooksByDestination
import org.junit.Assert.*
import org.junit.Test

class V250FeaturesTest {

    private fun book(
        id: String,
        title: String,
        authors: List<String>,
        series: String = "",
        tags: List<String> = emptyList(),
        seenAt: Long = 0L,
        progress: ReadingProgress? = null,
        downloaded: Boolean = false,
    ): LibraryBook = LibraryBook(
        book = BookEntity(
            id = id,
            libraryKey = "lib",
            remoteId = id,
            title = title,
            authors = authors,
            series = series,
            tags = tags,
            pdfUrl = "https://example.test/$id.pdf",
            searchText = normalizeSearch("$title ${authors.joinToString(" ")} $series ${tags.joinToString(" ")}"),
            seenAt = seenAt,
            available = true,
        ),
        progress = progress,
        download = if (downloaded) DownloadEntity(id, DownloadEntity.READY, bytes = 2048L, total = 2048L, path = "/tmp/$id.pdf") else null,
    )

    @Test
    fun booksLibraryParitySupportsSortingAndCombinableMultiFilters() {
        val b1 = book(
            id = "b1",
            title = "Dune",
            authors = listOf("Frank Herbert"),
            series = "Dune Chronicles",
            tags = listOf("sci-fi", "classic"),
            seenAt = 100L,
            progress = ReadingProgress("b1", page = 10, pageCount = 100, started = true, finished = false, lastRead = 500L),
            downloaded = true,
        )
        val b2 = book(
            id = "b2",
            title = "Children of Dune",
            authors = listOf("Frank Herbert"),
            series = "Dune Chronicles",
            tags = listOf("sci-fi"),
            seenAt = 300L,
            progress = null,
            downloaded = false,
        )
        val b3 = book(
            id = "b3",
            title = "A Wizard of Earthsea",
            authors = listOf("Ursula K. Le Guin"),
            series = "Earthsea",
            tags = listOf("fantasy", "classic"),
            seenAt = 200L,
            progress = ReadingProgress("b3", page = 50, pageCount = 50, started = true, finished = true, lastRead = 900L),
            downloaded = true,
        )
        val all = listOf(b1, b2, b3)

        // Sort by LAST_READ descending
        val byLastRead = partitionBooksByDestination(
            all,
            LibraryQuery(sort = BookSort.LAST_READ, ascending = false),
        )[Destination.LIBRARY]!!.map { it.book.id }
        assertEquals(listOf("b3", "b1", "b2"), byLastRead)

        // Sort by RECENTLY_ADDED descending
        val byRecent = partitionBooksByDestination(
            all,
            LibraryQuery(sort = BookSort.RECENTLY_ADDED, ascending = false),
        )[Destination.LIBRARY]!!.map { it.book.id }
        assertEquals(listOf("b2", "b3", "b1"), byRecent)

        // Sort by UNREAD_FIRST ascending: unread (b2) -> reading (b1) -> finished (b3)
        val byUnreadFirst = partitionBooksByDestination(
            all,
            LibraryQuery(sort = BookSort.UNREAD_FIRST, ascending = true),
        )[Destination.LIBRARY]!!.map { it.book.id }
        assertEquals(listOf("b2", "b1", "b3"), byUnreadFirst)

        // Sort by SERIES ascending
        val bySeries = partitionBooksByDestination(
            all,
            LibraryQuery(sort = BookSort.SERIES, ascending = true),
        )[Destination.LIBRARY]!!.map { it.book.id }
        assertEquals(listOf("b2", "b1", "b3"), bySeries)

        // Combinable multi-filters: series + downloadedOnly + tag + status
        val combined = partitionBooksByDestination(
            all,
            LibraryQuery(
                seriesFilter = "Dune Chronicles",
                downloadedOnly = true,
                tagFilter = "classic",
                statusFilter = BookStatusFilter.READING,
            ),
        )[Destination.LIBRARY]!!.map { it.book.id }
        assertEquals(listOf("b1"), combined)

        val combinedMismatch = partitionBooksByDestination(
            all,
            LibraryQuery(
                seriesFilter = "Dune Chronicles",
                statusFilter = BookStatusFilter.FINISHED,
            ),
        )[Destination.LIBRARY]!!
        assertTrue(combinedMismatch.isEmpty())
    }

    @Test
    fun findMatchingLibraryBookNormalizesAccentsAndDisambiguatesByAuthor() {
        val cafeByA = book(id = "a", title = "Café Stories", authors = listOf("Émilie Laurent"))
        val cafeByB = book(id = "b", title = "Cafe Stories", authors = listOf("Marcus Reed"))
        val library = listOf(cafeByA, cafeByB)

        val matchedA = findMatchingLibraryBook("cafe stories", listOf("Emilie Laurent"), library)
        assertEquals("a", matchedA?.book?.id)

        val matchedB = findMatchingLibraryBook("CAFÉ STORIES", listOf("Marcus Reed"), library)
        assertEquals("b", matchedB?.book?.id)

        val noMatch = findMatchingLibraryBook("Unknown Atlas", listOf("Someone"), library)
        assertNull(noMatch)
    }

    @Test
    fun v250PreferencesAndMangaBackgroundDefaultsAreConsistent() {
        val defaults = AppPreferences()
        assertTrue(defaults.volumeKeyNavigation)
        assertFalse(defaults.readerMiniHud)
        assertTrue(defaults.hapticChapterSwipe)
        assertEquals(3, defaults.bookGridColumns)
        assertEquals(BookSort.ALPHABETICAL, defaults.bookSort)
        assertTrue(defaults.bookSortAscending)
        assertFalse(defaults.bookGroupBySeries)

        assertEquals("Match Theme", MangaBackground.INK.label)
        assertEquals("Dark Ink", MangaBackground.DARK_INK.label)
        assertEquals(4, MangaBackground.entries.size)
    }
}
