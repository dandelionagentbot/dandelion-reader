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
