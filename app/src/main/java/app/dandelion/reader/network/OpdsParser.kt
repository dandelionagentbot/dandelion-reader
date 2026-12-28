package app.dandelion.reader.network

import app.dandelion.reader.data.BookEntity
import app.dandelion.reader.data.normalizeSearch
import app.dandelion.reader.data.stableHash
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

data class CatalogLink(val href: String, val rel: String, val type: String, val title: String = "", val length: Long = 0)
data class CatalogFeed(val books: List<BookEntity>, val navigation: List<CatalogLink>, val next: String?, val search: CatalogLink?)

/** OPDS 1.x/Atom, including Calibre-Web's XHTML metadata and relative proxy-prefixed links. */
class OpdsParser {
    private data class Node(val name: String, val namespace: String, val attributes: Map<String, String>, val children: List<Node>, val text: String, val base: String) {
        fun attr(name: String) = attributes[name].orEmpty()
        fun child(name: String) = children.firstOrNull { it.name == name }
        fun value(name: String) = child(name)?.text.orEmpty().trim()
    }

    fun parse(xml: String, source: String, libraryKey: String, generation: Long = 0): CatalogFeed {
        val root = root(xml, source)
        if (root.name != "feed" || root.namespace != "http://www.w3.org/2005/Atom")
            throw CatalogException("This address did not return an OPDS catalog.")
        val links = root.children.filter { it.name == "link" }.mapNotNull(::link)
        val books = ArrayList<BookEntity>()
        val navigation = ArrayList<CatalogLink>()
        root.children.filter { it.name == "entry" }.forEach { entry ->
            val entryLinks = entry.children.filter { it.name == "link" }.mapNotNull(::link)
            val acquisitions = entryLinks.filter { it.rel.startsWith("http://opds-spec.org/acquisition") || it.rel.startsWith("https://opds-spec.org/acquisition") }
            val navLinks = entryLinks.filter { it.type.contains("atom+xml") && it.rel !in setOf("alternate", "search", "up", "start", "self") }
            val remoteId = entry.value("id")
            val cover = entryLinks.firstOrNull { it.rel.endsWith("/image") }
                ?: entryLinks.firstOrNull { it.rel.endsWith("/image/thumbnail") }
            if (acquisitions.isNotEmpty() || (remoteId.startsWith("urn:uuid:") && navLinks.isEmpty())) {
                val title = entry.value("title").ifBlank { "Untitled" }
                val authors = entry.children.filter { it.name == "author" }.map { it.value("name") }.filter(String::isNotBlank)
                val tags = entry.children.filter { it.name == "category" }.map { it.attr("label").ifBlank { it.attr("term") } }.filter(String::isNotBlank).distinct()
                val description = plainText(entry.value("content").ifBlank { entry.value("summary") })
                val meta = entry.children.filter { it.name == "meta" }
                val series = meta.firstOrNull { it.attr("name") == "calibre:series" }?.attr("content")
                    ?: entry.child("series")?.let { it.attr("name").ifBlank { it.text.trim() } }
                    ?: meta.firstOrNull { it.attr("property") == "belongs-to-collection" }?.text?.trim()
                    ?: Regex("(?im)^\\s*SERIES:\\s*(.+)$").find(description)?.groupValues?.get(1).orEmpty()
                val pdf = acquisitions.firstOrNull { it.type.substringBefore(';').trim().lowercase() in setOf("application/pdf", "application/x-pdf") }
                    ?: acquisitions.firstOrNull {
                        val mime = it.type.substringBefore(';').trim().lowercase()
                        val path = it.href.substringBefore('?').lowercase()
                        (it.title.equals("PDF", true) || path.endsWith("/pdf") || path.endsWith("/pdf/") || path.endsWith(".pdf")) &&
                            mime in setOf("application/octet-stream", "binary/octet-stream", "")
                    }
                val epub = acquisitions.firstOrNull { it.type.substringBefore(';').trim().lowercase() in setOf("application/epub+zip", "application/epub") }
                    ?: acquisitions.firstOrNull {
                        val mime = it.type.substringBefore(';').trim().lowercase()
                        val path = it.href.substringBefore('?').lowercase()
                        (it.title.equals("EPUB", true) || path.endsWith("/epub") || path.endsWith("/epub/") || path.endsWith(".epub")) &&
                            mime in setOf("application/octet-stream", "binary/octet-stream", "")
                    }
                val formats = acquisitions.mapNotNull(::formatLabel).distinct()
                val language = entry.value("language")
                val publisher = entry.value("publisher")
                val isbn = entry.children
                    .filter { it.name == "identifier" }
                    .map { it.text.trim() }
                    .firstOrNull { it.startsWith("urn:isbn:", ignoreCase = true) || ISBN_PATTERN.matches(it) }
                    ?.removePrefix("urn:isbn:")?.removePrefix("URN:ISBN:")?.trim()
                    .orEmpty()
                val updated = entry.value("updated")
                val published = entry.value("published").ifBlank { entry.value("issued") }
                val publishedAt = parseTimestamp(published).takeIf { it > 0L }
                    ?: parseTimestamp(updated)
                val id = remoteId.ifBlank { acquisitions.firstOrNull()?.href ?: cover?.href.orEmpty() }
                if (id.isNotBlank()) books += BookEntity(
                    id = stableHash("$libraryKey|$id"), libraryKey = libraryKey, remoteId = id,
                    title = title, authors = authors, description = description, tags = tags, series = series,
                    coverUrl = cover?.href, pdfUrl = pdf?.href, pdfBytes = pdf?.length ?: 0,
                    epubUrl = epub?.href, epubBytes = epub?.length ?: 0,
                    revision = updated, seenAt = generation,
                    publishedAt = publishedAt, language = language, publisher = publisher, isbn = isbn, formats = formats,
                    searchText = normalizeSearch(listOf(title, authors.joinToString(" "), tags.joinToString(" "), series, publisher, isbn, language, description).joinToString(" ")),
                )
            } else {
                val entryTitle = entry.value("title")
                navigation += navLinks.map { nav ->
                    if (nav.title.isBlank() && entryTitle.isNotBlank()) nav.copy(title = entryTitle) else nav
                }
            }
        }
        val search = links.firstOrNull { it.rel == "search" && it.type.contains("atom+xml") && it.href.contains("searchTerms", true) }
            ?: links.firstOrNull { it.rel == "search" }
        return CatalogFeed(books, navigation.distinctBy { it.href }, links.firstOrNull { it.rel == "next" }?.href, search)
    }

