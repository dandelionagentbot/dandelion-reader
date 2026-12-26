package app.dandelion.reader.network

import app.dandelion.reader.BuildConfig
import app.dandelion.reader.data.ExtractedBookMetadata
import app.dandelion.reader.data.LocalBookMetadataExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

/**
 * Optional, privacy-preserving academic bibliographic enrichment shared across Android and Desktop.
 *
 * Strictly identifier-gated: queries ONLY when a public persistent scholarly identifier (arXiv ID
 * or DOI) was already extracted from the document. Never transmits arbitrary filenames, titles,
 * or private local document contents over the network.
 */
class AcademicMetadataLookup(
    private val client: OkHttpClient = defaultClient,
    private val arxivBaseUrl: String = DEFAULT_ARXIV_BASE_URL,
    private val crossrefBaseUrl: String = DEFAULT_CROSSREF_BASE_URL,
) {
    suspend fun enrich(
        local: ExtractedBookMetadata,
        fallbackFileName: String = "",
    ): ExtractedBookMetadata? = withContext(Dispatchers.IO) {
        if (!local.hasAcademicIdentifier) return@withContext null
        val remote = lookup(arxivId = local.arxivId, doi = local.doi) ?: return@withContext null
        LocalBookMetadataExtractor.mergeWithRemote(local, remote, fallbackFileName)
    }

    suspend fun lookup(
        arxivId: String? = null,
        doi: String? = null,
    ): ExtractedBookMetadata? = withContext(Dispatchers.IO) {
        val arxivMeta = arxivId?.takeIf { it.isNotBlank() }?.let { runCatching { lookupArxiv(it) }.getOrNull() }
        val effectiveDoi = doi?.takeIf { it.isNotBlank() } ?: arxivMeta?.doi
        val crossrefMeta = if (effectiveDoi != null && (arxivMeta == null || arxivMeta.publisher.equals("arXiv", ignoreCase = true))) {
            runCatching { lookupCrossref(effectiveDoi) }.getOrNull()
        } else null

        when {
            arxivMeta != null && crossrefMeta != null ->
                LocalBookMetadataExtractor.mergeWithRemote(arxivMeta, crossrefMeta)
            arxivMeta != null -> arxivMeta
            else -> crossrefMeta
        }
    }

    internal fun lookupArxiv(rawArxivId: String): ExtractedBookMetadata? {
        val cleanId = rawArxivId.trim().replace(Regex("v\\d+$", RegexOption.IGNORE_CASE), "")
        if (cleanId.isBlank()) return null
        val encoded = URLEncoder.encode(cleanId, "UTF-8")
        val url = "${arxivBaseUrl.trimEnd('/')}/api/query?id_list=$encoded"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent())
            .header("Accept", "application/atom+xml, application/xml")
            .build()
        val xml = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body ?: return null
            if (body.contentLength() > MAX_RESPONSE_BYTES) return null
            body.string()
        }
        return parseArxivAtom(xml, cleanId)
    }

    internal fun lookupCrossref(rawDoi: String): ExtractedBookMetadata? {
        val cleanDoi = LocalBookMetadataExtractor.normalizeDoi(rawDoi) ?: return null
        val encoded = URLEncoder.encode(cleanDoi, "UTF-8")
        val url = "${crossrefBaseUrl.trimEnd('/')}/works/$encoded"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent())
            .header("Accept", "application/json")
            .build()
        val json = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body ?: return null
            if (body.contentLength() > MAX_RESPONSE_BYTES) return null
            body.string()
        }
        return parseCrossrefJson(json, cleanDoi)
    }

    companion object {
        private const val DEFAULT_ARXIV_BASE_URL = "https://export.arxiv.org"
        private const val DEFAULT_CROSSREF_BASE_URL = "https://api.crossref.org"
        private const val MAX_RESPONSE_BYTES = 1_500_000L
        private val WHITESPACE_RE = Regex("\\s+")
        private val UNSAFE_XML_RE = Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE)

        private val defaultClient: OkHttpClient by lazy {
            val exec = java.util.concurrent.Executors.newCachedThreadPool { r ->
                Thread(r, "dandelion-academic-lookup").apply { isDaemon = true }
            }
            OkHttpClient.Builder()
                .dispatcher(okhttp3.Dispatcher(exec))
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .writeTimeout(4, TimeUnit.SECONDS)
                .callTimeout(6, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
        }

        private fun userAgent(): String = "DandelionReader/${BuildConfig.VERSION_NAME} (https://github.com/dandelionagentbot/dandelion-reader)"

        internal fun parseArxivAtom(xml: String, arxivId: String): ExtractedBookMetadata? {
            if (xml.isBlank() || UNSAFE_XML_RE.containsMatchIn(xml)) return null
            val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
            runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            parser.setInput(StringReader(xml))

            var inEntry = false
            var inAuthor = false
            var currentTag = ""
            val textBuf = StringBuilder()

            var title = ""
            var summary = ""
            var published = ""
            var journalRef = ""
            var doi: String? = null
            val authors = ArrayList<String>()
            val categories = ArrayList<String>()

            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name
                        if (name == "entry") {
                            inEntry = true
                        } else if (inEntry) {
                            if (name == "author") {
                                inAuthor = true
                            } else if (name == "category" || name == "primary_category") {
                                val term = parser.getAttributeValue(null, "term").orEmpty().trim()
                                if (term.isNotEmpty()) categories += term
                            }
                            currentTag = name
                            textBuf.setLength(0)
                        }
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        if (inEntry && currentTag.isNotEmpty()) {
                            textBuf.append(parser.text)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = parser.name
                        if (name == "entry" && inEntry) {
                            break
                        } else if (inEntry) {
                            val value = textBuf.toString().replace(WHITESPACE_RE, " ").trim()
                            when {
                                inAuthor && name == "name" && value.isNotEmpty() -> authors += value
                                name == "author" -> inAuthor = false
                                !inAuthor && name == "title" && title.isEmpty() -> title = value
                                !inAuthor && name == "summary" && summary.isEmpty() -> summary = value
                                !inAuthor && name == "published" && published.isEmpty() -> published = value
                                !inAuthor && name == "journal_ref" && journalRef.isEmpty() -> journalRef = value
                                !inAuthor && name == "doi" && doi == null -> doi = LocalBookMetadataExtractor.normalizeDoi(value)
                            }
                            currentTag = ""
                            textBuf.setLength(0)
                        }
                    }
                }
                event = parser.next()
            }

            if (title.isBlank() || title.equals("Error", ignoreCase = true)) return null
            val mappedTags = LocalBookMetadataExtractor.cleanTags(
                categories.mapNotNull { LocalBookMetadataExtractor.mapArxivCategory(it) },
            )
            val venue = journalRef.takeIf { it.isNotBlank() }?.let { ref ->
                LocalBookMetadataExtractor.extractVenueFromText(ref)
                    ?: LocalBookMetadataExtractor.cleanPublisher(ref.substringBefore(',').substringBefore(';'))
            } ?: "arXiv"
            return ExtractedBookMetadata(
                title = title,
                authors = LocalBookMetadataExtractor.cleanAuthorList(authors),
                description = LocalBookMetadataExtractor.cleanDescription(summary).orEmpty(),
                tags = mappedTags,
                publisher = venue,
                language = "en",
                publishedAt = LocalBookMetadataExtractor.parseFlexibleDate(published),
                doi = doi,
                arxivId = arxivId,
            )
        }

        internal fun parseCrossrefJson(rawJson: String, doi: String): ExtractedBookMetadata? {
            if (rawJson.isBlank()) return null
            val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
            val msg = root.optJSONObject("message") ?: return null

            val title = msg.optJSONArray("title")
                ?.let { arr -> (0 until arr.length()).firstNotNullOfOrNull { i -> arr.optString(i).trim().takeIf { it.isNotEmpty() } } }
                ?.let(OpdsParser::plainText)
                ?.replace(WHITESPACE_RE, " ")
                ?.trim()
                .orEmpty()
            if (title.isBlank()) return null

            val rawAuthors = ArrayList<String>()
            msg.optJSONArray("author")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val given = obj.optString("given").trim()
                    val family = obj.optString("family").trim()
                    val literal = obj.optString("name").trim()
                    val combined = when {
                        given.isNotEmpty() && family.isNotEmpty() -> "$given $family"
                        family.isNotEmpty() -> family
                        literal.isNotEmpty() -> literal
                        else -> ""
                    }
                    if (combined.isNotEmpty()) rawAuthors += combined
                }
            }

            val rawAbstract = msg.optString("abstract").trim()
                .replace(Regex("""(?is)<jats:title\b[^>]*>.*?</jats:title>"""), "")
            val description = LocalBookMetadataExtractor.cleanDescription(rawAbstract).orEmpty()

            val containerTitle = msg.optJSONArray("container-title")
                ?.let { arr -> (0 until arr.length()).firstNotNullOfOrNull { i -> arr.optString(i).trim().takeIf { it.isNotEmpty() } } }
            val rawPublisher = msg.optString("publisher").trim()
            val publisher = LocalBookMetadataExtractor.cleanPublisher(containerTitle)
                ?: LocalBookMetadataExtractor.cleanPublisher(rawPublisher)
                ?: ""

            val subjects = ArrayList<String>()
            msg.optJSONArray("subject")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { subjects += it }
                }
            }

            val isbn = msg.optJSONArray("ISBN")?.let { arr ->
                (0 until arr.length()).firstNotNullOfOrNull { i ->
                    LocalBookMetadataExtractor.normalizeIsbn(arr.optString(i))
                }
            }.orEmpty()

            val language = LocalBookMetadataExtractor.normalizeLanguage(msg.optString("language"))

            val publishedAt = parseCrossrefDate(msg.optJSONObject("published-print"))
                .takeIf { it > 0L }
                ?: parseCrossrefDate(msg.optJSONObject("published-online"))
                    .takeIf { it > 0L }
                ?: parseCrossrefDate(msg.optJSONObject("published"))
                    .takeIf { it > 0L }
                ?: parseCrossrefDate(msg.optJSONObject("issued"))

            return ExtractedBookMetadata(
                title = title,
                authors = LocalBookMetadataExtractor.cleanAuthorList(rawAuthors),
                description = description,
                tags = LocalBookMetadataExtractor.cleanTags(subjects),
                publisher = publisher,
                language = language,
                isbn = isbn,
                publishedAt = publishedAt,
                doi = doi,
            )
        }

        private fun parseCrossrefDate(dateObj: JSONObject?): Long {
            val parts = dateObj?.optJSONArray("date-parts")?.optJSONArray(0) ?: return 0L
            val year = parts.optInt(0, 0)
            if (year !in 1900..2099) return 0L
            val month = parts.optInt(1, 1).coerceIn(1, 12)
            val day = parts.optInt(2, 1).coerceIn(1, 28)
            return runCatching { LocalDate.of(year, month, day).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
                .getOrDefault(0L)
        }
    }
}
