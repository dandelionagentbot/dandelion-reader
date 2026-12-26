package app.dandelion.reader

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import app.dandelion.reader.network.AcademicMetadataLookup
import app.dandelion.reader.reader.PdfDocumentTools
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocalPaperMetadataTest {
    @get:Rule val temp = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: LibraryDatabase
    private lateinit var repoScope: CoroutineScope

    @Before fun setUp() {
        PdfDocumentTools.ensureInitialized(context)
        context.deleteDatabase("local-meta-test.db")
        database = Room.databaseBuilder(context, LibraryDatabase::class.java, "local-meta-test.db")
            .allowMainThreadQueries()
            .build()
        repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After fun tearDown() {
        repoScope.cancel()
        database.close()
        context.deleteDatabase("local-meta-test.db")
    }

    @Test fun `extracts multi-row authors, abstract, keywords, venue, and year from academic paper with empty metadata`() {
        val pdf = temp.newFile("2401.09999.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                // Venue header
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 8.5f)
                cs.newLineAtOffset(72f, 756f)
                cs.showText("Published as a conference paper at ICLR 2026")
                cs.endText()

                // Prominent 2-line title
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 18f)
                cs.newLineAtOffset(72f, 718f)
                cs.showText("Sparse Attention Routing for Long-Context")
                cs.endText()
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 18f)
                cs.newLineAtOffset(72f, 696f)
                cs.showText("Scientific Document Understanding")
                cs.endText()

                // Author row 1: wide horizontal columns with superscript markers
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 11f)
                cs.newLineAtOffset(72f, 662f)
                cs.showText("Ashish Vaswani")
                cs.endText()
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 7f)
                cs.newLineAtOffset(156f, 666f)
                cs.showText("1*")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 11f)
                cs.newLineAtOffset(240f, 662f)
                cs.showText("Noam Shazeer")
                cs.endText()
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 7f)
                cs.newLineAtOffset(320f, 666f)
                cs.showText("1*")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 11f)
                cs.newLineAtOffset(400f, 662f)
                cs.showText("Aidan N. Gomez")
                cs.endText()

                // Affiliation & email row between author rows
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 9.5f)
                cs.newLineAtOffset(72f, 646f)
                cs.showText("Google Brain     University of Toronto")
                cs.endText()
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 9f)
                cs.newLineAtOffset(72f, 633f)
                cs.showText("avaswani@google.com   noam@google.com")
                cs.endText()

                // Author row 2
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 11f)
                cs.newLineAtOffset(160f, 610f)
                cs.showText("Elena Vance, Marcus Chen")
                cs.endText()
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 9.5f)
                cs.newLineAtOffset(160f, 595f)
                cs.showText("Stanford University")
                cs.endText()

                // Abstract
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 11f)
                cs.newLineAtOffset(72f, 560f)
                cs.showText("Abstract")
                cs.endText()
                val abstractLines = listOf(
                    "Understanding long scientific manuscripts requires capturing hierarchical citation",
                    "structures and dense two-column layouts without losing fine-grained typographic",
                    "signals. We introduce a sparse routing mechanism that reduces attention memory by",
                    "four times while improving theorem retrieval accuracy across twelve benchmarks.",
                )
                var y = 542f
                for (line in abstractLines) {
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 10f)
                    cs.newLineAtOffset(72f, y)
                    cs.showText(line)
                    cs.endText()
                    y -= 14f
                }

                // Keywords
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_OBLIQUE, 9.5f)
                cs.newLineAtOffset(72f, 474f)
                cs.showText("Keywords: Sparse Attention, Document Understanding, Transformers, Scientific NLP")
                cs.endText()

                // Body section (two columns below full-width abstract)
                val c1 = listOf(
                    "1. Introduction",
                    "Modern neural readers process millions",
                    "of scientific articles every year.",
                    "Dense attention scales quadratically.",
                )
                val c2 = listOf(
                    "2. Related Work",
                    "Prior models rely on sliding windows",
                    "that discard distant theorem references",
                    "across multi-page proofs.",
                )
                var cy1 = 444f
                for (l in c1) {
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 10f)
                    cs.newLineAtOffset(72f, cy1)
                    cs.showText(l)
                    cs.endText()
                    cy1 -= 16f
                }
                var cy2 = 444f
                for (l in c2) {
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 10f)
                    cs.newLineAtOffset(324f, cy2)
                    cs.showText(l)
                    cs.endText()
                    cy2 -= 16f
                }
            }
            doc.save(pdf)
        }

        val meta = PdfDocumentTools.readRichMetadata(pdf, pdf.name, context)
        assertEquals("Sparse Attention Routing for Long-Context Scientific Document Understanding", meta.title)
        assertEquals(
            listOf("Ashish Vaswani", "Noam Shazeer", "Aidan N. Gomez", "Elena Vance", "Marcus Chen"),
            meta.authors,
        )
        assertTrue(meta.description.startsWith("Understanding long scientific manuscripts"))
        assertTrue(meta.description.contains("four times while improving theorem retrieval"))
        assertEquals("ICLR 2026", meta.publisher)
        assertEquals("2401.09999", meta.arxivId)
        assertTrue(meta.tags.contains("Sparse Attention"))
        assertTrue(meta.tags.contains("Transformers"))
        assertEquals("2026", LocalBookMetadataExtractor.formatPublicationYear(meta.publishedAt))
    }

    @Test fun `two-column IEEE paper avoids column interleaving in abstract and strips IEEE member suffixes`() {
        val pdf = temp.newFile("ieee-paper.pdf")
        PDDocument().use { doc ->
            doc.documentInformation.title = "Microsoft Word - camera_ready.docx"
            doc.documentInformation.author = "Admin"
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                // Rotated arXiv stamp along left edge (must not pollute title/authors!)
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.setTextMatrix(Matrix.getRotateInstance(Math.PI / 2.0, 22f, 220f))
                cs.showText("arXiv:2502.11402v2 [cs.LG] 14 Feb 2025")
                cs.endText()

                // Full-width title & authors
                cs.beginText()
                cs.setFont(PDType1Font.TIMES_BOLD, 18f)
                cs.newLineAtOffset(72f, 720f)
                cs.showText("Neural Compression for Archival Typography")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.TIMES_ROMAN, 11f)
                cs.newLineAtOffset(72f, 692f)
                cs.showText("Elena Vance, Senior Member, IEEE, and Marcus Chen, Member, IEEE")
                cs.endText()

                // Left column: Abstract + Index Terms
                val leftCol = listOf(
                    "Abstract—We present an archival compression model",
                    "for high-DPI serif glyph streams that preserves fine",
                    "optical stem contrast across arbitrary zoom scales",
                    "while shrinking storage footprints by sixty percent.",
                    "Index Terms—Typography, Neural Compression, PDF.",
                    "I. INTRODUCTION",
                    "Digital libraries archive millions of technical works.",
                )
                var ly = 640f
                for (line in leftCol) {
                    cs.beginText()
                    cs.setFont(PDType1Font.TIMES_ROMAN, 9.5f)
                    cs.newLineAtOffset(54f, ly)
                    cs.showText(line)
                    cs.endText()
                    ly -= 14f
                }

                // Right column at same Y coordinates (must NOT bleed into abstract!)
                val rightCol = listOf(
                    "II. RELATED WORK",
                    "Prior bitmap codecs operate on fixed grid blocks",
                    "and blur diagonal serifs at intermediate DPI levels.",
                    "Vector outline approaches avoid aliasing entirely",
                    "but increase decoding latency on mobile hardware.",
                    "DOI: 10.1109/TPAMI.2025.3141592",
                )
                var ry = 640f
                for (line in rightCol) {
                    cs.beginText()
                    cs.setFont(PDType1Font.TIMES_ROMAN, 9.5f)
                    cs.newLineAtOffset(324f, ry)
                    cs.showText(line)
                    cs.endText()
                    ry -= 14f
                }
            }
            doc.save(pdf)
        }

        val meta = PdfDocumentTools.readRichMetadata(pdf, pdf.name, context)
        assertEquals("Neural Compression for Archival Typography", meta.title)
        assertEquals(listOf("Elena Vance", "Marcus Chen"), meta.authors)
        assertTrue(meta.description.contains("archival compression model"))
        assertTrue(meta.description.contains("sixty percent."))
        assertFalse("Right column text must not interleave into Abstract", meta.description.contains("RELATED WORK"))
        assertFalse("Right column text must not interleave into Abstract", meta.description.contains("bitmap codecs"))
        assertEquals("2502.11402", meta.arxivId)
        assertEquals("10.1109/TPAMI.2025.3141592", meta.doi)
        assertTrue(meta.tags.contains("Typography"))
        assertTrue(meta.tags.contains("Machine Learning"))
        assertEquals("arXiv", meta.publisher)
        assertEquals("2025", LocalBookMetadataExtractor.formatPublicationYear(meta.publishedAt))
    }

    @Test fun `extracts full XMP metadata including creator list, subjects, publisher, series, ISBN, and language`() {
        val pdf = temp.newFile("xmp-monograph.pdf")
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description
                    xmlns:dc="http://purl.org/dc/elements/1.1/"
                    xmlns:prism="http://prismstandard.org/namespaces/basic/2.0/"
                    xmlns:calibre="http://calibre-ebook.com/xmp-namespace"
                    prism:publicationName="MIT Press"
                    prism:publicationDate="2024-09-15"
                    prism:isbn="978-0-262-03384-8"
                    calibre:series="Foundations of Computing"
                    calibre:series_index="3.0">
                  <dc:title><rdf:Alt><rdf:li xml:lang="x-default">Information Geometry &amp; Inference</rdf:li></rdf:Alt></dc:title>
                  <dc:creator><rdf:Seq><rdf:li>Amari, Shun-ichi</rdf:li><rdf:li>Clara Lindqvist</rdf:li></rdf:Seq></dc:creator>
                  <dc:description><rdf:Alt><rdf:li xml:lang="x-default">A rigorous treatment of statistical manifolds, divergences, and modern inference geometry.</rdf:li></rdf:Alt></dc:description>
                  <dc:subject><rdf:Bag><rdf:li>information geometry</rdf:li><rdf:li>Differential Statistics</rdf:li></rdf:Bag></dc:subject>
                  <dc:language><rdf:Bag><rdf:li>en-US</rdf:li></rdf:Bag></dc:language>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A5)
            doc.addPage(page)
            val md = PDMetadata(doc)
            md.importXMPMetadata(xmp.toByteArray(Charsets.UTF_8))
            doc.documentCatalog.metadata = md
            doc.save(pdf)
        }

        val meta = PdfDocumentTools.readRichMetadata(pdf, pdf.name, context)
        assertEquals("Information Geometry & Inference", meta.title)
        assertEquals(listOf("Shun-ichi Amari", "Clara Lindqvist"), meta.authors)
        assertTrue(meta.description.contains("statistical manifolds"))
        assertEquals(listOf("Information geometry", "Differential Statistics"), meta.tags)
        assertEquals("MIT Press", meta.publisher)
        assertEquals("Foundations of Computing #3", meta.series)
        assertEquals("en", meta.language)
        assertEquals("9780262033848", meta.isbn)
        assertEquals("2024", LocalBookMetadataExtractor.formatPublicationYear(meta.publishedAt))
    }

    @Test fun `author splitter cleans Last-First, paired initials, affiliations, ALL-CAPS, and rejects junk`() {
        assertEquals(
            listOf("Ashish Vaswani", "Noam Shazeer", "Niki Parmar"),
            LocalBookMetadataExtractor.cleanAuthorList(listOf("Ashish Vaswani; Noam Shazeer; Niki Parmar")),
        )
        assertEquals(
            listOf("Ashish Vaswani"),
            LocalBookMetadataExtractor.cleanAuthorList(listOf("Vaswani, Ashish")),
        )
        assertEquals(
            listOf("A. Vaswani", "N. Shazeer", "N. Parmar"),
            LocalBookMetadataExtractor.cleanAuthorList(listOf("Vaswani, A., Shazeer, N., & Parmar, N.")),
        )
        assertEquals(
            listOf("Elena Vance", "Marcus Chen"),
            LocalBookMetadataExtractor.cleanAuthorList(listOf("Elena Vance, Marcus Chen — Laboratory for Digital Typography")),
        )
        assertEquals(
            listOf("Jared Kaplan", "Sam McCandlish", "Dario Amodei"),
            LocalBookMetadataExtractor.cleanAuthorList(listOf("Jared Kaplan1*, Sam McCandlish2*, and Dario Amodei2")),
        )
        assertEquals(
            listOf("Martin North"),
            LocalBookMetadataExtractor.cleanAuthorList(listOf("BY MARTIN NORTH")),
        )
        assertTrue(
            LocalBookMetadataExtractor.cleanAuthorList(
                listOf("Admin", "Microsoft Office User", "LaTeX", "Unknown", "jdoe123", "alice@mit.edu"),
            ).isEmpty(),
        )
    }

    @Test fun `EPUB import extracts full Calibre-grade OPF metadata into Room`() = runBlocking {
        val epubFile = temp.newFile("coastal-charts.epub")
        writeSampleEpubWithFullOpf(epubFile)
        val repo = LibraryRepository(
            context = context,
            dao = database.library(),
            connections = SecureConnectionStore(context),
            preferences = Preferences(context),
            scope = repoScope,
        )
        val entity = repo.importLocalPdf(Uri.fromFile(epubFile))
        assertEquals("The Quiet Atlas", entity.title)
        assertEquals(listOf("Martin North", "Soren Lind"), entity.authors)
        assertEquals("Cartography #2", entity.series)
        assertEquals("Northern Press", entity.publisher)
        assertEquals("en", entity.language)
        assertEquals("9780143127741", entity.isbn)
        assertEquals(listOf("Maps", "Archipelago", "Travel"), entity.tags)
        assertTrue(entity.description.contains("Hand-drawn coastal charts"))
        assertFalse(entity.description.contains("<p>"))
        assertEquals("2023", LocalBookMetadataExtractor.formatPublicationYear(entity.publishedAt, entity.seenAt))
        assertTrue(entity.searchText.contains("northern press"))
        assertTrue(entity.searchText.contains("cartography"))
    }

    @Test fun `AcademicMetadataLookup enriches arXiv and Crossref identifiers and never sends requests for private PDFs`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val lookup = AcademicMetadataLookup(
                arxivBaseUrl = server.url("/").toString(),
                crossrefBaseUrl = server.url("/").toString(),
            )

            // 1. Private document with no arXiv ID / DOI -> ZERO network requests!
            val privateLocal = ExtractedBookMetadata(title = "My Private Tax Return 2026")
            assertNull(lookup.enrich(privateLocal))
            assertEquals(0, server.requestCount)

            // 2. arXiv Atom enrichment
            server.enqueue(
                MockResponse().setBody(
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <feed xmlns="http://www.w3.org/2005/Atom" xmlns:arxiv="http://arxiv.org/schemas/atom">
                      <entry>
                        <title>Attention Is All You Need</title>
                        <summary>The dominant sequence transduction models are based on complex recurrent or convolutional neural networks.</summary>
                        <published>2017-06-12T17:57:34Z</published>
                        <author><name>Ashish Vaswani</name></author>
                        <author><name>Noam Shazeer</name></author>
                        <arxiv:journal_ref>NeurIPS 2017</arxiv:journal_ref>
                        <category term="cs.CL"/>
                        <category term="cs.LG"/>
                      </entry>
                    </feed>
                    """.trimIndent(),
                ),
            )
            val arxivLocal = ExtractedBookMetadata(title = "1706.03762", arxivId = "1706.03762")
            val arxivEnriched = requireNotNull(lookup.enrich(arxivLocal, "1706.03762.pdf"))
            assertEquals("Attention Is All You Need", arxivEnriched.title)
            assertEquals(listOf("Ashish Vaswani", "Noam Shazeer"), arxivEnriched.authors)
            assertEquals("NeurIPS 2017", arxivEnriched.publisher)
            assertTrue(arxivEnriched.description.contains("dominant sequence transduction"))
            assertTrue(arxivEnriched.tags.contains("Computation & Language"))
            assertTrue(arxivEnriched.tags.contains("Machine Learning"))
            assertEquals("2017", LocalBookMetadataExtractor.formatPublicationYear(arxivEnriched.publishedAt))

            // 3. Crossref DOI enrichment (strips JATS XML tags)
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "message": {
                        "title": ["Deep Residual Learning for Image Recognition"],
                        "author": [
                          {"given": "Kaiming", "family": "He"},
                          {"given": "Xiangyu", "family": "Zhang"}
                        ],
                        "abstract": "<jats:title>Abstract</jats:title><jats:p>Deeper neural networks are more difficult to train. We present a residual learning framework to ease training.</jats:p>",
                        "container-title": ["CVPR 2016"],
                        "publisher": "IEEE",
                        "subject": ["Computer Vision", "Deep Learning"],
                        "published-print": {"date-parts": [[2016, 6, 27]]}
                      }
                    }
                    """.trimIndent(),
                ),
            )
            val doiLocal = ExtractedBookMetadata(title = "ResNet", doi = "10.1109/CVPR.2016.90")
            val doiEnriched = requireNotNull(lookup.enrich(doiLocal))
            assertEquals("Deep Residual Learning for Image Recognition", doiEnriched.title)
            assertEquals(listOf("Kaiming He", "Xiangyu Zhang"), doiEnriched.authors)
            assertEquals("CVPR 2016", doiEnriched.publisher)
            assertTrue(doiEnriched.description.startsWith("Deeper neural networks"))
            assertFalse(doiEnriched.description.contains("<jats:"))
            assertEquals("2016", LocalBookMetadataExtractor.formatPublicationYear(doiEnriched.publishedAt))

            // 4. Rejects unsafe DOCTYPE XML in arXiv responses
            assertNull(AcademicMetadataLookup.parseArxivAtom("<!DOCTYPE foo><feed/>", "1706.03762"))

            // 5. Filename-only arXiv ID mismatch guard: never overwrite an unrelated document title
            val mismatchedLocal = ExtractedBookMetadata(
                title = "Sparse Attention Routing for Long-Context Scientific Document Understanding",
                authors = listOf("Ashish Vaswani"),
                arxivId = "2601.08412",
                arxivIdFromFileNameOnly = true,
            )
            val unrelatedRemote = ExtractedBookMetadata(
                title = "Hybrid Distillation with CoT Guidance for Edge-Drone Control Code Generation",
                authors = listOf("Yizhan Feng"),
                arxivId = "2601.08412",
            )
            val mergedMismatch = LocalBookMetadataExtractor.mergeWithRemote(mismatchedLocal, unrelatedRemote, "2601.08412.pdf")
            assertEquals(mismatchedLocal.title, mergedMismatch.title)
            assertEquals(listOf("Ashish Vaswani"), mergedMismatch.authors)

            // 6. Double-hyphen IEEE Abstract-- and Index Terms-- strip cleanly with no leading '-'
            val doubleHyphenAbs = LocalBookMetadataExtractor.extractAbstract(
                "Abstract--We present an archival compression model for high-DPI serif glyph streams that preserves optical contrast.\nIndex Terms--Typography, Compression, PDF.",
            )
            assertNotNull(doubleHyphenAbs)
            assertTrue(doubleHyphenAbs!!.startsWith("We present an archival compression"))
            assertEquals(
                listOf("Typography", "Compression", "PDF"),
                LocalBookMetadataExtractor.extractKeywordsFromText("Index Terms--Typography, Compression, PDF."),
            )
        } finally {
            server.shutdown()
        }
    }

    @Test fun `LocalCoverFraming classifies white papers, illustrated covers, and blank pages accurately`() {
        val w = 200
        val h = 260

        // Blank white page
        val blank = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        assertTrue(LocalCoverFraming.analyze(w, h, blank).isBlankPage)

        // White academic paper with centered dark ink block
        val paper = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        for (y in 24 until 220) {
            for (x in 26 until 174) {
                if (y % 6 == 0) paper[y * w + x] = 0xFF1A1A1A.toInt()
            }
        }
        val paperAnalysis = LocalCoverFraming.analyze(w, h, paper)
        assertFalse(paperAnalysis.isBlankPage)
        assertTrue(paperAnalysis.isWhitePaperDocument)
        val frame = LocalCoverFraming.computePaperFrame(w, h, paperAnalysis)
        assertTrue(frame.dstWidth in 400..440)
        assertTrue(frame.dstLeft > 0 && frame.dstTop > 0)

        // Full-bleed colorful book cover
        val illustrated = IntArray(w * h) { 0xFF3B5A64.toInt() }
        val coverAnalysis = LocalCoverFraming.analyze(w, h, illustrated)
        assertFalse(coverAnalysis.isBlankPage)
        assertFalse(coverAnalysis.isWhitePaperDocument)
    }

    @Test fun `importLocalPdf runs background arXiv enrichment and respects manual edits`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <feed xmlns="http://www.w3.org/2005/Atom" xmlns:arxiv="http://arxiv.org/schemas/atom">
                      <entry>
                        <title>Scaling Laws for Neural Language Models</title>
                        <summary>We study empirical scaling laws for language model performance on the cross-entropy loss across seven orders of magnitude.</summary>
                        <published>2020-01-23T18:00:00Z</published>
                        <author><name>Jared Kaplan</name></author>
                        <author><name>Sam McCandlish</name></author>
                        <category term="cs.LG"/>
                      </entry>
                    </feed>
                    """.trimIndent(),
                ),
            )
            val pdf = temp.newFile("2001.08361.pdf")
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 16f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Scaling Laws for Neural Language Models")
                    cs.endText()
                }
                doc.save(pdf)
            }
            val lookup = AcademicMetadataLookup(
                arxivBaseUrl = server.url("/").toString(),
                crossrefBaseUrl = server.url("/").toString(),
            )
            val repo = LibraryRepository(
                context = context,
                dao = database.library(),
                connections = SecureConnectionStore(context),
                preferences = Preferences(context),
                scope = repoScope,
                academicLookup = lookup,
                pdfValidator = PdfValidator { PdfIntegrity.check(it); 1 },
            )
            val imported = repo.importLocalPdf(Uri.fromFile(pdf))
            assertEquals("Scaling Laws for Neural Language Models", imported.title)

            // Wait briefly for background enrichment coroutine to update Room
            var enriched: BookEntity? = null
            repeat(40) {
                val cur = database.library().book(imported.id)
                if (cur != null && cur.authors.isNotEmpty()) {
                    enriched = cur
                    return@repeat
                }
                delay(50L)
            }
            assertNotNull("Expected background arXiv enrichment to populate authors", enriched)
            assertEquals(listOf("Jared Kaplan", "Sam McCandlish"), enriched!!.authors)
            assertTrue(enriched!!.description.contains("empirical scaling laws"))
            assertTrue(enriched!!.tags.contains("Machine Learning"))
            assertEquals("2020", LocalBookMetadataExtractor.formatPublicationYear(enriched!!.publishedAt, enriched!!.seenAt))

            // Manual edit updates publisher too and sets edited revision
            repo.updateLocalBookMetadata(
                id = imported.id,
                title = "Scaling Laws (Annotated)",
                authors = listOf("Jared Kaplan"),
                series = "LLM Foundations #1",
                tags = listOf("Scaling", "LLMs"),
                description = "My study notes.",
                publisher = "OpenAI Research",
            )
            val edited = requireNotNull(database.library().book(imported.id))
            assertEquals("Scaling Laws (Annotated)", edited.title)
            assertEquals("OpenAI Research", edited.publisher)
            assertTrue(edited.revision.startsWith("edited:"))
        } finally {
            server.shutdown()
        }
    }

    private fun writeSampleEpubWithFullOpf(target: File) {
        val opf = """
            <?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
                <dc:title>The Quiet Atlas</dc:title>
                <dc:creator>North, Martin</dc:creator>
                <dc:creator>Soren Lind</dc:creator>
                <dc:description>&lt;p&gt;Hand-drawn coastal charts and island pathways from the northern archipelagos.&lt;/p&gt;</dc:description>
                <dc:publisher>Northern Press</dc:publisher>
                <dc:language>en-GB</dc:language>
                <dc:date>2023-04-12</dc:date>
                <dc:identifier opf:scheme="ISBN">urn:isbn:978-0-14-312774-1</dc:identifier>
                <dc:subject>Maps</dc:subject>
                <dc:subject>Archipelago, Travel</dc:subject>
                <meta name="calibre:series" content="Cartography"/>
                <meta name="calibre:series_index" content="2.0"/>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="ch1"/>
              </spine>
            </package>
        """.trimIndent()
        val container = """
            <?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
        """.trimIndent()
        val ch1 = """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <head><title>Chapter 1</title></head>
              <body><h1>Chapter 1</h1><p>Coastal pathways across northern islands.</p></body>
            </html>
        """.trimIndent()
        ZipOutputStream(target.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("mimetype"))
            zos.write("application/epub+zip".toByteArray(Charsets.US_ASCII))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write(container.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zos.write(opf.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zos.write(ch1.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
    }
}
