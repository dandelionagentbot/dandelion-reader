package app.dandelion.reader.network

import app.dandelion.reader.data.BookEntity
import app.dandelion.reader.data.SyncValidator
import app.dandelion.reader.data.stableHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.net.URLEncoder

data class SyncedBookShelf(
    val id: String,
    val name: String,
    val isMagic: Boolean = false,
    val sortOrder: Int = 0,
    val bookIds: List<String> = emptyList(),
)

data class CatalogSyncResult(
    val searchTemplate: String?,
    val notModified: Boolean = false,
    val validator: SyncValidator? = null,
    val shelves: List<SyncedBookShelf> = emptyList(),
    val shelvesSynced: Boolean = false,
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
        val seenBookIds = HashSet<String>()
        var search: String? = http.connection.searchTemplate
        var isEntry = true
        var entryValidator: SyncValidator? = null
        var advertisedBooksUrl: String? = null
        val advertisedShelfIndexes = LinkedHashSet<String>()
        val advertisedMagicShelfIndexes = LinkedHashSet<String>()
        val rootDirectShelves = LinkedHashMap<String, Pair<CatalogLink, Boolean>>()

        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val url = queue.removeFirst()
            if (!visited.add(url)) continue
            if (visited.size > 25_000) throw CatalogException("The catalog contains too many navigation links.")
            val wasEntry = isEntry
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
            if (feed.books.isNotEmpty()) {
                feed.books.forEach { seenBookIds += it.id }
                onBatch(feed.books)
            }
            feed.next?.let { if (it !in visited) queue.addFirst(it) }
            if (wasEntry) {
                for (nav in feed.navigation) {
                    val path = nav.href.substringBefore('?').trimEnd('/')
                    when {
                        path.endsWith("/shelfindex", ignoreCase = true) -> advertisedShelfIndexes += nav.href
                        path.endsWith("/magicshelfindex", ignoreCase = true) -> advertisedMagicShelfIndexes += nav.href
                        REGULAR_SHELF_PATH.containsMatchIn(path) -> {
                            val sid = shelfIdFromHref(nav.href, isMagic = false)
                            rootDirectShelves.putIfAbsent(sid, nav to false)
                        }
                        MAGIC_SHELF_PATH.containsMatchIn(path) -> {
                            val sid = shelfIdFromHref(nav.href, isMagic = true)
                            rootDirectShelves.putIfAbsent(sid, nav to true)
                        }
                    }
                }
            }
            // Follow the advertised Calibre-Web alphabetical catalog, then its advertised All entry.
            val alphabetical = feed.navigation.firstOrNull { it.href.substringBefore('?').trimEnd('/').endsWith("/opds/books") }
            if (wasEntry && alphabetical != null) advertisedBooksUrl = alphabetical.href
            val all = feed.navigation.firstOrNull { it.href.substringBefore('?').trimEnd('/').endsWith("/books/letter/00") }
            when {
                alphabetical != null -> queue.addFirst(alphabetical.href)
                all != null -> { queue.clear(); queue.addFirst(all.href) }
                feed.books.isEmpty() -> feed.navigation.asReversed().forEach { if (it.href !in visited) queue.addFirst(it.href) }
            }
        }

        val (shelvesSynced, shelves) = syncShelves(
            generation = generation,
            advertisedBooksUrl = advertisedBooksUrl,
            advertisedShelfIndexes = advertisedShelfIndexes,
            advertisedMagicShelfIndexes = advertisedMagicShelfIndexes,
            rootDirectShelves = rootDirectShelves,
            seenBookIds = seenBookIds,
            onBatch = onBatch,
        )
        return CatalogSyncResult(
            searchTemplate = search,
            notModified = false,
            validator = entryValidator,
            shelves = shelves,
            shelvesSynced = shelvesSynced,
        )
    }

    private data class DiscoveredShelf(
        val id: String,
        val name: String,
        val href: String,
        val isMagic: Boolean,
    )

    private suspend fun syncShelves(
        generation: Long,
        advertisedBooksUrl: String?,
        advertisedShelfIndexes: Set<String>,
        advertisedMagicShelfIndexes: Set<String>,
        rootDirectShelves: Map<String, Pair<CatalogLink, Boolean>>,
        seenBookIds: MutableSet<String>,
        onBatch: suspend (List<BookEntity>) -> Unit,
    ): Pair<Boolean, List<SyncedBookShelf>> {
        val hasCalibreBooks = advertisedBooksUrl != null
        if (!hasCalibreBooks &&
            advertisedShelfIndexes.isEmpty() &&
            advertisedMagicShelfIndexes.isEmpty() &&
            rootDirectShelves.isEmpty()
        ) {
            return false to emptyList()
        }

        val discoveredRegular = LinkedHashMap<String, DiscoveredShelf>()
        val discoveredMagic = LinkedHashMap<String, DiscoveredShelf>()
        var anyIndexOrShelfChecked = rootDirectShelves.isNotEmpty()

        val opdsRootPrefix = advertisedBooksUrl?.substringBefore('?')?.trimEnd('/')?.removeSuffix("/books")
        val regularIndexCandidates = buildList {
            advertisedShelfIndexes.forEach { add(it to false) }
            if (advertisedShelfIndexes.isEmpty() && opdsRootPrefix != null) {
                add("$opdsRootPrefix/shelfindex" to true)
            }
        }
        val magicIndexCandidates = buildList {
            advertisedMagicShelfIndexes.forEach { add(it to false) }
            if (advertisedMagicShelfIndexes.isEmpty() && opdsRootPrefix != null) {
                add("$opdsRootPrefix/magicshelfindex" to true)
            }
        }

        var indexTransientFailure = false

        suspend fun crawlShelfIndex(indexUrl: String, isMagicIndex: Boolean, isProbe: Boolean): Boolean {
            var next: String? = indexUrl
            val visitedPages = HashSet<String>()
            var loadedAnyPage = false
            while (next != null && visitedPages.add(next)) {
                currentCoroutineContext().ensureActive()
                if (visitedPages.size > 200) break
                val (finalUrl, xml) = try {
                    http.text(next)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AuthenticationException) {
                    throw e
                } catch (e: Exception) {
                    if (!loadedAnyPage && (isProbe || isNotFoundError(e))) return false
                    // Transient error mid-index or on an advertised shelf index: abort replacement so cached shelves stay intact.
                    indexTransientFailure = true
                    return false
                }
                visitedPages += finalUrl
                val feed = try {
                    parser.parse(xml, finalUrl, http.connection.libraryKey, generation)
                } catch (e: Exception) {
                    if (!loadedAnyPage && isProbe) return false
                    indexTransientFailure = true
                    return false
                }
                loadedAnyPage = true
                for (nav in feed.navigation) {
                    val path = nav.href.substringBefore('?').trimEnd('/')
                    val entryIsMagic = isMagicIndex || MAGIC_SHELF_PATH.containsMatchIn(path)
                    val sid = shelfIdFromHref(nav.href, isMagic = entryIsMagic)
                    val title = nav.title.trim().ifBlank { fallbackShelfName(sid) }
                    val target = if (entryIsMagic) discoveredMagic else discoveredRegular
                    target.putIfAbsent(sid, DiscoveredShelf(sid, title, nav.href, entryIsMagic))
                }
                next = feed.next
            }
            return loadedAnyPage
        }

        for ((url, isProbe) in regularIndexCandidates) {
            if (crawlShelfIndex(url, isMagicIndex = false, isProbe = isProbe)) {
                anyIndexOrShelfChecked = true
            }
            if (indexTransientFailure) return false to emptyList()
        }
        for ((url, isProbe) in magicIndexCandidates) {
            if (crawlShelfIndex(url, isMagicIndex = true, isProbe = isProbe)) {
                anyIndexOrShelfChecked = true
            }
            if (indexTransientFailure) return false to emptyList()
        }

        // Merge any direct shelf entries listed on the OPDS root (e.g., CWA "my_shelves")
        for ((sid, pair) in rootDirectShelves) {
            val (nav, isMagic) = pair
            val target = if (isMagic) discoveredMagic else discoveredRegular
            val title = nav.title.trim().ifBlank { fallbackShelfName(sid) }
            target.putIfAbsent(sid, DiscoveredShelf(sid, title, nav.href, isMagic))
        }

        if (!anyIndexOrShelfChecked) return false to emptyList()

        val allDiscovered = discoveredRegular.values.toList() + discoveredMagic.values.toList()
        val syncedShelves = ArrayList<SyncedBookShelf>(allDiscovered.size)

        for ((index, shelf) in allDiscovered.withIndex()) {
            val shelfBookIds = LinkedHashSet<String>()
            var next: String? = shelf.href
            val visitedPages = HashSet<String>()
            var missingShelf = false
            while (next != null && visitedPages.add(next)) {
                currentCoroutineContext().ensureActive()
                if (visitedPages.size > 1_000) break
                val (finalUrl, xml) = try {
                    http.text(next)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AuthenticationException) {
                    throw e
                } catch (e: Exception) {
                    if (isNotFoundError(e)) {
                        missingShelf = true
                        break
                    }
                    // Transient error fetching a shelf feed: keep previously cached shelves rather than corrupting them.
                    return false to emptyList()
                }
                visitedPages += finalUrl
                val feed = try {
                    parser.parse(xml, finalUrl, http.connection.libraryKey, generation)
                } catch (_: Exception) {
                    return false to emptyList()
                }
                if (feed.books.isNotEmpty()) {
                    val unseen = ArrayList<BookEntity>()
                    for (book in feed.books) {
                        shelfBookIds += book.id
                        if (seenBookIds.add(book.id)) unseen += book
                    }
                    if (unseen.isNotEmpty()) onBatch(unseen)
                }
                next = feed.next
            }
            if (!missingShelf) {
                syncedShelves += SyncedBookShelf(
                    id = shelf.id,
                    name = shelf.name,
                    isMagic = shelf.isMagic,
                    sortOrder = index,
                    bookIds = shelfBookIds.toList(),
                )
            }
        }
        return true to syncedShelves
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

    companion object {
        private val REGULAR_SHELF_PATH = Regex("/shelf/([^/?#]+)$", RegexOption.IGNORE_CASE)
        private val MAGIC_SHELF_PATH = Regex("/magicshelf/([^/?#]+)$", RegexOption.IGNORE_CASE)

        internal fun shelfIdFromHref(href: String, isMagic: Boolean): String {
            val path = href.substringBefore('?').trimEnd('/')
            if (isMagic) {
                MAGIC_SHELF_PATH.find(path)?.groupValues?.get(1)?.let { return "magicshelf:$it" }
            } else {
                REGULAR_SHELF_PATH.find(path)?.groupValues?.get(1)?.let { return "shelf:$it" }
                MAGIC_SHELF_PATH.find(path)?.groupValues?.get(1)?.let { return "magicshelf:$it" }
            }
            return "shelf:${stableHash(path).take(16)}"
        }

        private fun fallbackShelfName(shelfId: String): String {
            val suffix = shelfId.substringAfter(':', shelfId)
            return if (shelfId.startsWith("magicshelf:")) "Magic Shelf $suffix" else "Shelf $suffix"
        }

        private fun isNotFoundError(error: Exception): Boolean {
            val msg = error.message.orEmpty()
            return msg.contains("not found", ignoreCase = true) || msg.contains("HTTP 404") || msg.contains("HTTP 403")
        }
    }
}
