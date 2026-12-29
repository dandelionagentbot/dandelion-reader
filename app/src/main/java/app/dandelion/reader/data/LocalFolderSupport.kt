package app.dandelion.reader.data

import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.tr
import java.net.URLDecoder
import java.util.Locale

data class LocalFolderScanSummary(
    val foldersScanned: Int = 0,
    val booksAdded: Int = 0,
    val booksUpdated: Int = 0,
    val booksRemoved: Int = 0,
    val totalMatchedFiles: Int = 0,
    val skippedInvalid: Int = 0,
    val folderErrors: List<String> = emptyList(),
) {
    operator fun plus(other: LocalFolderScanSummary): LocalFolderScanSummary = LocalFolderScanSummary(
        foldersScanned = foldersScanned + other.foldersScanned,
        booksAdded = booksAdded + other.booksAdded,
        booksUpdated = booksUpdated + other.booksUpdated,
        booksRemoved = booksRemoved + other.booksRemoved,
        totalMatchedFiles = totalMatchedFiles + other.totalMatchedFiles,
        skippedInvalid = skippedInvalid + other.skippedInvalid,
        folderErrors = folderErrors + other.folderErrors,
    )
}

object LocalFolderSupport {
    const val MAX_SCAN_DEPTH = 32
    const val MAX_FILES_PER_FOLDER = 10_000

    private val SUPPORTED_EXTENSIONS = setOf("pdf", "epub")
    private val SUPPORTED_MIMES = setOf(
        "application/pdf",
        "application/x-pdf",
        "application/epub+zip",
        "application/epub",
    )

