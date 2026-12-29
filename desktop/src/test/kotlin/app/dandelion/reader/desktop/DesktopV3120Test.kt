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
import org.junit.Assert.assertFalse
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
    fun desktopPdfEngineReadsFullSingleColumnLinesAcrossEntirePageWidth() = runBlocking {
        val pdfFile = File(tmp.root, "single-col.pdf")
        val lines = listOf(
            "In the quiet morning light the observatory dome opened slowly toward the eastern ridge.",
            "Instruments recorded barometric drift across the valley while fog cleared from the pines.",
            "Every word on the right half of this line must be read right after the left half.",
            "Never slice a single-column book down the middle as if it were a two-column journal.",
            "Clara checked the notebook margins and transcribed the final coordinates carefully.",
            "By noon the mountain trail was dry enough for the return descent to the harbor.",
            "Paragraph continuity depends on preserving full horizontal lines from margin to margin.",
            "This eighth full-width line confirms the entire page stays in natural reading order.",
        )
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
            PDPageContentStream(doc, page).use { cs ->
                lines.forEachIndexed { idx, line ->
                    cs.beginText()
                    cs.setFont(font, 11f)
                    cs.newLineAtOffset(54f, 760f - idx * 24f)
                    cs.showText(line)
                    cs.endText()
                }
            }
            doc.save(pdfFile)
        }

        val engine = DesktopPdfEngine.open("test-single-col", pdfFile, db = null)
        try {
            val extracted = engine.extractPageTextForReadAloud(0)
            var prevIdx = -1
            for (line in lines) {
                val idx = extracted.indexOf(line)
                assertTrue("Expected intact full line '$line' in order, got:\n$extracted", idx > prevIdx)
                prevIdx = idx
            }
            val chunks = MathSpeechVerbalizer.splitIntoSpeechChunks(extracted, "en")
            val combinedDisplay = chunks.joinToString(" ") { it.displayText }
            assertTrue("Expected full sentence intact in speech chunks: $combinedDisplay", combinedDisplay.contains("opened slowly toward the eastern ridge."))
            assertTrue("Expected right-half words immediately following left-half: $combinedDisplay", combinedDisplay.contains("right half of this line must be read right after the left half."))
        } finally {
            engine.close()
        }

        // Also verify against the real checked-in fixture PDF (field-notes.pdf)
        val fixture = File("../app/src/androidTest/assets/field-notes.pdf")
        assertTrue("Expected field-notes.pdf fixture at ${fixture.absolutePath}", fixture.isFile)
        val fixtureEngine = DesktopPdfEngine.open("test-field-notes", fixture, db = null)
        try {
            val extracted = fixtureEngine.extractPageTextForReadAloud(0)
            val seedIdx = extracted.indexOf("A seed travels lightly, carried by the air.")
            val betweenIdx = extracted.indexOf("Between the pages, a new landscape takes shape.")
            val lookIdx = extracted.indexOf("Look closely. There is always something to discover.")
            val booksIdx = extracted.indexOf("The books we keep become places we return to.")
            assertTrue("Expected intact sentences in field-notes.pdf:\n$extracted", seedIdx >= 0 && betweenIdx > seedIdx && lookIdx > betweenIdx && booksIdx > lookIdx)
        } finally {
            fixtureEngine.close()
        }
    }

    @Test
    fun desktopPdfEngineReadsTwoColumnPaperWithFullWidthHeaderInOrder() = runBlocking {
        val pdfFile = File(tmp.root, "two-col.pdf")
        val leftLines = (1..8).map { "Left column sentence $it continues smoothly." }
        val rightLines = (1..8).map { "Right column sentence $it follows after left." }
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(font, 16f)
                cs.newLineAtOffset(90f, 780f)
                cs.showText("Full Width Paper Title Spanning Both Columns")
                cs.endText()

                cs.beginText()
                cs.setFont(font, 10f)
                cs.newLineAtOffset(54f, 748f)
                cs.showText("Abstract: This full-width abstract sits cleanly above the two-column body text.")
                cs.endText()

                leftLines.forEachIndexed { idx, line ->
                    cs.beginText()
                    cs.setFont(font, 10f)
                    cs.newLineAtOffset(46f, 700f - idx * 20f)
                    cs.showText(line)
                    cs.endText()
                }
                rightLines.forEachIndexed { idx, line ->
                    cs.beginText()
                    cs.setFont(font, 10f)
                    cs.newLineAtOffset(320f, 700f - idx * 20f)
                    cs.showText(line)
                    cs.endText()
                }
                // Isolated bottom page number
                cs.beginText()
                cs.setFont(font, 9f)
                cs.newLineAtOffset(292f, 22f)
                cs.showText("7")
                cs.endText()
            }
            doc.save(pdfFile)
        }

        val engine = DesktopPdfEngine.open("test-two-col", pdfFile, db = null)
        try {
            val extracted = engine.extractPageTextForReadAloud(0)
            val titlePos = extracted.indexOf("Full Width Paper Title Spanning Both Columns")
            val abstractPos = extracted.indexOf("Abstract: This full-width abstract sits cleanly above the two-column body text.")
            val leftLastPos = extracted.indexOf(leftLines.last())
            val rightFirstPos = extracted.indexOf(rightLines.first())
            val rightLastPos = extracted.indexOf(rightLines.last())

            assertTrue("Expected intact title:\n$extracted", titlePos >= 0)
            assertTrue("Expected intact abstract after title:\n$extracted", abstractPos > titlePos)
            assertTrue("Expected left column before right column:\n$extracted", leftLastPos in (abstractPos + 1) until rightFirstPos)
            assertTrue("Expected all right column lines:\n$extracted", rightLastPos > rightFirstPos)
            assertFalse("Expected isolated bottom page number stripped:\n$extracted", extracted.trimEnd().endsWith("\n7"))
        } finally {
            engine.close()
        }
    }

    @Test
    fun desktopPdfEngineRespectsTwoUpCropBoxForReadAloud() = runBlocking {
        val pdfFile = File(tmp.root, "cropbox-2up.pdf")
        PDDocument().use { doc ->
            val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
            fun addCroppedHalf(cropX: Float) {
                val page = PDPage(PDRectangle(1000f, 700f))
                page.cropBox = PDRectangle(cropX, 0f, 500f, 700f)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    for (i in 0 until 6) {
                        cs.beginText()
                        cs.setFont(font, 11f)
                        cs.newLineAtOffset(40f, 600f - i * 24f)
                        cs.showText("Left spread page line $i spanning across the entire left half.")
                        cs.endText()

                        cs.beginText()
                        cs.setFont(font, 11f)
                        cs.newLineAtOffset(540f, 600f - i * 24f)
                        cs.showText("Right spread page line $i spanning across the entire right half.")
                        cs.endText()
                    }
                }
            }
            addCroppedHalf(0f)
            addCroppedHalf(500f)
            doc.save(pdfFile)
        }

        val engine = DesktopPdfEngine.open("test-cropbox", pdfFile, db = null)
        try {
            val page0 = engine.extractPageTextForReadAloud(0)
            val page1 = engine.extractPageTextForReadAloud(1)
            assertTrue("Page 0 should contain complete left-half lines:\n$page0", page0.contains("Left spread page line 0 spanning across the entire left half."))
            assertFalse("Page 0 should exclude cropped-out right-half text:\n$page0", page0.contains("Right spread page"))
            assertTrue("Page 1 should contain complete right-half lines:\n$page1", page1.contains("Right spread page line 0 spanning across the entire right half."))
            assertFalse("Page 1 should exclude cropped-out left-half text:\n$page1", page1.contains("Left spread page"))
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
