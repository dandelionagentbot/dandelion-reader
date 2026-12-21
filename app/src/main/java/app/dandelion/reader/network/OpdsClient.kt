package app.dandelion.reader.network

import app.dandelion.reader.data.BookEntity
import app.dandelion.reader.data.SyncValidator
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.net.URLEncoder

data class CatalogSyncResult(
    val searchTemplate: String?,
    val notModified: Boolean = false,
    val validator: SyncValidator? = null,
)

class OpdsClient(private val http: TrustedHttp, private val parser: OpdsParser = OpdsParser()) {
    suspend fun validate(): Pair<Connection, CatalogFeed> {
        val (finalUrl, body) = http.text(http.connection.endpoint)
        val canonical = finalUrl.trimEnd('/')
        val connection = http.connection.at(canonical)
        val feed = parser.parse(body, finalUrl, connection.libraryKey)
        val search = searchTemplate(feed)
        return connection.at(canonical, search) to feed
    }

    suspend fun synchronize(generation: Long, onBatch: suspend (List<BookEntity>) -> Unit): String? =
        synchronizeIncremental(generation, validator = null, onBatch = onBatch).searchTemplate

    suspend fun synchronizeIncremental(
        generation: Long,
        validator: SyncValidator? = null,
        onBatch: suspend (List<BookEntity>) -> Unit,
    ): CatalogSyncResult {
        val queue = ArrayDeque<String>()
        queue += http.connection.endpoint
        val visited = HashSet<String>()
        var search: String? = http.connection.searchTemplate
        var isEntry = true
        var entryValidator: SyncValidator? = null
        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val url = queue.removeFirst()
            if (!visited.add(url)) continue
            if (visited.size > 25_000) throw CatalogException("The catalog contains too many navigation links.")
            val (finalUrl, xml) = if (isEntry) {
                isEntry = false
                when (val conditional = http.textConditional(url, validator?.etag, validator?.lastModified)) {
                    ConditionalText.NotModified -> return CatalogSyncResult(search, notModified = true, validator = validator)
                    is ConditionalText.Modified -> {
                        if (!conditional.etag.isNullOrBlank() || !conditional.lastModified.isNullOrBlank()) {
                            entryValidator = SyncValidator(conditional.etag, conditional.lastModified)
                        }
                        conditional.finalUrl to conditional.body
                    }
                }
            } else {
                http.text(url)
            }
            visited += finalUrl
            val feed = parser.parse(xml, finalUrl, http.connection.libraryKey, generation)
            if (search == null) search = searchTemplate(feed)
            if (feed.books.isNotEmpty()) onBatch(feed.books)
            feed.next?.let { if (it !in visited) queue.addFirst(it) }
            // Follow the advertised Calibre-Web alphabetical catalog, then its advertised All entry.
            // No acquisition or navigation endpoint is constructed or guessed here.
            val alphabetical = feed.navigation.firstOrNull { it.href.substringBefore('?').trimEnd('/').endsWith("/opds/books") }
            val all = feed.navigation.firstOrNull { it.href.substringBefore('?').trimEnd('/').endsWith("/books/letter/00") }
            when {
                alphabetical != null -> queue.addFirst(alphabetical.href)
                all != null -> { queue.clear(); queue.addFirst(all.href) }
                feed.books.isEmpty() -> feed.navigation.asReversed().forEach { if (it.href !in visited) queue.addFirst(it.href) }
            }
        }
        return CatalogSyncResult(search, notModified = false, validator = entryValidator)
    }

    suspend fun search(query: String, onBatch: suspend (List<BookEntity>) -> Unit) {
        val template = http.connection.searchTemplate ?: return
        val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        var next: String? = template.replace("{searchTerms}", encoded)
            .replace("{searchTerms?}", encoded)
            .replace("{count?}", "100").replace("{startIndex?}", "0").replace("{startPage?}", "1")
            .replace(Regex("\\{[^}]+\\?\\}"), "")
        if (next!!.contains('{')) return
        val visited = HashSet<String>()
        while (next != null && visited.add(next)) {
            currentCoroutineContext().ensureActive()
            if (visited.size > 1000) throw CatalogException("Too many search result pages.")
            val (url, body) = http.text(next)
            val feed = parser.parse(body, url, http.connection.libraryKey)
            onBatch(feed.books)
            next = feed.next
        }
    }

    private suspend fun searchTemplate(feed: CatalogFeed): String? {
        val link = feed.search ?: return null
        return if (link.type.contains("opensearchdescription")) {
            val (url, xml) = http.text(link.href)
            parser.searchDescription(xml, url)
        } else link.href.takeIf { it.contains("{searchTerms}", ignoreCase = true) || it.contains("{searchTerms?}", ignoreCase = true) }
    }
}
