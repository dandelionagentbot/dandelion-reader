package app.dandelion.reader.data

import androidx.room.*
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import org.json.JSONArray

enum class ReadingMode { CONTINUOUS, BOOK }

fun stableHash(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

fun normalizeSearch(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
    .replace('ł', 'l').replace("ß", "ss").replace('ø', 'o')
    .replace(Regex("\\s+"), " ").trim()

class SearchQuery(query: String) {
    private val terms = normalizeSearch(query).split(' ').filter { it.isNotBlank() }
    fun matches(haystack: String): Boolean = terms.all { haystack.contains(it) }
}
fun matchesSearch(haystack: String, query: String): Boolean = SearchQuery(query).matches(haystack)

@Entity(tableName = "books", indices = [Index("libraryKey")])
data class BookEntity(
    @PrimaryKey val id: String,
    val libraryKey: String,
    val remoteId: String,
    val title: String,
    val authors: List<String>,
    val description: String = "",
    val tags: List<String> = emptyList(),
    val series: String = "",
    val coverUrl: String? = null,
    val coverPath: String? = null,
    val pdfUrl: String? = null,
    val pdfBytes: Long = 0,
    val revision: String = "",
    val searchText: String = "",
    val seenAt: Long = 0,
    val available: Boolean = true,
) {
    val author: String get() = authors.joinToString(", ")
}

@Entity(tableName = "progress")
data class ReadingProgress(
    @PrimaryKey val bookId: String,
    val page: Int = 0,
    val pageCount: Int = 0,
    val offset: Float = 0f,
    val mode: ReadingMode = ReadingMode.CONTINUOUS,
    val started: Boolean = true,
    val finished: Boolean = false,
    val lastRead: Long = System.currentTimeMillis(),
) {
    val fraction: Float get() = if (finished) 1f else if (pageCount > 0)
        ((page + offset.coerceIn(0f, 1f)) / pageCount).coerceIn(0f, 1f) else 0f
}

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val bookId: String,
    val state: String = QUEUED,
    val bytes: Long = 0,
    val total: Long = 0,
    val path: String? = null,
    val error: String? = null,
) {
    val active: Boolean get() = state == QUEUED || state == RUNNING
    companion object {
        const val QUEUED = "queued"
        const val RUNNING = "running"
        const val READY = "ready"
        const val FAILED = "failed"
    }
}

data class LibraryBook(
    @Embedded val book: BookEntity,
    @Relation(parentColumn = "id", entityColumn = "bookId") val progress: ReadingProgress?,
    @Relation(parentColumn = "id", entityColumn = "bookId") val download: DownloadEntity?,
)

class Converters {
    @TypeConverter fun encodeList(value: List<String>): String = JSONArray(value).toString()
    @TypeConverter fun decodeList(value: String): List<String> = JSONArray(value).let { a ->
        List(a.length()) { a.getString(it) }
    }
    @TypeConverter fun encodeMode(value: ReadingMode): String = value.name
    @TypeConverter fun decodeMode(value: String): ReadingMode = runCatching { ReadingMode.valueOf(value) }
        .getOrDefault(ReadingMode.CONTINUOUS)
}
