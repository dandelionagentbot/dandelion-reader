package app.dandelion.reader

import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.tts.MathSpeechVerbalizer
import app.dandelion.reader.tts.PdfMathGlyphSpan
import app.dandelion.reader.tts.PdfMathTextExtractorSupport
import app.dandelion.reader.tts.SupertonicModelFile
import app.dandelion.reader.tts.SupertonicModelManager
import app.dandelion.reader.tts.SupertonicModelManifest
import app.dandelion.reader.tts.SupertonicTtsEngine
import app.dandelion.reader.tts.SupertonicVoice
import app.dandelion.reader.tts.TtsLanguageDetector
import app.dandelion.reader.tts.TtsLanguageMode
import app.dandelion.reader.tts.TtsModelDownloadState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class V3120ReadAloudTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun languageDetectorDistinguishesEnglishAndSpanish() {
        assertEquals(
            "es",
            TtsLanguageDetector.detect("La lluvia golpeaba suavemente los altos ventanales de la biblioteca en 1984."),
        )
        assertEquals(
            "en",
            TtsLanguageDetector.detect("Rain tapped gently against the tall library windows while Clara read."),
        )
        assertEquals(
            "es",
            TtsLanguageDetector.resolveLanguage(TtsLanguageMode.SPANISH, "Hello world", "", AppLanguage.ENGLISH),
        )
        assertEquals(
            "en",
            TtsLanguageDetector.resolveLanguage(TtsLanguageMode.ENGLISH, "Hola mundo", "", AppLanguage.SPANISH_ES),
        )
        assertEquals(
            "es",
            TtsLanguageDetector.detect("x = 42", bookLanguageHint = "es-ES", fallbackAppLang = AppLanguage.ENGLISH),
        )
    }

    @Test
    fun verbalizesLatexExpressionsInEnglishAndSpanish() {
        val enFrac = MathSpeechVerbalizer.verbalizeLatex("""\frac{1}{\sqrt{2\pi}}""", "en")
        assertTrue("Expected fraction in EN: $enFrac", enFrac.contains("one over") && enFrac.contains("square root") && enFrac.contains("pi"))

        val esFrac = MathSpeechVerbalizer.verbalizeLatex("""\frac{1}{\sqrt{2\pi}}""", "es")
        assertTrue("Expected fraction in ES: $esFrac", esFrac.contains("uno sobre") && esFrac.contains("raíz cuadrada") && esFrac.contains("pi"))

        val enTrig = MathSpeechVerbalizer.verbalizeLatex("""\sin^2(\theta) + \cos^2(\theta) = 1""", "en")
        assertTrue("Expected trig in EN: $enTrig", enTrig.contains("sine squared") && enTrig.contains("theta") && enTrig.contains("equals one"))

        val esTrig = MathSpeechVerbalizer.verbalizeLatex("""\sin^2(\theta) + \cos^2(\theta) = 1""", "es")
        assertTrue("Expected trig in ES: $esTrig", esTrig.contains("seno al cuadrado") && esTrig.contains("teta") && esTrig.contains("es igual a uno"))

        val enSum = MathSpeechVerbalizer.verbalizeLatex("""\sum_{i=1}^{n} x_i""", "en")
        assertTrue("Expected sum in EN: $enSum", enSum.contains("sum") && enSum.contains("from") && enSum.contains("to n"))

        val esSet = MathSpeechVerbalizer.verbalizeLatex("""\forall x \in \mathbb{R}""", "es")
        assertTrue("Expected real numbers in ES: $esSet", esSet.contains("para todo") && esSet.contains("números reales"))
    }

    @Test
    fun prepareForSpeechHandlesPdfMathNumbersAndHyphenation() {
        val rawEn = "In 1984, we measure f(x) = x^{2} + α and observe a 25% gain across long-\nstanding benchmarks."
        val spokenEn = MathSpeechVerbalizer.prepareForSpeech(rawEn, "en")
        assertTrue("Expected nineteen eighty-four: $spokenEn", spokenEn.contains("nineteen eighty-four"))
        assertTrue("Expected f of x: $spokenEn", spokenEn.contains("f of x"))
        assertTrue("Expected x squared: $spokenEn", spokenEn.contains("x squared"))
        assertTrue("Expected alpha: $spokenEn", spokenEn.contains("alpha"))
        assertTrue("Expected twenty-five percent: $spokenEn", spokenEn.contains("twenty-five percent"))
        assertTrue("Expected de-hyphenated longstanding: $spokenEn", spokenEn.contains("longstanding"))

        val rawEs = "En 1984 se demostró que x² ≤ ∞ con precisión de 3,14."
        val spokenEs = MathSpeechVerbalizer.prepareForSpeech(rawEs, "es")
        assertTrue("Expected mil novecientos ochenta y cuatro: $spokenEs", spokenEs.contains("mil novecientos ochenta y cuatro"))
        assertTrue("Expected al cuadrado: $spokenEs", spokenEs.contains("al cuadrado"))
        assertTrue("Expected menor o igual que: $spokenEs", spokenEs.contains("menor o igual que"))
        assertTrue("Expected infinito: $spokenEs", spokenEs.contains("infinito"))
        assertTrue("Expected tres coma uno cuatro: $spokenEs", spokenEs.contains("tres coma uno cuatro"))
    }

    @Test
    fun currencyDollarsAreNotMistakenForInlineLatex() {
        val text = "The paperback cost $15 and the hardcover cost $28."
        val spoken = MathSpeechVerbalizer.prepareForSpeech(text, "en")
        assertTrue("Expected currency preserved/readable: $spoken", spoken.contains("fifteen") && spoken.contains("twenty-eight"))
    }

    @Test
    fun pdfMathTextExtractorReconstructsTwoColumnOrderAndSuperscripts() {
        val spans = buildList {
            // Top page number (should be filtered out)
            add(PdfMathGlyphSpan("42", 0.48f, 0.52f, 0.03f, 9f))
            // Left column (10 lines)
            for (i in 0 until 10) {
                val y = 0.15f + i * 0.05f
                add(PdfMathGlyphSpan("LeftLine$i", 0.08f, 0.35f, y, 10f))
            }
            // Add an inline superscript x^2 on left line 0
            add(PdfMathGlyphSpan("x", 0.36f, 0.375f, 0.15f, 10f))
            add(PdfMathGlyphSpan("2", 0.376f, 0.386f, 0.144f, 7f))
            // Right column (10 lines)
            for (i in 0 until 10) {
                val y = 0.15f + i * 0.05f
                add(PdfMathGlyphSpan("RightLine$i", 0.55f, 0.85f, y, 10f))
            }
        }
        val assembled = PdfMathTextExtractorSupport.assemblePageText(spans)
        assertFalse("Top running page number should be dropped: $assembled", assembled.startsWith("42"))
        assertTrue("Superscript should be reconstructed as x^{2}: $assembled", assembled.contains("x^{2}"))
        val leftEnd = assembled.indexOf("LeftLine9")
        val rightStart = assembled.indexOf("RightLine0")
        assertTrue("Left column should precede right column: $assembled", leftEnd in 0 until rightStart)
    }

    private fun charSpansForLine(
        text: String,
        startX: Float,
        endX: Float,
        yBaseline: Float,
        fontSizePt: Float = 11f,
    ): List<PdfMathGlyphSpan> {
        if (text.isEmpty()) return emptyList()
        val step = (endX - startX) / text.length
        return text.mapIndexedNotNull { idx, ch ->
            if (ch == ' ') return@mapIndexedNotNull null
            val x0 = startX + idx * step
            val x1 = x0 + step * 0.85f
            PdfMathGlyphSpan(ch.toString(), x0, x1, yBaseline, fontSizePt)
        }
    }

    @Test
    fun singleColumnCharacterSpansAreNotSplitAtMidline() {
        val sentences = listOf(
            "The quick brown fox jumps gracefully over the lazy sleeping hound.",
            "Every single line spans well past the center of the printed page.",
            "Splitting per-character spans at the midpoint would corrupt prose.",
            "Readers expect each sentence to continue smoothly across the line.",
            "Even a long paragraph with twelve full lines must stay unbroken.",
            "Right-half words like lighthouse, observatory, and meridian remain.",
            "Nothing should ever jump back to the top of the right margin later.",
            "Mathematical text such as alpha plus beta stays in reading order.",
            "Another complete sentence crossing fifty percent of page width.",
            "Final concluding line confirming the entire page is read intact.",
        )
        val spans = buildList {
            sentences.forEachIndexed { idx, line ->
                addAll(charSpansForLine(line, 0.10f, 0.88f, 0.12f + idx * 0.05f, 11f))
            }
        }
        val assembled = PdfMathTextExtractorSupport.assemblePageText(spans)
        val assembledLines = assembled.lines().map { it.trim() }.filter { it.isNotEmpty() }
        assertEquals("Expected exact line count without column splitting: $assembled", sentences.size, assembledLines.size)
        for (i in sentences.indices) {
            assertEquals("Line $i was corrupted or split: $assembled", sentences[i], assembledLines[i])
        }
    }

    @Test
    fun twoColumnCharacterSpansWithFullWidthTitleAndFooterPreserveReadingOrder() {
        val spans = buildList {
            // Full-width title and abstract at top
            addAll(charSpansForLine("Unified Foundations of Neural Typography", 0.16f, 0.84f, 0.10f, 16f))
            addAll(charSpansForLine("Abstract: This paper presents a full-width summary across both columns.", 0.10f, 0.90f, 0.16f, 10f))
            // Two-column body (per-character spans)
            for (i in 0 until 8) {
                val y = 0.25f + i * 0.05f
                addAll(charSpansForLine("Left column prose line number $i here.", 0.08f, 0.46f, y, 10f))
                addAll(charSpansForLine("Right column prose line number $i here.", 0.54f, 0.92f, y, 10f))
            }
            // Full-width bottom caption
            addAll(charSpansForLine("Figure 1: Wide comparative caption spanning beneath both columns.", 0.10f, 0.88f, 0.72f, 9.5f))
            // Isolated bottom edge page number
            addAll(charSpansForLine("14", 0.49f, 0.51f, 0.97f, 9f))
        }
        val assembled = PdfMathTextExtractorSupport.assemblePageText(spans)
        val titlePos = assembled.indexOf("Unified Foundations of Neural Typography")
        val abstractPos = assembled.indexOf("Abstract: This paper presents a full-width summary across both columns.")
        val leftLastPos = assembled.indexOf("Left column prose line number 7 here.")
        val rightFirstPos = assembled.indexOf("Right column prose line number 0 here.")
        val rightLastPos = assembled.indexOf("Right column prose line number 7 here.")
        val footerPos = assembled.indexOf("Figure 1: Wide comparative caption spanning beneath both columns.")

        assertTrue("Full-width title should remain intact: $assembled", titlePos >= 0)
        assertTrue("Full-width abstract should remain intact after title: $assembled", abstractPos > titlePos)
        assertTrue("Left column should finish before right column starts: $assembled", leftLastPos in (abstractPos + 1) until rightFirstPos)
        assertTrue("Bottom full-width caption should follow right column: $assembled", footerPos > rightLastPos)
        assertFalse("Isolated bottom page number should be stripped: $assembled", assembled.trimEnd().endsWith("14"))
    }

    @Test
    fun twoColumnAsymmetricGutterAndStaggeredBaselinesPreserveColumnOrder() {
        val spans = buildList {
            for (i in 0 until 8) {
                addAll(charSpansForLine("Left side entry $i with enough prose.", 0.06f, 0.40f, 0.14f + i * 0.06f, 10f))
                addAll(charSpansForLine("Right side entry $i with offset baseline.", 0.47f, 0.88f, 0.17f + i * 0.06f, 10f))
            }
        }
        val assembled = PdfMathTextExtractorSupport.assemblePageText(spans)
        val leftEnd = assembled.indexOf("Left side entry 7 with enough prose.")
        val rightStart = assembled.indexOf("Right side entry 0 with offset baseline.")
        assertTrue("Asymmetric staggered columns should read left then right: $assembled", leftEnd in 0 until rightStart)
    }

    @Test
    fun tableOfContentsWithNarrowRightPageNumbersIsNotSplitIntoColumns() {
        val spans = buildList {
            for (i in 1..10) {
                val y = 0.14f + i * 0.055f
                addAll(charSpansForLine("Chapter $i: Foundations of Analysis", 0.10f, 0.44f, y, 11f))
                addAll(charSpansForLine("${i * 12}", 0.85f, 0.88f, y, 11f))
            }
        }
        val assembled = PdfMathTextExtractorSupport.assemblePageText(spans)
        assertTrue(
            "TOC line should keep title and page number together: $assembled",
            assembled.contains("Chapter 1: Foundations of Analysis 12") &&
                assembled.contains("Chapter 2: Foundations of Analysis 24"),
        )
    }

    @Test
    fun numbersInsideBodyLinesNearPageEdgeArePreserved() {
        val spans = charSpansForLine("Published in 1984 with 42 figures.", 0.10f, 0.72f, 0.955f, 10f)
        val assembled = PdfMathTextExtractorSupport.assemblePageText(spans)
        assertEquals("Published in 1984 with 42 figures.", assembled)
    }

    @Test
    fun supertonicPreprocessWrapsLanguageTagsAndStripsEmojis() {
        val wrapped = SupertonicTtsEngine.preprocessSupertonicText("Hola mundo 🌍", "es-ES")
        assertEquals("<es>Hola mundo.</es>", wrapped)

        val pcm = SupertonicTtsEngine.floatToPcm16(floatArrayOf(-1.5f, 0f, 0.5f, 1.5f))
        assertEquals((-32767).toShort(), pcm[0])
        assertEquals(0.toShort(), pcm[1])
        assertTrue(pcm[2] in 16380..16385)
        assertEquals(32767.toShort(), pcm[3])
    }

    @Test
    fun supertonicModelManifestHasAll16FilesAndManagerTracksState() = runBlocking {
        assertEquals(16, SupertonicModelManifest.FILES.size)
        assertEquals(10, SupertonicVoice.entries.size)
        assertTrue(SupertonicModelManifest.TOTAL_BYTES > 390_000_000L)

        val dir = File(tmp.root, "supertonic3")
        val mgr = SupertonicModelManager(dir)
        assertFalse(mgr.isInstalled())
        assertTrue(mgr.refreshState() is TtsModelDownloadState.NotInstalled)
        assertTrue(mgr.deleteModel())
    }
}
