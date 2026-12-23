package app.dandelion.reader.data

enum class BookFormat(val extension: String, val mime: String) {
    PDF("pdf", "application/pdf"), EPUB("epub", "application/epub+zip");

    fun url(book: BookEntity) = if (this == EPUB) book.epubUrl else book.pdfUrl
    fun bytes(book: BookEntity) = if (this == EPUB) book.epubBytes else book.pdfBytes

    companion object {
        fun fromPath(path: String?) = if (path?.endsWith(".epub", true) == true) EPUB else PDF
    }
}

val BookEntity.downloadFormats get() = BookFormat.entries.filter { it.url(this) != null }
val BookEntity.defaultFormat get() = if (hasPdf) BookFormat.PDF else BookFormat.EPUB
val BookEntity.readable get() = hasPdf || epubUrl != null || isLocal
val LibraryBook.format get() = download?.path?.let(BookFormat::fromPath) ?: book.defaultFormat
