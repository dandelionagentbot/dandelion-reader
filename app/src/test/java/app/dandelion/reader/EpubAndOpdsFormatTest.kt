package app.dandelion.reader

import app.dandelion.reader.data.BookFormat
import app.dandelion.reader.data.defaultFormat
import app.dandelion.reader.data.downloadFormats
import app.dandelion.reader.data.readable
import app.dandelion.reader.epub.EpubBlock
import app.dandelion.reader.epub.EpubBook
import app.dandelion.reader.epub.EpubCustomFonts
import app.dandelion.reader.epub.InvalidEpub
import app.dandelion.reader.network.OpdsParser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubAndOpdsFormatTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun writeSampleEpub(file: File) {
        ZipOutputStream(file.outputStream()).use { zos ->
            fun add(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            add("mimetype", "application/epub+zip")
            add(
                "META-INF/container.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent(),
            )
            add(
                "OEBPS/content.opf",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Botanical Essays</dc:title>
                    <dc:creator>Clara Lindqvist</dc:creator>
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>
                """.trimIndent(),
            )
            add(
                "OEBPS/nav.xhtml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <nav epub:type="toc">
                      <ol>
                        <li><a href="ch1.xhtml">Chapter 1: Morning Light</a>
                          <ol><li><a href="ch1.xhtml#meadow">The Meadow</a></li></ol>
                        </li>
                        <li><a href="ch2.xhtml">Chapter 2: Winter Seeds</a></li>
                      </ol>
                    </nav>
                  </body>
                </html>
                """.trimIndent(),
            )
            add(
                "OEBPS/ch1.xhtml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <h1>Chapter 1: Morning Light</h1>
                    <p>Sunlight crosses the northern valley with quiet clarity.<a epub:type="noteref" href="ch2.xhtml#fn1"><sup>1</sup></a></p>
                    <blockquote id="meadow"><p>Every seed carries a miniature map of the wind.</p></blockquote>
                    <ul><li>First observation</li><li>Second observation</li></ul>
                    <script>alert('ignored')</script>
                  </body>
                </html>
                """.trimIndent(),
            )
            add(
                "OEBPS/ch2.xhtml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <h1>Chapter 2: Winter Seeds</h1>
                    <p>When frost settles across the ridges, dormant botanicals wait for spring.</p>
                    <aside id="fn1" epub:type="footnote"><p>Recorded in the alpine journal of 1924.</p></aside>
                  </body>
                </html>
                """.trimIndent(),
            )
        }
    }

    @Test
    fun epubParsesNestedTocBlocksFootnotesSearchAndProgress() {
        val epubFile = File(temp.root, "botanical.epub")
        writeSampleEpub(epubFile)
        assertEquals(2, EpubBook.validate(epubFile))

        EpubBook.open(epubFile).use { book ->
            assertEquals("Botanical Essays", book.title)
            assertEquals(listOf("Clara Lindqvist"), book.authors)
            assertEquals(2, book.sectionCount)
            assertEquals(3, book.toc.size)
            assertEquals(0, book.toc[0].depth)
            assertEquals(1, book.toc[1].depth)
            assertEquals("meadow", book.toc[1].fragment)

            val sec0 = book.section(0)
            assertTrue(sec0.blocks.any { it is EpubBlock.Heading && it.level == 1 })
            assertTrue(sec0.blocks.any { it is EpubBlock.Blockquote })
            assertTrue(sec0.blocks.any { it is EpubBlock.ListItem })
            assertFalse("Scripts must never leak into rendered text", sec0.text.text.contains("alert"))
            assertNotNull("Anchor #meadow should resolve to a block", sec0.anchors["meadow"])

            val note = book.resolveFootnote("OEBPS/ch2.xhtml#fn1", "1")
            assertNotNull(note)
            assertTrue(note!!.text.contains("alpine journal of 1924"))

            val hits = book.search("botanicals")
            assertEquals(1, hits.size)
            assertEquals(1, hits[0].section)
            assertEquals("Chapter 2: Winter Seeds", hits[0].chapterTitle)

            val midProgress = book.overallProgress(1, 0.5f)
            assertTrue("Expected weighted progress in (0.5, 1.0), got $midProgress", midProgress > 0.5f && midProgress < 1f)
            val (mappedSec, _) = book.positionForOverallProgress(midProgress)
            assertEquals(1, mappedSec)
        }
    }

    @Test(expected = InvalidEpub::class)
    fun invalidEpubIsRejected() {
        val bad = File(temp.root, "not-an-epub.epub").apply { writeText("plain text not a zip") }
        EpubBook.validate(bad)
    }

    @Test
    fun opdsParserExtractsPdfAndEpubFromCalibreWebAutomated() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:dc="http://purl.org/dc/terms/">
              <title>Calibre-Web Automated</title>
              <entry>
                <title>Dual Format Monograph</title>
                <id>urn:uuid:dual-1</id>
                <author><name>Ada Lovelace</name></author>
                <link rel="http://opds-spec.org/acquisition" type="application/pdf" href="/opds/download/10/pdf/" length="4200000" title="PDF"/>
                <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/opds/download/10/epub/" length="1100000" title="EPUB"/>
              </entry>
              <entry>
                <title>EPUB Only Novel</title>
                <id>urn:uuid:epub-2</id>
                <author><name>Ursula K. Le Guin</name></author>
                <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/opds/download/11/epub/" length="850000"/>
              </entry>
              <entry>
                <title>Octet Stream CWA EPUB</title>
                <id>urn:uuid:epub-3</id>
                <link rel="http://opds-spec.org/acquisition" type="application/octet-stream" href="/opds/download/12/epub/" length="500000"/>
              </entry>
            </feed>
        """.trimIndent()

        val feed = OpdsParser().parse(xml, "https://cwa.example.com/opds/books", "lib:cwa")
        assertEquals(3, feed.books.size)

        val dual = feed.books[0]
        assertTrue(dual.hasPdf)
        assertTrue(dual.readable)
        assertEquals("https://cwa.example.com/opds/download/10/pdf/", dual.pdfUrl)
        assertEquals("https://cwa.example.com/opds/download/10/epub/", dual.epubUrl)
        assertEquals(listOf(BookFormat.PDF, BookFormat.EPUB), dual.downloadFormats)
        assertEquals(BookFormat.PDF, dual.defaultFormat)

        val epubOnly = feed.books[1]
        assertFalse(epubOnly.hasPdf)
        assertTrue(epubOnly.readable)
        assertEquals("https://cwa.example.com/opds/download/11/epub/", epubOnly.epubUrl)
        assertEquals(listOf(BookFormat.EPUB), epubOnly.downloadFormats)
        assertEquals(BookFormat.EPUB, epubOnly.defaultFormat)

        val octetEpub = feed.books[2]
        assertTrue(octetEpub.readable)
        assertEquals("https://cwa.example.com/opds/download/12/epub/", octetEpub.epubUrl)
    }

    @Test
    fun customTtfFontManagerValidatesImportsListsAndDeletesSafely() {
        val fontsDir = File(temp.root, "fonts")

        // Header checks
        assertTrue(EpubCustomFonts.isValidFontHeader(byteArrayOf(0x00, 0x01, 0x00, 0x00, 0, 0, 0, 0, 0, 0, 0, 0)))
        assertTrue(EpubCustomFonts.isValidFontHeader("OTTO00000000".toByteArray()))
        assertTrue(EpubCustomFonts.isValidFontHeader("true00000000".toByteArray()))
        assertTrue(EpubCustomFonts.isValidFontHeader("ttcf00000000".toByteArray()))
        assertFalse(EpubCustomFonts.isValidFontHeader("not a font file".toByteArray()))

        // Reject invalid file
        val invalid = EpubCustomFonts.importFont(
            source = "plain text".byteInputStream(),
            originalFileName = "broken.ttf",
            fontsDir = fontsDir,
        )
        assertTrue(invalid.isFailure)
        assertTrue(EpubCustomFonts.listCustomFonts(fontsDir).isEmpty())

        // Import valid synthetic TrueType header payload
        val fakeTtf = ByteArray(64).apply {
            this[0] = 0x00; this[1] = 0x01; this[2] = 0x00; this[3] = 0x00
        }
        val imported = EpubCustomFonts.importFont(
            source = fakeTtf.inputStream(),
            originalFileName = "Literata_Regular.ttf",
            fontsDir = fontsDir,
        ).getOrThrow()
        assertEquals("Literata_Regular.ttf", imported.fileName)
        assertEquals("Literata Regular", imported.displayName)
        assertTrue(imported.file.isFile)

        // Stored key & path traversal safety
        val key = EpubCustomFonts.storedKey(imported.fileName)
        assertEquals("CUSTOM:Literata_Regular.ttf", key)
        assertEquals("Literata_Regular.ttf", EpubCustomFonts.customFileNameOrNull(key))
        assertNull(EpubCustomFonts.customFileNameOrNull("CUSTOM:../evil.ttf"))
        assertNull(EpubCustomFonts.customFileNameOrNull("SERIF"))
        assertEquals(imported.file.canonicalFile, EpubCustomFonts.resolveStoredFontFile(key, fontsDir)?.canonicalFile)

        // Duplicate import gets unique name
        val dup = EpubCustomFonts.importFont(
            source = fakeTtf.inputStream(),
            originalFileName = "Literata_Regular.ttf",
            fontsDir = fontsDir,
        ).getOrThrow()
        assertEquals("Literata_Regular (2).ttf", dup.fileName)
        assertEquals(2, EpubCustomFonts.listCustomFonts(fontsDir).size)

        // Delete font
        assertTrue(EpubCustomFonts.deleteFont(imported.fileName, fontsDir))
        assertFalse(EpubCustomFonts.deleteFont("../outside.ttf", fontsDir))
        assertEquals(1, EpubCustomFonts.listCustomFonts(fontsDir).size)
    }
}
