package app.dandelion.reader

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.text.TextRange
import app.dandelion.reader.data.*
import app.dandelion.reader.network.OpdsParser
import org.junit.Assert.*
import org.junit.Test

class SearchTest {
    private val books = OpdsParser().parse(OpdsParserTest.fixture("books.xml"), "https://host/opds", "home").books
    @Test fun `case accents partial words and token ordering match cached metadata`() {
        val book = books.first()
        listOf("FIELD", "emilie", "LAURENT", "nat", "quiet places", "gardens wild", "field emilie").forEach { query ->
            assertTrue(query, matchesSearch(book.searchText, query))
        }
        assertFalse(matchesSearch(book.searchText, "field atlas"))
    }
    @Test fun `tags series and descriptions are searchable without network`() {
        assertTrue(matchesSearch(books[0].searchText, "essays"))
        assertTrue(matchesSearch(books[0].searchText, "quiet places"))
        assertTrue(matchesSearch(books[0].searchText, "observation"))
        assertFalse(matchesSearch(books[1].searchText, "essays"))
    }
    @Test fun `Unicode normalization handles composed decomposed and common non decomposing letters`() {
        assertEquals(normalizeSearch("Émilie"), normalizeSearch("E\u0301MILIE"))
        assertEquals("lodz strasse oslo", normalizeSearch("Łódź Straße Øslo"))
        assertTrue(matchesSearch("any book", "  \n "))
    }
    @Test fun `TextFieldState keeps cursor at end across sequential characters and spaces`() {
        val state = TextFieldState()
        val phrase = "one piece volume 1"
        phrase.forEachIndexed { index, ch ->
            state.edit {
                replace(selection.start, selection.end, ch.toString())
            }
            assertEquals(phrase.substring(0, index + 1), state.text.toString())
            assertEquals(TextRange(index + 1), state.selection)
        }
        state.clearText()
        assertEquals("", state.text.toString())
        assertEquals(TextRange(0), state.selection)

        state.setTextAndPlaceCursorAtEnd("quiet places")
        assertEquals("quiet places", state.text.toString())
        assertEquals(TextRange("quiet places".length), state.selection)
    }
}