    fun shouldSkipDirectoryName(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.startsWith(".")) return true
        if (trimmed.equals("__MACOSX", ignoreCase = true)) return true
        return false
    }

    fun isSupportedBookFileName(name: String, mimeType: String? = null): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith(".")) return false
        if (trimmed.endsWith(".part", ignoreCase = true)) return false
        if (trimmed.endsWith(".tmp", ignoreCase = true)) return false
        val dot = trimmed.lastIndexOf('.')
        if (dot > 0 && dot < trimmed.lastIndex) {
            val ext = trimmed.substring(dot + 1).lowercase(Locale.ROOT)
            return ext in SUPPORTED_EXTENSIONS
        }
        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return normalizedMime in SUPPORTED_MIMES
    }

    fun inferredFormat(name: String, mimeType: String? = null): BookFormat {
        val lower = name.trim().lowercase(Locale.ROOT)
        if (lower.endsWith(".epub")) return BookFormat.EPUB
        if (lower.endsWith(".pdf")) return BookFormat.PDF
        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (normalizedMime.contains("epub")) BookFormat.EPUB else BookFormat.PDF
    }

    fun normalizeRelativePath(parentRelative: String, childName: String): String {
        val cleanChild = childName.trim().trim('/')
        val cleanParent = parentRelative.trim().trim('/')
        return if (cleanParent.isEmpty()) cleanChild else "$cleanParent/$cleanChild"
    }

    fun subfolderOf(relativePath: String): String {
        val normalized = relativePath.replace('\\', '/').trim('/')
        val slash = normalized.lastIndexOf('/')
        return if (slash > 0) normalized.substring(0, slash) else ""
    }

    fun formatFolderSourceLabel(folderDisplayName: String, relativePath: String): String {
        val base = folderDisplayName.trim().ifBlank { "Local folder" }
        val sub = subfolderOf(relativePath)
        return if (sub.isEmpty()) base else "$base / ${sub.replace("/", " / ")}"
    }

    /**
     * Extracts a clean human-readable display name and path subtitle from an Android SAF tree URI
     * or `file://` URI (also works in pure JVM tests without Android `Uri` APIs).
     */
    fun describeTreeUri(rawUri: String, queriedDisplayName: String? = null): Pair<String, String> {
        val trimmed = rawUri.trim()
        if (trimmed.startsWith("file://", ignoreCase = true)) {
            val decodedPath = runCatching {
                URLDecoder.decode(trimmed.removePrefix("file://"), "UTF-8")
            }.getOrDefault(trimmed.removePrefix("file://")).trimEnd('/', '\\')
            val last = decodedPath.substringAfterLast('/').substringAfterLast('\\').ifBlank { decodedPath }
            return (queriedDisplayName?.trim()?.takeIf { it.isNotBlank() } ?: last) to decodedPath
        }
        val treePart = trimmed.substringAfter("/tree/", missingDelimiterValue = "")
            .substringBefore("/document/")
            .substringBefore('?')
        if (treePart.isNotEmpty()) {
            val decoded = runCatching { URLDecoder.decode(treePart, "UTF-8") }.getOrDefault(treePart)
            val colon = decoded.indexOf(':')
            val volume = if (colon >= 0) decoded.substring(0, colon) else ""
            val relPath = if (colon >= 0) decoded.substring(colon + 1).trim('/') else decoded.trim('/')
            val volumeLabel = when {
                volume.equals("primary", ignoreCase = true) -> "Internal storage"
                volume.equals("home", ignoreCase = true) -> "Documents"
                volume.isNotBlank() -> volume
                else -> ""
            }
            val segments = relPath.split('/').filter { it.isNotBlank() }
            val fallbackName = segments.lastOrNull() ?: volumeLabel.ifBlank { "Local folder" }
            val displayName = queriedDisplayName?.trim()?.takeIf { it.isNotBlank() } ?: fallbackName
            val pathLabel = buildList {
                if (volumeLabel.isNotBlank()) add(volumeLabel)
                addAll(segments)
            }.joinToString(" / ").ifBlank { displayName }
            return displayName to pathLabel
        }
        val fallback = queriedDisplayName?.trim()?.takeIf { it.isNotBlank() }
            ?: trimmed.substringAfterLast('/').ifBlank { "Local folder" }
        return fallback to fallback
    }

    fun formatAddFolderMessage(
        folderName: String,
        summary: LocalFolderScanSummary,
        lang: AppLanguage = AppI18n.currentLanguage,
    ): String {
        val skippedSuffix = if (summary.skippedInvalid > 0) {
            if (summary.skippedInvalid == 1) tr(" (1 unreadable skipped)", " (1 ilegible omitido)", lang)
            else tr(" (${summary.skippedInvalid} unreadable skipped)", " (${summary.skippedInvalid} ilegibles omitidos)", lang)
        } else {
            ""
        }
        return when {
            summary.folderErrors.isNotEmpty() && summary.totalMatchedFiles == 0 ->
                summary.folderErrors.first()
            summary.booksAdded > 0 -> {
                val base = if (summary.booksAdded == 1) {
                    tr("Added 1 book from \"$folderName\"", "1 libro añadido desde \"$folderName\"", lang)
                } else {
                    tr("Added ${summary.booksAdded} books from \"$folderName\"", "${summary.booksAdded} libros añadidos desde \"$folderName\"", lang)
                }
                base + skippedSuffix
            }
            summary.totalMatchedFiles > 0 -> {
                val base = if (summary.totalMatchedFiles == 1) {
                    tr("Linked \"$folderName\" (1 book already in library)", "\"$folderName\" vinculada (1 libro ya estaba en la biblioteca)", lang)
                } else {
                    tr("Linked \"$folderName\" (${summary.totalMatchedFiles} books already in library)", "\"$folderName\" vinculada (${summary.totalMatchedFiles} libros ya estaban en la biblioteca)", lang)
                }
                base + skippedSuffix
            }
            else -> tr(
                "Added folder \"$folderName\" (no PDF or EPUB files found yet)",
                "Carpeta \"$folderName\" añadida (aún no se encontraron archivos PDF ni EPUB)",
                lang,
            ) + skippedSuffix
        }
    }

    fun formatRescanSummaryMessage(
        summary: LocalFolderScanSummary,
        lang: AppLanguage = AppI18n.currentLanguage,
    ): String? {
        if (summary.folderErrors.isNotEmpty() && summary.booksAdded == 0 && summary.booksRemoved == 0) {
            return summary.folderErrors.first()
        }
        if (summary.booksAdded == 0 && summary.booksUpdated == 0 && summary.booksRemoved == 0) {
            return null
        }
        val parts = ArrayList<String>(3)
        if (summary.booksAdded > 0) {
            parts += if (summary.booksAdded == 1) tr("1 added", "1 añadido", lang)
            else tr("${summary.booksAdded} added", "${summary.booksAdded} añadidos", lang)
        }
        if (summary.booksUpdated > 0) {
            parts += if (summary.booksUpdated == 1) tr("1 updated", "1 actualizado", lang)
            else tr("${summary.booksUpdated} updated", "${summary.booksUpdated} actualizados", lang)
        }
        if (summary.booksRemoved > 0) {
            parts += if (summary.booksRemoved == 1) tr("1 removed", "1 eliminado", lang)
            else tr("${summary.booksRemoved} removed", "${summary.booksRemoved} eliminados", lang)
        }
        return tr(
            "Local folders updated: ${parts.joinToString(", ")}",
            "Carpetas locales actualizadas: ${parts.joinToString(", ")}",
            lang,
        )
    }

    fun formatBookCount(count: Int, lang: AppLanguage = AppI18n.currentLanguage): String = when (count) {
        0 -> tr("No books", "Sin libros", lang)
        1 -> tr("1 book", "1 libro", lang)
        else -> tr("$count books", "$count libros", lang)
    }
}
