package app.dandelion.reader.reader

import android.content.Context
import app.dandelion.reader.ai.PageRangeParser
import app.dandelion.reader.ai.ReaderAiAttachment
import app.dandelion.reader.epub.EpubBlock
import app.dandelion.reader.epub.EpubBook
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

object AndroidReaderPageExtractor {
    private const val MAX_PDF_ATTACHMENT_BYTES = 16 * 1024 * 1024

    suspend fun extractPdfPages(
        context: Context,
        pdfFile: File,
        zeroBasedPages: List<Int>,
        password: String? = null,
    ): Result<ReaderAiAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val sorted = zeroBasedPages.distinct().sorted()
            require(sorted.isNotEmpty()) { "No pages selected." }
            PDFBoxResourceLoader.init(context.applicationContext)
            val src = if (!password.isNullOrEmpty()) PDDocument.load(pdfFile, password) else PDDocument.load(pdfFile)
            src.use { sourceDoc ->
                val out = PDDocument()
                out.use { targetDoc ->
                    val total = sourceDoc.numberOfPages
                    for (idx in sorted) {
                        require(idx in 0 until total) { "Page ${idx + 1} is out of range (1–$total)." }
                        targetDoc.importPage(sourceDoc.getPage(idx))
                    }
                    val baos = ByteArrayOutputStream()
                    targetDoc.save(baos)
                    val bytes = baos.toByteArray()
                    require(bytes.size <= MAX_PDF_ATTACHMENT_BYTES) {
                        "Selected pages exceed the ${MAX_PDF_ATTACHMENT_BYTES / (1024 * 1024)} MB attachment limit. Attach fewer pages."
                    }
                    val label = PageRangeParser.formatZeroBased(sorted, isChapter = false)
                    val slugPages = sorted.joinToString("-") { (it + 1).toString() }.take(32)
                    ReaderAiAttachment(
                        label = label,
                        filename = "pages-$slugPages.pdf",
                        mimeType = "application/pdf",
                        pdfBytes = bytes,
                        pageIndicesZeroBased = sorted,
                    )
                }
            }
        }
    }

    suspend fun extractEpubChapters(
        epub: EpubBook,
        zeroBasedChapters: List<Int>,
    ): Result<ReaderAiAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val sorted = zeroBasedChapters.distinct().sorted()
            require(sorted.isNotEmpty()) { "No chapters selected." }
            val text = buildString {
                for (idx in sorted) {
                    require(idx in 0 until epub.sectionCount) { "Chapter ${idx + 1} is out of range." }
                    val sec = epub.section(idx)
                    val title = epub.chapterTitleFor(idx)
                    if (isNotEmpty()) append("\n\n")
                    append("### Chapter ").append(idx + 1)
                    if (title.isNotBlank()) append(": ").append(title)
                    append('\n')
                    for (block in sec.blocks) {
                        val line = when (block) {
                            is EpubBlock.Heading -> "\n## ${block.text.text}\n"
                            is EpubBlock.Paragraph -> block.text.text
                            is EpubBlock.Blockquote -> "> ${block.text.text}"
                            is EpubBlock.CodeBlock -> "```\n${block.text}\n```"
                            is EpubBlock.ListItem -> "• ${block.text.text}"
                            else -> ""
                        }
                        if (line.isNotBlank()) {
                            append(line).append('\n')
                        }
                    }
                }
            }.trim()
            val label = PageRangeParser.formatZeroBased(sorted, isChapter = true)
            ReaderAiAttachment(
                label = label,
                filename = "chapters-${sorted.first() + 1}.txt",
                mimeType = "text/plain",
                textContent = text,
                pageIndicesZeroBased = sorted,
            )
        }
    }
}
