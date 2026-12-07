package app.dandelion.reader

import app.dandelion.reader.network.*
import org.junit.Assert.*
import org.junit.Test

class OpdsParserTest {
    private val parser = OpdsParser()
    @Test fun `Calibre XHTML metadata UUID authors and exact PDF link are preserved`() {
        val feed = parser.parse(fixture("books.xml"), "https://shelf.ts.net:8443/calibre/opds/books/letter/00", "home", 99)
        val book = feed.books.first()
        assertEquals("urn:uuid:f015d244-59e8-42d4-b32d-bdbd6912a5aa", book.remoteId)
        assertEquals(listOf("Émilie Laurent", "Martin North"), book.authors)
        assertEquals(listOf("Nature", "Essays"), book.tags)
        assertEquals("Quiet Places [2.00]", book.series)
        assertTrue(book.description.contains("wild gardens & close observation."))
        assertEquals("https://shelf.ts.net:8443/calibre/opds/download/1/pdf", book.pdfUrl)
        assertEquals(12345L, book.pdfBytes)
        assertEquals(99L, book.seenAt)
        assertEquals("https://shelf.ts.net:8443/calibre/opds/books/letter/00?offset=2", feed.next)
        assertEquals("https://shelf.ts.net:8443/calibre/opds/cover/1", book.coverUrl)
    }
    @Test fun `non PDF formats never become acquisition substitutes`() {
        val book = parser.parse(fixture("books.xml"), "https://host/calibre/opds", "home").books[1]
        assertNull(book.pdfUrl)
        assertEquals("The Quiet Atlas", book.title)
    }
    @Test fun `IDs survive title edits and are scoped to server`() {
        val xml = fixture("books.xml")
        val first = parser.parse(xml, "https://host/calibre/opds", "home").books[0]
        val edited = parser.parse(xml.replace("Field Notes", "A different title"), "https://host/calibre/opds", "home").books[0]
        val other = parser.parse(xml, "https://other/calibre/opds", "other").books[0]
        assertEquals(first.id, edited.id); assertNotEquals(first.id, other.id)
    }
    @Test fun `advertised search templates retain braces and reverse proxy prefix`() {
        val feed = parser.parse(fixture("index.xml"), "https://host/calibre/opds", "home")
        assertEquals("https://host/calibre/opds/search/{searchTerms}", feed.search?.href)
        assertEquals(3, feed.navigation.size)
    }
    @Test fun `namespaced Atom and xml base resolve nested relative links`() {
        val xml = """<a:feed xmlns:a="http://www.w3.org/2005/Atom" xml:base="/prefix/"><a:entry xml:base="books/"><a:title>Test</a:title><a:id>urn:uuid:1234</a:id><a:link rel="http://opds-spec.org/acquisition" type="application/pdf" href="7.pdf"/></a:entry></a:feed>"""
        val book = parser.parse(xml, "https://host/opds", "home").books.single()
        assertEquals("https://host/prefix/books/7.pdf", book.pdfUrl)
    }
    @Test fun `OpenSearch description only chooses advertised Atom template`() {
        val xml = """<OpenSearchDescription xmlns="http://a9.com/-/spec/opensearch/1.1/"><Url type="text/html" template="/web?q={searchTerms}"/><Url type="application/atom+xml" template="/calibre/opds/search?query={searchTerms}"/></OpenSearchDescription>"""
        assertEquals("https://host/calibre/opds/search?query={searchTerms}", parser.searchDescription(xml, "https://host/calibre/opds/osd"))
    }
    @Test fun `DTD and external entities are rejected before parsing`() {
        val xml = """<!DOCTYPE feed [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><feed xmlns="http://www.w3.org/2005/Atom"><title>&xxe;</title></feed>"""
        assertThrows(CatalogException::class.java) { parser.parse(xml, "https://host/opds", "home") }
    }
    @Test fun `HTML login pages are not mistaken for an empty library`() {
        assertThrows(CatalogException::class.java) { parser.parse("<html><title>Sign in</title></html>", "https://host/opds", "home") }
    }
    @Test fun `truncated feeds fail without returning partial metadata`() {
        assertThrows(CatalogException::class.java) { parser.parse(fixture("books.xml").dropLast(30), "https://host/opds", "home") }
    }
    @Test fun `Calibre metadata records without any files or cover remain visible as PDF unavailable`() {
        val xml = """<feed xmlns="http://www.w3.org/2005/Atom"><entry><id>urn:uuid:empty-record</id><title>Waiting for a PDF</title></entry></feed>"""
        val book = parser.parse(xml, "https://host/opds", "home").books.single()
        assertEquals("Waiting for a PDF", book.title)
        assertNull(book.pdfUrl); assertNull(book.coverUrl)
    }
    @Test fun `plainText decodes numeric and typography HTML entities without double unescaping`() {
        val text = OpdsParser.plainText("<p>Don&#8217;t panic &mdash; read &amp;lt;books&amp;gt; &apos;now&#x2019; &hellip;</p>")
        assertEquals("Don\u2019t panic — read &lt;books&gt; 'now\u2019 …", text)
    }
    @Test fun `fallback octet-stream PDF link handles uppercase and MIME parameters`() {
        val xml = """<feed xmlns="http://www.w3.org/2005/Atom"><entry><id>urn:uuid:oct</id><title>Scan</title><link rel="http://opds-spec.org/acquisition" title="PDF" type="Application/Octet-Stream; charset=binary" href="/dl/scan.pdf"/></entry></feed>"""
        val book = parser.parse(xml, "https://host/opds", "home").books.single()
        assertEquals("https://host/dl/scan.pdf", book.pdfUrl)
    }
    @Test fun `non xml base attribute does not hijack relative link resolution`() {
        val xml = """<feed xmlns="http://www.w3.org/2005/Atom" namespace="not-atom"><entry base="/wrong/"><id>urn:uuid:base</id><title>Base</title><link rel="http://opds-spec.org/acquisition" type="application/pdf" href="7.pdf"/></entry></feed>"""
        val book = parser.parse(xml, "https://host/calibre/opds/", "home").books.single()
        assertEquals("https://host/calibre/opds/7.pdf", book.pdfUrl)
    }
    companion object { fun fixture(name: String) = requireNotNull(OpdsParserTest::class.java.getResource("/fixtures/$name")).readText() }
}
