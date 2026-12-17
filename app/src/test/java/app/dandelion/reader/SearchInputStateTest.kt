package app.dandelion.reader

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.text.TextRange
import app.dandelion.reader.data.BookEntity
import app.dandelion.reader.data.LibraryBook
import app.dandelion.reader.data.MangaLibraryFilter
import app.dandelion.reader.data.MangaSeriesEntity
import app.dandelion.reader.data.MangaSeriesWithCategories
import app.dandelion.reader.data.buildMangaSearchText
import app.dandelion.reader.data.filterAndSortMangaLibrary
import app.dandelion.reader.data.normalizeSearch
import app.dandelion.reader.ui.Destination
import app.dandelion.reader.ui.LibraryQuery
import app.dandelion.reader.ui.partitionBooksByDestination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchInputStateTest {

    @Test
    fun textFieldStateNeverReordersCharactersOrSpacesDuringAsyncBookFiltering() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = TextFieldState()
            val queryFlow = MutableStateFlow("")
            val books = listOf(
                LibraryBook(
                    book = BookEntity(
                        id = "1",
                        libraryKey = "k",
                        remoteId = "1",
                        title = "Field Notes Vol 2",
                        authors = listOf("Emilie Laurent"),
                        tags = listOf("Nature"),
                        searchText = normalizeSearch("Field Notes Vol 2 Emilie Laurent Nature"),
                        available = true,
                    ),
                    progress = null,
                    download = null,
                ),
                LibraryBook(
                    book = BookEntity(
                        id = "2",
                        libraryKey = "k",
                        remoteId = "2",
                        title = "Starlight Atlas",
                        authors = listOf("Other Author"),
                        tags = listOf("Space"),
                        searchText = normalizeSearch("Starlight Atlas Other Author Space"),
                        available = true,
                    ),
                    progress = null,
                    download = null,
                ),
            )

            scope.launch {
                snapshotFlow { state.text.toString() }
                    .distinctUntilChanged()
                    .collect { queryFlow.value = it }
            }

            // Mirrors LibraryViewModel's async Dispatchers.Default filtering pipeline
            val uiFlow = queryFlow
                .map { text ->
                    delay(10)
                    val query = LibraryQuery(Destination.LIBRARY, text)
                    query to partitionBooksByDestination(books, query)
                }
                .flowOn(Dispatchers.Default)
                .stateIn(scope, SharingStarted.Eagerly, LibraryQuery() to emptyMap())

            val phrase = "field notes vol 2"
            phrase.forEachIndexed { idx, ch ->
                state.edit { replace(selection.start, selection.end, ch.toString()) }
                Snapshot.sendApplyNotifications()
                assertEquals(phrase.substring(0, idx + 1), state.text.toString())
                assertEquals(TextRange(idx + 1), state.selection)
            }

            val (syncedQuery, byDest) = withTimeout(5_000) {
                uiFlow.first { it.first.text == phrase }
            }
            assertEquals(phrase, syncedQuery.text)
            assertEquals(listOf("1"), byDest[Destination.LIBRARY]?.map { it.book.id })
            assertEquals(phrase, state.text.toString())
            assertEquals(TextRange(phrase.length), state.selection)

            // Clear and verify both state and filtered results recover
            state.clearText()
            Snapshot.sendApplyNotifications()
            val (clearedQuery, allByDest) = withTimeout(5_000) {
                uiFlow.first { it.first.text.isEmpty() && it.second[Destination.LIBRARY]?.size == 2 }
            }
            assertEquals("", clearedQuery.text)
            assertEquals(2, allByDest[Destination.LIBRARY]?.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun textFieldStateNeverReordersCharactersOrSpacesDuringAsyncMangaFiltering() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = TextFieldState()
            val queryFlow = MutableStateFlow("")
            val series = listOf(
                MangaSeriesWithCategories(
                    series = MangaSeriesEntity(
                        id = "m1",
                        serverId = "s",
                        remoteId = 1,
                        title = "Omniscient Reader",
                        author = "SingNsong",
                        searchText = buildMangaSearchText("Omniscient Reader", "SingNsong", "", listOf("Action")),
                    ),
                    categoryIds = setOf(1),
                ),
                MangaSeriesWithCategories(
                    series = MangaSeriesEntity(
                        id = "m2",
                        serverId = "s",
                        remoteId = 2,
                        title = "Vagabond",
                        author = "Takehiko Inoue",
                        searchText = buildMangaSearchText("Vagabond", "Takehiko Inoue", "", listOf("Seinen")),
                    ),
                    categoryIds = setOf(1),
                ),
            )

            scope.launch {
                snapshotFlow { state.text.toString() }
                    .distinctUntilChanged()
                    .collect { queryFlow.value = it }
            }

            val uiFlow = queryFlow
                .map { text ->
                    delay(10)
                    val filter = MangaLibraryFilter(query = text)
                    filter to filterAndSortMangaLibrary(series, filter)
                }
                .flowOn(Dispatchers.Default)
                .stateIn(scope, SharingStarted.Eagerly, MangaLibraryFilter() to emptyList())

            val phrase = "omniscient reader"
            phrase.forEachIndexed { idx, ch ->
                state.edit { replace(selection.start, selection.end, ch.toString()) }
                Snapshot.sendApplyNotifications()
                assertEquals(phrase.substring(0, idx + 1), state.text.toString())
                assertEquals(TextRange(idx + 1), state.selection)
            }

            val (syncedFilter, filtered) = withTimeout(5_000) {
                uiFlow.first { it.first.query == phrase }
            }
            assertEquals(phrase, syncedFilter.query)
            assertEquals(listOf("m1"), filtered.map { it.series.id })
            assertEquals(phrase, state.text.toString())
            assertEquals(TextRange(phrase.length), state.selection)

            // Programmatic replace places cursor cleanly at end
            state.setTextAndPlaceCursorAtEnd("vagabond")
            Snapshot.sendApplyNotifications()
            assertEquals(TextRange("vagabond".length), state.selection)
            val (_, filtered2) = withTimeout(5_000) {
                uiFlow.first { it.first.query == "vagabond" }
            }
            assertEquals(listOf("m2"), filtered2.map { it.series.id })
        } finally {
            scope.cancel()
        }
    }
}
