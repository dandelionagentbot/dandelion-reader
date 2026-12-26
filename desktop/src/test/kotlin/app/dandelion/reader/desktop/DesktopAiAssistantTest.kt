package app.dandelion.reader.desktop

import app.dandelion.reader.ai.LocalPythonRunner
import app.dandelion.reader.ai.OpenRouterConfig
import app.dandelion.reader.data.DesktopOpenRouterStore
import app.dandelion.reader.data.DesktopSecretVault
import app.dandelion.reader.reader.DesktopReaderPageExtractor
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DesktopAiAssistantTest {

    @Test
    fun desktopOpenRouterStore_encryptsAndReloadsConfig() {
        val dir = Files.createTempDirectory("dandelion-or-vault").toFile()
        try {
            val vault = DesktopSecretVault(dir)
            val store1 = DesktopOpenRouterStore(vault)
            assertFalse(store1.config.value.isConfigured)

            store1.save(OpenRouterConfig("sk-or-v1-secret-token-123", "anthropic/claude-sonnet-5.6", "Anthropic: Claude Sonnet 5.6"))
            assertTrue(store1.config.value.isConfigured)

            val sealedFile = File(dir, "openrouter_config.sealed")
            assertTrue(sealedFile.isFile)
            val rawDisk = sealedFile.readText()
            assertFalse("API key must never be stored in plaintext on disk", rawDisk.contains("sk-or-v1-secret-token-123"))

            val store2 = DesktopOpenRouterStore(vault).apply { load() }
            assertEquals("sk-or-v1-secret-token-123", store2.config.value.apiKey)
            assertEquals("anthropic/claude-sonnet-5.6", store2.config.value.modelSlug)
            assertEquals("Anthropic: Claude Sonnet 5.6", store2.config.value.modelName)

            store2.clear()
            assertFalse(store2.config.value.isConfigured)
            assertFalse(sealedFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun desktopReaderPageExtractor_extractsNativeLosslessPdfPageSubset() = runBlocking {
        val dir = Files.createTempDirectory("dandelion-pdf-extract").toFile()
        try {
            val pdfFile = File(dir, "sample.pdf")
            PDDocument().use { doc ->
                val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
                for (i in 1..4) {
                    val page = PDPage(PDRectangle.LETTER)
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.beginText()
                        cs.setFont(font, 14f)
                        cs.newLineAtOffset(72f, 700f)
                        cs.showText("Unique marker for page number $i")
                        cs.endText()
                    }
                }
                doc.save(pdfFile)
            }

            val attachment = DesktopReaderPageExtractor.extractPdfPages(pdfFile, listOf(0, 2)).getOrThrow()
            assertEquals("application/pdf", attachment.mimeType)
            assertEquals("Pages 1, 3", attachment.label)
            val bytes = requireNotNull(attachment.pdfBytes)
            assertTrue(bytes.size > 100)

            Loader.loadPDF(bytes).use { subset ->
                assertEquals(2, subset.numberOfPages)
                val extractedText = PDFTextStripper().getText(subset)
                assertTrue(extractedText.contains("page number 1"))
                assertFalse(extractedText.contains("page number 2"))
                assertTrue(extractedText.contains("page number 3"))
                assertFalse(extractedText.contains("page number 4"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun desktopLocalPythonRunner_runsEmbeddedWasmFromDesktopClasspath() = runBlocking {
        val res = LocalPythonRunner.run("import math\nprint(int(math.pow(3, 5)))")
        assertTrue("Expected success, stderr=${res.stderr}", res.isSuccess)
        assertEquals("243", res.stdout.trim())
    }
}