    fun searchDescription(xml: String, source: String): String? {
        val root = root(xml, source)
        if (root.name != "OpenSearchDescription") return null
        return root.children.firstOrNull { it.name == "Url" && it.attr("type").contains("atom+xml") }
            ?.let { resolve(it.base, it.attr("template")) }
    }

    private fun link(node: Node): CatalogLink? {
        val href = resolve(node.base, node.attr("href")) ?: return null
        return CatalogLink(href, node.attr("rel"), node.attr("type"), node.attr("title"), node.attr("length").toLongOrNull()?.coerceAtLeast(0) ?: 0)
    }

    private fun root(xml: String, source: String): Node {
        if (Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(xml))
            throw CatalogException("The catalog contains an unsafe XML declaration.")
        try {
            val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
            // Android KXml always reports DOCDECL processing on; desktop KXml may reject the flag.
            // The declaration rejection above is the security boundary on every runtime.
            runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            parser.setInput(StringReader(xml))
            while (parser.eventType != XmlPullParser.START_TAG && parser.eventType != XmlPullParser.END_DOCUMENT) parser.next()
            var nodes = 0
            fun read(base: String, depth: Int): Node {
                if (depth > 48 || ++nodes > 200_000) throw CatalogException("The catalog is too complex.")
                val name = parser.name
                val namespace = parser.namespace.orEmpty()
                val attrs = HashMap<String, String>(parser.attributeCount)
                var xmlBase: String? = null
                for (i in 0 until parser.attributeCount) {
                    val attrName = parser.getAttributeName(i)
                    val attrValue = parser.getAttributeValue(i)
                    attrs[attrName] = attrValue
                    if (attrName == "base" && (parser.getAttributeNamespace(i) == XML_NAMESPACE || parser.getAttributePrefix(i) == "xml")) {
                        xmlBase = attrValue
                    }
                }
                val inherited = xmlBase?.let { resolve(base, it) } ?: base
                val children = ArrayList<Node>()
                val text = StringBuilder()
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    when (parser.eventType) {
                        XmlPullParser.START_TAG -> {
                            val child = read(inherited, depth + 1)
                            children += child
                            if (child.name in setOf("br", "p", "div")) text.append('\n')
                            text.append(child.text)
                            if (child.name in setOf("p", "div")) text.append('\n')
                        }
                        XmlPullParser.TEXT, XmlPullParser.CDSECT -> text.append(parser.text)
                        XmlPullParser.END_TAG -> return Node(name, namespace, attrs, children, text.toString(), inherited)
                    }
                }
                throw CatalogException("The catalog ended unexpectedly.")
            }
            if (parser.eventType != XmlPullParser.START_TAG) throw CatalogException("The catalog is empty.")
            return read(source, 0)
        } catch (e: CatalogException) { throw e }
        catch (e: Exception) { throw CatalogException("The server returned an unreadable OPDS catalog.", e) }
    }

    companion object {
        private const val XML_NAMESPACE = "http://www.w3.org/XML/1998/namespace"
        private val NUMERIC_ENTITY = Regex("&#(x?[0-9a-fA-F]+);")
        private val ISBN_PATTERN = Regex("^[0-9Xx-]{10,17}$")

        internal fun parseTimestamp(raw: String): Long {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return 0L
            runCatching { return Instant.parse(trimmed).toEpochMilli() }
            runCatching { return OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }
            runCatching {
                val datePart = trimmed.take(10)
                if (datePart.length == 10 && datePart[4] == '-' && datePart[7] == '-') {
                    return LocalDate.parse(datePart).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                }
            }
            return 0L
        }

        internal fun formatLabel(link: CatalogLink): String? {
            val mime = link.type.substringBefore(';').trim().lowercase()
            return when {
                mime in setOf("application/pdf", "application/x-pdf") -> "PDF"
                mime in setOf("application/epub+zip", "application/epub") -> "EPUB"
                mime in setOf("application/x-mobipocket-ebook", "application/vnd.amazon.ebook") -> "MOBI"
                mime == "application/vnd.amazon.mobi8-ebook" -> "AZW3"
                mime in setOf("application/vnd.comicbook+zip", "application/x-cbz") -> "CBZ"
                mime in setOf("application/vnd.comicbook-rar", "application/x-cbr") -> "CBR"
                mime == "image/vnd.djvu" -> "DJVU"
                mime == "application/x-fictionbook+xml" -> "FB2"
                link.title.isNotBlank() && link.title.length <= 8 -> link.title.uppercase()
                else -> null
            }
        }
        fun resolve(base: String, href: String): String? {
            if (href.isBlank()) return null
            // HttpUrl percent-encodes braces; keep URI templates intact until a query is supplied.
            val templates = Regex("\\{[^}]+\\}").findAll(href).map { it.value }.toList()
            var safe = href
            templates.forEachIndexed { i, value -> safe = safe.replace(value, "DANDELIONTEMPLATE${i}END") }
            var result = base.toHttpUrlOrNull()?.resolve(safe)?.toString() ?: return null
            templates.forEachIndexed { i, value -> result = result.replace("DANDELIONTEMPLATE${i}END", value) }
            return result
        }
        fun plainText(value: String): String = value.replace(Regex("(?i)<br\\s*/?>|</p>|</div>"), "\n")
            .replace(Regex("<[^>]*>"), "")
            .replace(NUMERIC_ENTITY) { match ->
                val raw = match.groupValues[1]
                val codePoint = if (raw.startsWith("x", true)) raw.substring(1).toIntOrNull(16) else raw.toIntOrNull(10)
                if (codePoint != null && Character.isValidCodePoint(codePoint) && codePoint > 0) String(Character.toChars(codePoint)) else match.value
            }
            .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")
            .replace("&mdash;", "—").replace("&ndash;", "–").replace("&hellip;", "…")
            .replace("&lsquo;", "‘").replace("&rsquo;", "’").replace("&ldquo;", "“").replace("&rdquo;", "”")
            .replace("&amp;", "&")
            .replace(Regex("[ \\t]+"), " ").replace(Regex("\\n[ \\t]*\\n+"), "\n\n").trim()
    }
}
