package app.dandelion.reader.desktop

import app.dandelion.reader.data.DesktopAppPreferences
import app.dandelion.reader.data.DesktopPreferences
import app.dandelion.reader.reader.DesktopPdfEngine
import app.dandelion.reader.tts.MathSpeechVerbalizer
import app.dandelion.reader.tts.SupertonicModelManager
import app.dandelion.reader.tts.SupertonicTtsEngine
import app.dandelion.reader.tts.SupertonicVoice
import app.dandelion.reader.tts.TtsLanguageMode
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopV3120Test {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun desktopPreferencesPersistTtsVoiceLanguageAndSpeed() {
        val prefsFile = File(tmp.root, "prefs.json")
        val prefs = DesktopPreferences(prefsFile)
        prefs.update {
            it.copy(
                ttsVoice = SupertonicVoice.F1.id,
                ttsLanguage = TtsLanguageMode.SPANISH.code,
                ttsSpeed = 1.25f,
            )
        }
        val reloaded = DesktopPreferences(prefsFile).current
        assertEquals("F1", reloaded.ttsVoice)
        assertEquals("es", reloaded.ttsLanguage)
        assertEquals(1.25f, reloaded.ttsSpeed, 0.001f)
        assertEquals(SupertonicVoice.F1, SupertonicVoice.fromStored(reloaded.ttsVoice))
        assertEquals(TtsLanguageMode.SPANISH, TtsLanguageMode.fromStored(reloaded.ttsLanguage))
    }

    @Test
    fun desktopPdfEngineExtractsMathSuperscriptsForReadAloud() = runBlocking {
        val pdfFile = File(tmp.root, "math.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(font, 12f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("By the theorem, y = x")
                cs.endText()

                // Raised smaller superscript "2"
                cs.beginText()
                cs.setFont(font, 8f)
                cs.newLineAtOffset(188f, 705f)
                cs.showText("2")
                cs.endText()

                cs.beginText()
                cs.setFont(font, 12f)
                cs.newLineAtOffset(195f, 700f)
                cs.showText(" + 1 in 1984.")
                cs.endText()
            }
            doc.save(pdfFile)
        }

        val engine = DesktopPdfEngine.open("test-math", pdfFile, db = null)
        try {
            val extracted = engine.extractPageTextForReadAloud(0)
            val spoken = MathSpeechVerbalizer.prepareForSpeech(extracted, "en")
            assertTrue("Expected squared in spoken output: $spoken (extracted=$extracted)", spoken.contains("squared"))
            assertTrue("Expected nineteen eighty-four: $spoken", spoken.contains("nineteen eighty-four"))
        } finally {
            engine.close()
        }
    }

    @Test
    fun supertonicOnnxEngineSynthesizesRealAudioWhenCachedModelPresent() = runBlocking {
        val cachedDir = File(System.getProperty("user.home"), ".cache/supertonic3")
        val mgr = SupertonicModelManager(cachedDir)
        if (!mgr.isInstalled()) {
            // Skip gracefully on CI hosts where the optional 383 MB download is not pre-cached
            return@runBlocking
        }
        SupertonicTtsEngine(cachedDir).use { tts ->
            tts.ensureLoaded()
            assertEquals(44_100, tts.sampleRate)
            val enPcm = tts.synthesizePcm16(
                text = "Rain tapped gently against the tall library windows.",
                lang = "en",
                voice = SupertonicVoice.M5,
                speed = 1.10f,
                totalSteps = 4,
            )
            assertTrue("Expected >1s of EN 44.1kHz PCM audio, got ${enPcm.size}", enPcm.size > 44_100)

            val esPcm = tts.synthesizePcm16(
                text = "La lluvia golpeaba suavemente los ventanales de la biblioteca.",
                lang = "es",
                voice = SupertonicVoice.F1,
                speed = 1.10f,
                totalSteps = 4,
            )
            assertTrue("Expected >1s of ES 44.1kHz PCM audio, got ${esPcm.size}", esPcm.size > 44_100)
        }
    }
}
