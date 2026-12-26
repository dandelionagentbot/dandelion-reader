package app.dandelion.reader.data

import app.dandelion.reader.network.OpdsParser
import java.time.LocalDate
import java.time.Year
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Rich bibliographic metadata extracted from a local PDF or EPUB (and optionally enriched via
 * public academic registries when an explicit arXiv ID or DOI is present) so local files and
 * papers look and behave like native Calibre library entries.
 */
data class ExtractedBookMetadata(
    val title: String,
    val authors: List<String> = emptyList(),
    val description: String = "",
    val tags: List<String> = emptyList(),
    val series: String = "",
    val publisher: String = "",
    val language: String = "",
    val isbn: String = "",
    val publishedAt: Long = 0L,
    val doi: String? = null,
    val arxivId: String? = null,
    val arxivIdFromFileNameOnly: Boolean = false,
) {
    val hasAcademicIdentifier: Boolean get() = !arxivId.isNullOrBlank() || !doi.isNullOrBlank()
}

data class PdfMetadataInput(
    val xmpXml: String? = null,
    val infoTitle: String? = null,
    val infoAuthor: String? = null,
    val infoSubject: String? = null,
    val infoKeywords: String? = null,
    val infoCreator: String? = null,
    val infoProducer: String? = null,
    val infoCreationDateMs: Long = 0L,
    val catalogLanguage: String? = null,
    val firstPageSpans: List<TitleTextSpan> = emptyList(),
    val secondPageSpans: List<TitleTextSpan> = emptyList(),
    val page1PlainText: String = "",
    val page2PlainText: String = "",
    val fallbackFileName: String = "",
)

/**
 * Shared pure-Kotlin local bibliographic extractor used across Android and Desktop:
 * - Reads XMP XML (`dc:*`, `pdf:*`, `prism:*`, `pdfx:*`, `xmp:*`, `calibre:*`), PDF Info dictionary,
 *   and PDF Catalog `/Lang`.
 * - Performs layout-aware first-page extraction for academic papers & monographs:
 *   title block, multi-column & superscript-aware author block, column-aware abstract,
 *   keywords / index terms, conference / journal venue, arXiv ID / category / date, DOI, and ISBN.
 * - Normalizes and cleans EPUB OPF metadata (title, authors, series, tags, publisher, language,
 *   ISBN, publication date, description) into full Calibre parity.
 */
object LocalBookMetadataExtractor {
    private val WHITESPACE_RE = Regex("\\s+")
    private val XML_TAG_RE = Regex("<[^>]+>")
    private val RDF_LI_RE = Regex(
        "<(?:[A-Za-z0-9_-]+:)?li\\b([^>]*)>(.*?)</(?:[A-Za-z0-9_-]+:)?li>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    // Academic & bibliographic identifiers
    private val ARXIV_STAMP_RE = Regex(
        """arXiv\s*:\s*(\d{4}\.\d{4,5}(?:v\d+)?|[a-z-]+(?:\.[A-Za-z-]+)?/\d{7}(?:v\d+)?)(?:\s*\[([A-Za-z0-9._-]+)])?(?:\s+(\d{1,2}\s+[A-Za-z]{3,9}\s+\d{4}))?""",
        RegexOption.IGNORE_CASE,
    )
    private val ARXIV_FILENAME_RE = Regex("""^((?:0[7-9]|[1-3]\d)(?:0[1-9]|1[0-2])\.\d{4,5})(?:v\d+)?(?:\.pdf)?$""", RegexOption.IGNORE_CASE)
    private val DOI_RE = Regex(
        """(?i)(?:doi\s*:?\s*|https?://(?:dx\.)?doi\.org/)(10\.\d{4,9}/[^\s"<>\]\)]+)""",
    )
    private val BARE_DOI_RE = Regex("""^(10\.\d{4,9}/[^\s"<>\]\)]+)$""")
    private val ISBN_LABELED_RE = Regex("""(?i)\bISBN(?:-1[03])?\s*:?\s*([0-9][0-9\- ]{8,16}[0-9Xx])\b""")
    private val EMAIL_RE = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val URL_HINT_RE = Regex("""(?i)(https?://|www\.|github\.com|gitlab\.com|orcid\.org|arxiv\.org|doi\.org)""")
    private val SUPERSCRIPT_ONLY_RE = Regex("""^[0-9*†‡§¶◊✉,;\-\s()\[\]a-f]+$""")
    private val TRAILING_AUTHOR_MARKERS_RE = Regex("""[\s*†‡§¶◊✉¹²³⁴⁵⁶⁷⁸⁹⁰]+$""")
    private val TRAILING_AUTHOR_DIGITS_RE = Regex("""(?<=[A-Za-z\p{L}.])(?:\d+(?:[,;\-]\d+)*|[¹²³⁴⁵⁶⁷⁸⁹⁰]+)(?:[*†‡§¶◊✉]+)?$""")
    private val TRAILING_IEEE_TITLE_RE = Regex(
        """(?i),?\s*(?:(?:Life\s+)?Fellow|(?:Senior|Graduate\s+Student|Student|Associate)\s+Member|Member)\s*,?\s*(?:IEEE|ACM|SPIE|OSA|AAAI)\b.*$""",
    )
    private val HONORIFIC_PREFIX_RE = Regex("""(?i)^(?:by|authors?|written\s+by|edited\s+by)\s*[:\-]?\s+""")
    private val TITLE_PREFIX_RE = Regex("""(?i)^(?:Prof\.?|Dr\.?|Sir)\s+""")
    private val DEGREE_SUFFIX_RE = Regex("""(?i),?\s*(?:Ph\.?D\.?|M\.?D\.?|Sc\.?D\.?|D\.?Phil\.?|M\.?Sc\.?|B\.?Sc\.?|Jr\.?|Sr\.?|III|II|IV)\.?$""")
    private val PAREN_NOTE_RE = Regex("""\s*\([^)]{1,48}\)\s*""")
    private val SINGLE_HANDLE_RE = Regex("""^[a-z0-9_.\-]{2,24}$""")
    private val HAS_DIGIT_RE = Regex("""\d""")
    private val CJK_NAME_RE = Regex("""^[\u4E00-\u9FFF\u3400-\u4DBF]{2,4}$""")

    private val JUNK_AUTHORS = setOf(
        "unknown", "author", "authors", "anonymous", "admin", "administrator", "user", "owner",
        "default", "none", "n/a", "na", "null", "latex", "tex", "pdftex", "pdflatex", "xelatex",
        "lualatex", "pandoc", "overleaf", "microsoft", "microsoft office user", "microsoft word",
        "word", "adobe", "acrobat", "calibre", "scanner", "camscanner", "hp", "dell", "lenovo",
        "apple", "mac", "macbook", "windows", "ubuntu", "linux", "root", "pc", "desktop", "laptop",
        "student", "professor", "guest", "test", "draft", "arxiv", "ieee", "acm", "springer",
        "elsevier", "wiley", "nature", "science", "mdpi", "frontiers", "plos", "aaai", "iclr",
        "neurips", "icml", "cvpr", "acl", "emnlp", "openreview", "r markdown", "quarto", "typst",
    )

    private val JUNK_PUBLISHERS = setOf(
        "unknown", "none", "n/a", "null", "adobe", "microsoft", "latex", "pdftex", "pdflatex",
        "xelatex", "lualatex", "overleaf", "pandoc", "libreoffice", "openoffice", "calibre",
        "camscanner", "skia", "cairo", "ghostscript", "quartz", "mac os x", "windows", "dvips",
    )

    private val JUNK_TAGS = setOf(
        "none", "n/a", "null", "untitled", "document", "paper", "article", "pdf", "epub", "book",
        "latex", "tex", "pdftex", "overleaf", "microsoft word", "draft", "preprint", "keywords",
        "index terms", "abstract", "introduction",
    )

    private val AFFILIATION_KEYWORDS = listOf(
        "university", "universität", "universidad", "université", "università", "universidade",
        "institute", "institut", "instituto", "department", "dept.", "dept ", "school of",
        "faculty of", "college of", "laboratory", "laboratories", "research lab", "ai lab",
        "center for", "centre for", "research center", "research centre", "hospital", "clinic",
        "medical center", "academy of", "foundation", "corporation", "corp.", "inc.", "ltd.",
        "gmbh", "llc", "google", "deepmind", "openai", "anthropic", "meta ai", "meta platforms",
        "microsoft", "amazon", "apple inc", "nvidia", "ibm research", "intel labs", "adobe research",
        "facebook", "baidu", "tencent", "alibaba", "huawei", "bytedance", "qualcomm", "samsung",
        "tsinghua", "peking", "stanford", "berkeley", "carnegie mellon", "johns hopkins",
        "cornell", "princeton", "harvard", "yale", "columbia", "chicago", "toronto", "waterloo",
        "mcgill", "montreal", "mila", "allen institute", "hugging face", "eth zurich", "eth zürich",
        "epfl", "inria", "cnrs", "max planck", "cern", "nasa", "riken", "kaist", "sorbonne",
        "oxford", "cambridge", "imperial college", "caltech", "mit csail", "mit ", "cmu ",
        "equal contribution", "corresponding author", "correspondence", "work done",
        "present address", "shared first", "co-first", "contributed equally",
        "published as", "published in", "accepted at", "accepted to", "accepted for",
        "submitted to", "under review", "preprint", "proceedings of", "conference on",
        "international conference", "symposium on", "workshop on", "journal of",
        "transactions on", "copyright", "all rights reserved", "creative commons", "license",
        "available online", "contents lists", "received ", "revised ", "accepted ",
        "technical report", "working paper", "abstract", "introduction", "keywords", "index terms",
        "united states", "united kingdom", "california", "massachusetts", "new york", "pennsylvania",
        "switzerland", "germany", "france", "china", "japan", "singapore", "canada", "australia",
        "palo alto", "mountain view", "san francisco", "seattle", "boston", "london", "paris",
        "beijing", "shanghai", "tokyo", "zurich", "zürich", "munich", "berlin", "usa", "u.s.a.",
        "google brain", "google research", "brain team", "research group", "science", "engineering",
        "computer science", "electrical engineering", "mathematics", "physics", "biology",
        "medicine", "economics", "statistics", "informatics", "robotics", "data science",
        "artificial intelligence", "machine learning", "nlp", "vision",
    )

    private val NON_NAME_WORDS = setOf(
        "the", "this", "that", "these", "those", "with", "from", "for", "into", "using", "based",
        "toward", "towards", "via", "over", "under", "through", "between", "among", "about",
        "without", "within", "beyond", "across", "during", "after", "before", "study", "analysis",
        "model", "models", "learning", "neural", "network", "networks", "system", "systems",
        "method", "methods", "approach", "framework", "algorithm", "algorithms", "paper", "article",
        "review", "survey", "report", "guide", "edition", "chapter", "section", "figure", "table",
        "theorem", "proof", "data", "deep", "large", "language", "vision", "image", "images",
        "text", "reading", "scientific", "adaptive", "quantum", "theory", "design", "introduction",
        "abstract", "conclusion", "evaluation", "benchmark", "dataset", "performance",
        "optimization", "generation", "classification", "detection", "segmentation", "transformer",
        "transformers", "attention", "diffusion", "reinforcement", "representation", "architecture",
        "inference", "training", "scaling", "efficient", "robust", "multimodal", "foundation",
        "research", "institute", "university", "department", "laboratory", "school", "college",
        "center", "centre", "group", "team", "division", "faculty", "company", "technologies",
        "solutions", "project", "program", "january", "february", "march", "april", "may", "june",
        "july", "august", "september", "october", "november", "december", "spring", "summer",
        "autumn", "winter", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday",
        "sunday", "vol", "volume", "issue", "page", "pages", "part", "notes", "handbook", "manual",
        "version", "draft", "final", "revised", "updated", "submitted", "published", "accepted",
        "conference", "journal", "proceedings", "workshop", "symposium", "transactions",
        "preprint", "manuscript", "supplement", "supplementary", "appendix", "acknowledgments",
        "references", "bibliography", "contents", "index", "copyright", "license", "open", "access",
        "full", "free", "online", "digital", "electronic", "print", "press", "media", "books",
        "editions", "publishing", "publisher", "series", "monograph", "monographs", "essays",
    )

    private val NAME_PARTICLES = setOf(
        "de", "del", "della", "da", "di", "du", "des", "la", "le", "les", "van", "von", "der",
        "den", "ter", "ten", "ben", "bin", "ibn", "al", "el", "dos", "das", "do", "y", "e",
        "mac", "mc", "st", "st.", "san", "santa",
    )

    private val MONTH_MAP = mapOf(
        "jan" to 1, "january" to 1,
        "feb" to 2, "february" to 2,
        "mar" to 3, "march" to 3,
        "apr" to 4, "april" to 4,
        "may" to 5,
        "jun" to 6, "june" to 6,
        "jul" to 7, "july" to 7,
        "aug" to 8, "august" to 8,
        "sep" to 9, "sept" to 9, "september" to 9,
        "oct" to 10, "october" to 10,
        "nov" to 11, "november" to 11,
        "dec" to 12, "december" to 12,
    )

    private val KNOWN_CONFERENCE_RE = Regex(
        """\b(ICLR|NeurIPS|NIPS|ICML|CVPR|ICCV|ECCV|ACL|EMNLP|NAACL|COLING|AAAI|IJCAI|KDD|SIGGRAPH|CHI|UIST|CSCW|OSDI|SOSP|NSDI|SIGCOMM|PLDI|POPL|OOPSLA|ICSE|FSE|ASE|CCS|NDSS|USENIX\s+Security|USENIX\s+ATC|VLDB|SIGMOD|PODS|WWW|WSDM|RecSys|AISTATS|UAI|COLT|CoRL|ICRA|IROS|RSS|MICCAI|ISMB|RECOMB|STOC|FOCS|SODA|CRYPTO|EUROCRYPT|CAV|ISCA|MICRO|HPCA|ASPLOS)\s*['’]?(\d{2,4})\b""",
    )

    private val VENUE_LINE_RE = Regex(
        """(?i)(?:published\s+as\s+(?:a\s+)?(?:conference|workshop|journal)\s+paper\s+at|accepted\s+(?:at|to|for|by)|to\s+appear\s+in|appeared\s+in|in\s+proceedings\s+of(?:\s+the)?|proceedings\s+of(?:\s+the)?)\s+([^\n.;]{4,90})""",
    )

    private val JOURNAL_HEADER_RE = Regex(
        """(?i)\b((?:IEEE|ACM)\s+Transactions\s+on\s+[A-Za-z0-9 &,\-]{4,64}|Journal\s+of\s+[A-Za-z0-9 &,\-]{4,64}|Nature\s+(?:Machine\s+Intelligence|Communications|Methods|Biotechnology|Medicine|Physics|Neuroscience|Computational\s+Science|Electronics|Materials|Energy|Climate\s+Change)|Nature|Science\s+Advances|Science\s+Robotics|Science|PNAS|PLOS\s+ONE|Cell|The\s+Lancet|NEJM)\b""",
    )

    private val ARXIV_CATEGORY_NAMES = mapOf(
        "cs.AI" to "Artificial Intelligence",
        "cs.AR" to "Hardware Architecture",
        "cs.CC" to "Computational Complexity",
        "cs.CE" to "Computational Engineering",
        "cs.CG" to "Computational Geometry",
        "cs.CL" to "Computation & Language",
        "cs.CR" to "Cryptography & Security",
        "cs.CV" to "Computer Vision",
        "cs.CY" to "Computers & Society",
        "cs.DB" to "Databases",
        "cs.DC" to "Distributed Computing",
        "cs.DL" to "Digital Libraries",
        "cs.DM" to "Discrete Mathematics",
        "cs.DS" to "Algorithms & Data Structures",
        "cs.ET" to "Emerging Technologies",
        "cs.FL" to "Formal Languages",
        "cs.GL" to "General Literature",
        "cs.GR" to "Computer Graphics",
        "cs.GT" to "Game Theory",
        "cs.HC" to "Human-Computer Interaction",
        "cs.IR" to "Information Retrieval",
        "cs.IT" to "Information Theory",
        "cs.LG" to "Machine Learning",
        "cs.LO" to "Logic in Computer Science",
        "cs.MA" to "Multiagent Systems",
        "cs.MM" to "Multimedia",
        "cs.MS" to "Mathematical Software",
        "cs.NA" to "Numerical Analysis",
        "cs.NE" to "Neural & Evolutionary Computing",
        "cs.NI" to "Networking",
        "cs.OH" to "Computer Science",
        "cs.OS" to "Operating Systems",
        "cs.PF" to "Performance",
        "cs.PL" to "Programming Languages",
        "cs.RO" to "Robotics",
        "cs.SC" to "Symbolic Computation",
        "cs.SD" to "Sound",
        "cs.SE" to "Software Engineering",
        "cs.SI" to "Social & Information Networks",
        "cs.SY" to "Systems & Control",
        "eess.AS" to "Audio & Speech Processing",
        "eess.IV" to "Image & Video Processing",
        "eess.SP" to "Signal Processing",
        "eess.SY" to "Systems & Control",
        "stat.ML" to "Machine Learning",
        "stat.ME" to "Statistics",
        "stat.TH" to "Statistics Theory",
        "stat.AP" to "Applied Statistics",
        "quant-ph" to "Quantum Physics",
        "gr-qc" to "General Relativity",
        "hep-th" to "High Energy Physics",
        "hep-ph" to "High Energy Physics",
        "hep-ex" to "High Energy Physics",
        "hep-lat" to "High Energy Physics",
        "nucl-th" to "Nuclear Physics",
        "nucl-ex" to "Nuclear Physics",
        "math-ph" to "Mathematical Physics",
    )

    private val ARXIV_PREFIX_NAMES = mapOf(
        "astro-ph" to "Astrophysics",
        "cond-mat" to "Condensed Matter",
        "math" to "Mathematics",
        "physics" to "Physics",
        "q-bio" to "Quantitative Biology",
        "q-fin" to "Quantitative Finance",
        "econ" to "Economics",
        "stat" to "Statistics",
        "nlin" to "Nonlinear Sciences",
    )

    fun mapArxivCategory(code: String): String? {
        val trimmed = code.trim()
        if (trimmed.isBlank()) return null
        ARXIV_CATEGORY_NAMES[trimmed]?.let { return it }
        ARXIV_CATEGORY_NAMES.entries.firstOrNull { it.key.equals(trimmed, ignoreCase = true) }?.let { return it.value }
        val prefix = trimmed.substringBefore('.').lowercase(Locale.ROOT)
        ARXIV_PREFIX_NAMES[prefix]?.let { return it }
        return trimmed.takeIf { it.length in 2..20 && it.any { ch -> ch.isLetter() } }
    }

    fun buildSearchText(
        title: String,
        authors: List<String>,
        tags: List<String> = emptyList(),
        series: String = "",
        publisher: String = "",
        isbn: String = "",
        language: String = "",
        description: String = "",
        includeLocalToken: Boolean = true,
    ): String {
        val parts = ArrayList<String>(10)
        parts += title
        if (authors.isNotEmpty()) parts += authors.joinToString(" ")
        if (tags.isNotEmpty()) parts += tags.joinToString(" ")
        if (series.isNotBlank()) parts += series
        if (publisher.isNotBlank()) parts += publisher
        if (isbn.isNotBlank()) parts += isbn
        if (language.isNotBlank()) parts += language
        if (description.isNotBlank()) parts += description.take(2_000)
        if (includeLocalToken) parts += "local"
        return normalizeSearch(parts.joinToString(" "))
    }

    fun resolvePdfMetadata(input: PdfMetadataInput): ExtractedBookMetadata {
        val xmp = input.xmpXml
        val rawXmpTitle = LocalTitleExtractor.extractXmpTitle(xmp)
        val rawInfoTitle = input.infoTitle?.let(LocalTitleExtractor::repairPdfMojibake)
        val cleanXmpTitle = LocalTitleExtractor.cleanMetadataTitle(rawXmpTitle)
        val cleanInfoTitle = LocalTitleExtractor.cleanMetadataTitle(rawInfoTitle)
        val metaTitle = LocalTitleExtractor.chooseBetterMetadataTitle(cleanXmpTitle, cleanInfoTitle)

        val p1TitleBlock = LocalTitleExtractor.extractTitleBlockFromFirstPage(input.firstPageSpans)
        val p2TitleBlock = if (p1TitleBlock == null && input.firstPageSpans.sumOf { it.text.length } < 80) {
            LocalTitleExtractor.extractTitleBlockFromFirstPage(input.secondPageSpans)
        } else null
        val activeTitleBlock = p1TitleBlock ?: p2TitleBlock

        val resolvedTitle = metaTitle
            ?: activeTitleBlock?.title
            ?: LocalTitleExtractor.cleanFileNameFallback(input.fallbackFileName)

        // Collect combined plain text (column-aware when spans exist, plus raw plain text & rotated stamps).
        val rotatedText = (input.firstPageSpans + input.secondPageSpans)
            .filter { it.isRotated }
            .joinToString(" ") { LocalTitleExtractor.repairPdfMojibake(it.text) }
        val p1ColumnText = buildColumnAwareText(input.firstPageSpans)
        val p2ColumnText = buildColumnAwareText(input.secondPageSpans)
        val frontText = listOf(rotatedText, p1ColumnText, input.page1PlainText, p2ColumnText, input.page2PlainText)
            .filter { it.isNotBlank() }
            .joinToString("\n")

        // 1. Identifiers: arXiv ID, DOI, ISBN
        val arxivMatch = ARXIV_STAMP_RE.find(frontText)
        val arxivFromStamp = arxivMatch?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
        val arxivFromFile = ARXIV_FILENAME_RE.matchEntire(
            input.fallbackFileName.substringAfterLast('/').substringAfterLast('\\').trim(),
        )?.groupValues?.get(1)
        val arxivId = (arxivFromStamp ?: arxivFromFile)
            ?.replace(Regex("v\\d+$", RegexOption.IGNORE_CASE), "")
        val arxivIdFromFileNameOnly = arxivFromStamp == null && arxivFromFile != null
        val arxivCategory = arxivMatch?.groupValues?.getOrNull(2)?.takeIf { it.isNotBlank() }
        val arxivDateStr = arxivMatch?.groupValues?.getOrNull(3)?.takeIf { it.isNotBlank() }

        val doi = extractDoi(xmp, frontText)
        val isbn = extractIsbn(xmp, frontText)

        // 2. Authors: XMP dc:creator -> PDF Info Author -> First-page visual author block
        val xmpCreators = extractXmpList(xmp, "creator")
        val metaAuthors = cleanAuthorList(
            if (xmpCreators.isNotEmpty()) xmpCreators
            else listOfNotNull(input.infoAuthor?.let(LocalTitleExtractor::repairPdfMojibake)),
        )
        val pageAuthors = if (metaAuthors.isEmpty()) {
            val spansToUse = if (p1TitleBlock != null || input.firstPageSpans.isNotEmpty()) {
                input.firstPageSpans
            } else {
                input.secondPageSpans
            }
            extractAuthorsFromPageSpans(spansToUse, resolvedTitle, activeTitleBlock)
                .ifEmpty {
                    if (input.secondPageSpans.isNotEmpty() && spansToUse !== input.secondPageSpans) {
                        extractAuthorsFromPageSpans(input.secondPageSpans, resolvedTitle, p2TitleBlock)
                    } else emptyList()
                }
        } else emptyList()
        val authors = metaAuthors.ifEmpty { pageAuthors }

        // 3. Abstract / Description
        val abstractText = extractAbstract(p1ColumnText.ifBlank { input.page1PlainText })
            ?: extractAbstract(p2ColumnText.ifBlank { input.page2PlainText })
        val xmpDesc = cleanDescription(extractXmpSingle(xmp, "description"))
        val infoSubjectDesc = cleanDescription(input.infoSubject?.let(LocalTitleExtractor::repairPdfMojibake))
        val description = abstractText ?: xmpDesc ?: infoSubjectDesc ?: ""

        // 4. Tags / Keywords
        val rawTagSources = ArrayList<String>()
        rawTagSources += extractXmpList(xmp, "subject")
        extractXmpSingle(xmp, "Keywords")?.let { rawTagSources += splitKeywords(it) }
        input.infoKeywords?.let(LocalTitleExtractor::repairPdfMojibake)?.let { rawTagSources += splitKeywords(it) }
        extractKeywordsFromText(p1ColumnText.ifBlank { input.page1PlainText }).let { rawTagSources += it }
        extractKeywordsFromText(p2ColumnText.ifBlank { input.page2PlainText }).let { rawTagSources += it }
        // If Info Subject was short keyword-style and not used as description, harvest it too.
        if (infoSubjectDesc == null && !input.infoSubject.isNullOrBlank()) {
            val subj = LocalTitleExtractor.repairPdfMojibake(input.infoSubject).trim()
            if (subj.length in 3..120 && !DOI_RE.containsMatchIn(subj) && !ARXIV_STAMP_RE.containsMatchIn(subj)) {
                rawTagSources += splitKeywords(subj)
            }
        }
        arxivCategory?.let(::mapArxivCategory)?.let { rawTagSources += it }
        val tags = cleanTags(rawTagSources)

        // 5. Publisher / Venue & Series
        val xmpPublicationName = cleanPublisher(extractXmpSingle(xmp, "publicationName"))
        val xmpPublisher = cleanPublisher(extractXmpSingle(xmp, "publisher"))
        val pageVenue = extractVenueFromText(frontText)
        val publisher = xmpPublicationName
            ?: pageVenue
            ?: xmpPublisher
            ?: if (arxivId != null) "arXiv" else ""

        val xmpSeries = formatSeries(
            name = extractXmpSingle(xmp, "series") ?: extractXmpSingle(xmp, "seriesTitle"),
            index = extractXmpSingle(xmp, "series_index"),
        )

        // 6. Language
        val language = normalizeLanguage(
            input.catalogLanguage ?: extractXmpSingle(xmp, "language"),
        )

        // 7. Publication Date
        val publishedAt = resolvePublishedAt(
            xmpDates = listOfNotNull(
                extractXmpSingle(xmp, "publicationDate"),
                extractXmpSingle(xmp, "coverDate"),
                extractXmpSingle(xmp, "date"),
                extractXmpSingle(xmp, "CreateDate"),
            ),
            arxivDate = arxivDateStr,
            venueText = publisher.ifBlank { frontText.take(600) },
            infoCreationDateMs = input.infoCreationDateMs,
        )

        return ExtractedBookMetadata(
            title = resolvedTitle,
            authors = authors,
            description = description,
            tags = tags,
            series = xmpSeries,
            publisher = publisher,
            language = language,
            isbn = isbn,
            publishedAt = publishedAt,
            doi = doi,
            arxivId = arxivId,
            arxivIdFromFileNameOnly = arxivIdFromFileNameOnly,
        )
    }

    fun resolveEpubMetadata(
        opfTitle: String?,
        opfAuthors: List<String>,
        opfDescription: String?,
        opfSubjects: List<String>,
        opfSeries: String?,
        opfSeriesIndex: String?,
        opfPublisher: String?,
        opfLanguage: String?,
        opfIsbn: String?,
        opfDate: String?,
        fallbackFileName: String,
    ): ExtractedBookMetadata {
        val title = LocalTitleExtractor.resolveEpubTitle(opfTitle, fallbackFileName)
        val authors = cleanAuthorList(opfAuthors)
        val desc = opfDescription?.let(OpdsParser::plainText)?.trim().orEmpty()
        val tags = cleanTags(opfSubjects.flatMap(::splitKeywords))
        val series = formatSeries(opfSeries, opfSeriesIndex)
        val publisher = cleanPublisher(opfPublisher).orEmpty()
        val language = normalizeLanguage(opfLanguage)
        val isbn = normalizeIsbn(opfIsbn).orEmpty()
        val publishedAt = parseFlexibleDate(opfDate)
        return ExtractedBookMetadata(
            title = title,
            authors = authors,
            description = desc,
            tags = tags,
            series = series,
            publisher = publisher,
            language = language,
            isbn = isbn,
            publishedAt = publishedAt,
        )
    }

    /**
     * Merges authoritative online bibliographic metadata (arXiv / Crossref) with locally extracted
     * metadata, preferring canonical titles/authors/abstracts/venues without discarding valid local fields.
     */
    fun mergeWithRemote(
        local: ExtractedBookMetadata,
        remote: ExtractedBookMetadata,
        fallbackFileName: String = "",
    ): ExtractedBookMetadata {
        val cleanRemoteTitle = LocalTitleExtractor.cleanMetadataTitle(remote.title)
        val localLooksWeakTitle = fallbackFileName.isNotBlank() &&
            local.title.equals(LocalTitleExtractor.cleanFileNameFallback(fallbackFileName), ignoreCase = true)

        // When an arXiv ID was guessed solely from the filename (no explicit arXiv: stamp in the PDF),
        // guard against filename collisions by requiring title overlap unless local fell back to filename.
        if (local.arxivIdFromFileNameOnly && local.doi.isNullOrBlank() && !localLooksWeakTitle && cleanRemoteTitle != null) {
            if (!titlesShareSubstantialOverlap(local.title, cleanRemoteTitle)) {
                return local
            }
        }

        val mergedTitle = when {
            cleanRemoteTitle == null -> local.title
            localLooksWeakTitle -> cleanRemoteTitle
            cleanRemoteTitle.length >= 6 -> cleanRemoteTitle
            else -> local.title
        }

        val mergedAuthors = when {
            remote.authors.isNotEmpty() -> remote.authors
            else -> local.authors
        }

        val mergedDescription = when {
            remote.description.length > local.description.length + 20 -> remote.description
            local.description.isNotBlank() -> local.description
            else -> remote.description
        }

        val mergedTags = cleanTags(local.tags + remote.tags)

        val mergedPublisher = when {
            remote.publisher.isNotBlank() && (!remote.publisher.equals("arXiv", ignoreCase = true) || local.publisher.isBlank()) -> remote.publisher
            local.publisher.isNotBlank() -> local.publisher
            else -> remote.publisher
        }

        val mergedSeries = local.series.ifBlank { remote.series }
        val mergedLanguage = local.language.ifBlank { remote.language }
        val mergedIsbn = local.isbn.ifBlank { remote.isbn }
        val mergedPublishedAt = remote.publishedAt.takeIf { it > 0L } ?: local.publishedAt

        return ExtractedBookMetadata(
            title = mergedTitle,
            authors = mergedAuthors,
            description = mergedDescription,
            tags = mergedTags,
            series = mergedSeries,
            publisher = mergedPublisher,
            language = mergedLanguage,
            isbn = mergedIsbn,
            publishedAt = mergedPublishedAt,
            doi = remote.doi ?: local.doi,
            arxivId = local.arxivId ?: remote.arxivId,
            arxivIdFromFileNameOnly = local.arxivIdFromFileNameOnly,
        )
    }

    internal fun titlesShareSubstantialOverlap(localTitle: String, remoteTitle: String): Boolean {
        val stopWords = setOf("the", "and", "for", "with", "from", "into", "using", "based", "via", "towards", "toward")
        fun sigWords(s: String): Set<String> = normalizeSearch(s)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in stopWords }
            .toSet()
        val a = sigWords(localTitle)
        val b = sigWords(remoteTitle)
        if (a.isEmpty() || b.isEmpty()) return true
        val shared = a.intersect(b).size
        val denom = min(a.size, b.size).coerceAtLeast(1)
        return shared.toFloat() / denom.toFloat() >= 0.35f
    }

    // -------------------------------------------------------------------------
    // XMP XML Helpers
    // -------------------------------------------------------------------------

    internal fun extractXmpSingle(xmpXml: String?, localName: String): String? {
        if (xmpXml.isNullOrBlank()) return null
        val list = extractXmpList(xmpXml, localName)
        if (list.isNotEmpty()) return list.first()
        val attrRe = Regex("""\b(?:[A-Za-z0-9_-]+:)?${Regex.escape(localName)}\s*=\s*"([^"]+)"""")
        val attrMatch = attrRe.find(xmpXml)?.groupValues?.getOrNull(1) ?: return null
        val decoded = LocalTitleExtractor.repairPdfMojibake(LocalTitleExtractor.unescapeXmlEntities(attrMatch))
            .replace(WHITESPACE_RE, " ").trim()
        return decoded.takeIf { it.isNotEmpty() }
    }

    internal fun extractXmpList(xmpXml: String?, localName: String): List<String> {
        if (xmpXml.isNullOrBlank()) return emptyList()
        val blockRe = Regex(
            "<(?:([A-Za-z0-9_-]+):)?${Regex.escape(localName)}\\b[^>]*>(.*?)</(?:(?:[A-Za-z0-9_-]+):)?${Regex.escape(localName)}>",
            setOf(RegexOption.DOT_MATCHES_ALL),
        )
        val out = ArrayList<String>()
        for (match in blockRe.findAll(xmpXml)) {
            val prefix = match.groupValues[1]
            // Never mistake outer <rdf:Description> wrapper for <dc:description>.
            if (prefix.equals("rdf", ignoreCase = true) && localName.equals("description", ignoreCase = true)) continue
            val inner = match.groupValues[2]
            val liMatches = RDF_LI_RE.findAll(inner).toList()
            if (liMatches.isNotEmpty()) {
                val sorted = if (liMatches.any { it.groupValues[1].contains("x-default", ignoreCase = true) }) {
                    liMatches.sortedBy { if (it.groupValues[1].contains("x-default", ignoreCase = true)) 0 else 1 }
                } else liMatches
                for (li in sorted) {
                    val cleaned = cleanXmlText(li.groupValues[2])
                    if (cleaned.isNotEmpty()) out += cleaned
                }
            } else {
                val cleaned = cleanXmlText(inner)
                if (cleaned.isNotEmpty()) out += cleaned
            }
        }
        return out
    }

    private fun cleanXmlText(raw: String): String {
        val stripped = XML_TAG_RE.replace(raw, " ")
        val unescaped = LocalTitleExtractor.unescapeXmlEntities(stripped)
        return LocalTitleExtractor.repairPdfMojibake(unescaped)
            .replace(WHITESPACE_RE, " ")
            .trim()
    }

    // -------------------------------------------------------------------------
    // Author Splitting, Cleaning & First-Page Layout Extraction
    // -------------------------------------------------------------------------

    fun cleanAuthorList(rawInputs: List<String>): List<String> {
        if (rawInputs.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (raw in rawInputs) {
            for (candidate in splitAuthorString(raw)) {
                val cleaned = cleanSingleAuthor(candidate) ?: continue
                val key = normalizeSearch(cleaned)
                if (key.isNotBlank() && seen.add(key)) {
                    out += cleaned
                    if (out.size >= 20) return out
                }
            }
        }
        return out
    }

    internal fun splitAuthorString(raw: String): List<String> {
        var text = LocalTitleExtractor.repairPdfMojibake(raw)
            .replace('\u00A0', ' ')
            .replace('\u200B', ' ')
            .replace(Regex("""[\r\t]+"""), " ")
            .trim()
        if (text.isEmpty()) return emptyList()
        text = HONORIFIC_PREFIX_RE.replace(text, "").trim()
        // If "Author(s) — Affiliation" or "Author(s) | Affiliation", keep the left side when right looks like affiliation.
        val dashSplit = Regex("""\s+[—–|]\s+""").split(text)
        if (dashSplit.size >= 2 && looksLikeAffiliationText(dashSplit.drop(1).joinToString(" "))) {
            text = dashSplit.first().trim()
        }
        // Strip IEEE/ACM membership suffixes before comma splitting so ", Senior Member, IEEE," doesn't become an author.
        text = Regex(
            """(?i),\s*(?:(?:Life\s+)?Fellow|(?:Senior|Graduate\s+Student|Student|Associate)\s+Member|Member)\s*,\s*(?:IEEE|ACM|SPIE|OSA|AAAI)\b""",
        ).replace(text, "")

        val primaryChunks = text.split(Regex("""[;\n•·]+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val out = ArrayList<String>()
        for (chunk in primaryChunks) {
            val andParts = chunk.split(Regex("""(?i)(?:,\s*(?:and|&|y)\s+|\s+(?:and|&)\s+)"""))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            for (part in andParts) {
                out += splitCommaAuthors(part)
            }
        }
        return out
    }

    private fun splitCommaAuthors(segment: String): List<String> {
        if (!segment.contains(',')) return listOf(segment)
        val parts = segment.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size <= 1) return parts

        // Detect single "Last, First [Middle]" form (e.g. "Vaswani, Ashish" or "North, M." or "van der Waals, Johannes").
        if (parts.size == 2) {
            val leftTokens = parts[0].split(WHITESPACE_RE).filter { it.isNotBlank() }
            val rightTokens = parts[1].split(WHITESPACE_RE).filter { it.isNotBlank() }
            val leftIsSurname = leftTokens.size == 1 ||
                (leftTokens.size in 2..3 && leftTokens.dropLast(1).all { it.lowercase(Locale.ROOT) in NAME_PARTICLES })
            val rightIsGiven = rightTokens.size in 1..3 &&
                (rightTokens.size == 1 || rightTokens.any { it.endsWith('.') || it.length == 1 })
            if (leftIsSurname && rightIsGiven) {
                return listOf("${parts[1]} ${parts[0]}")
            }
        }

        // Detect repeated "Last, Initial(s), Last2, Initial2" pattern (e.g. "Vaswani, A., Shazeer, N.").
        if (parts.size >= 4 && parts.size % 2 == 0) {
            val looksPaired = (0 until parts.size step 2).all { idx ->
                val lastToks = parts[idx].split(WHITESPACE_RE).filter { it.isNotBlank() }
                val firstToks = parts[idx + 1].split(WHITESPACE_RE).filter { it.isNotBlank() }
                lastToks.size in 1..2 && firstToks.size in 1..2 &&
                    firstToks.all { it.length <= 3 || it.endsWith('.') }
            }
            if (looksPaired) {
                return (0 until parts.size step 2).map { idx -> "${parts[idx + 1]} ${parts[idx]}" }
            }
        }

        return parts
    }

    internal fun cleanSingleAuthor(raw: String, strictNameCheck: Boolean = false): String? {
        var s = LocalTitleExtractor.repairPdfMojibake(raw)
            .replace('\u0000', ' ')
            .replace('\uFEFF', ' ')
            .replace(WHITESPACE_RE, " ")
            .trim()
        if (s.isEmpty()) return null
        if (EMAIL_RE.containsMatchIn(s) || URL_HINT_RE.containsMatchIn(s)) return null
        s = HONORIFIC_PREFIX_RE.replace(s, "").trim()
        s = PAREN_NOTE_RE.replace(s, " ").trim()
        s = TRAILING_IEEE_TITLE_RE.replace(s, "").trim()
        s = TRAILING_AUTHOR_MARKERS_RE.replace(s, "").trim()
        s = TRAILING_AUTHOR_DIGITS_RE.replace(s, "").trim()
        s = TRAILING_AUTHOR_MARKERS_RE.replace(s, "").trim()
        // Strip leading affiliation markers like "*Alice Smith" or "1Alice Smith"
        s = s.replace(Regex("""^[*†‡§¶◊✉¹²³⁴⁵⁶⁷⁸⁹⁰\d,.\-:\s]+"""), "").trim()
        // Strip trailing single lowercase affiliation key like "Alice Smith a" or "Bob Jones a,b"
        s = s.replace(Regex("""\s+[a-f](?:,[a-f])*$"""), "").trim()
        s = TITLE_PREFIX_RE.replace(s, "").trim()
        s = DEGREE_SUFFIX_RE.replace(s, "").trim()
        s = s.trim(',', ';', ':', '-', '–', '—', '.', ' ')
        // Preserve trailing dot on initials like "J." or "M."? Restore if single-letter token at end lost its dot.
        if (s.length >= 2 && s.last().isUpperCase() && s[s.length - 2] == ' ') {
            s = "$s."
        }
        s = s.replace(WHITESPACE_RE, " ").trim()

        if (s.length < 3 || s.length > 56) return null
        if (s.none { it.isLetter() }) return null
        if (HAS_DIGIT_RE.containsMatchIn(s)) return null
        if (s.any { it in "@/:;?!={}[]<>\\|~`^$%#+" }) return null

        val lower = s.lowercase(Locale.ROOT)
        if (lower in JUNK_AUTHORS) return null
        if (looksLikeAffiliationText(lower)) return null

        // Normalize ALL-CAPS cover page author names ("MARTIN NORTH" -> "Martin North")
        if (s.length >= 4 && s.filter { it.isLetter() }.all { it.isUpperCase() }) {
            s = toPersonTitleCase(s)
        }

        if (CJK_NAME_RE.matches(s)) return s

        val tokens = s.split(' ').filter { it.isNotBlank() }
        if (strictNameCheck) {
            if (tokens.size !in 2..5) return null
            if (!looksLikePersonNameTokens(tokens)) return null
        } else {
            if (tokens.size > 6) return null
            if (tokens.size == 1 && SINGLE_HANDLE_RE.matches(s)) return null
            if (tokens.size == 1 && s.length < 4) return null
            if (tokens.any { it.trimEnd('.').lowercase(Locale.ROOT) in NON_NAME_WORDS }) return null
        }
        return s
    }

    private fun looksLikePersonNameTokens(tokens: List<String>): Boolean {
        if (tokens.size !in 2..5) return false
        var substantialTokens = 0
        for ((idx, rawTok) in tokens.withIndex()) {
            val tok = rawTok.trim('.', ',')
            if (tok.isEmpty()) return false
            val lower = tok.lowercase(Locale.ROOT)
            if (lower in NON_NAME_WORDS) return false
            if (lower in NAME_PARTICLES && idx in 1 until tokens.lastIndex) continue
            // Allow initials like "A." or "N." or "J.R."
            if (rawTok.endsWith('.') && tok.length <= 3 && tok.all { it.isUpperCase() || it == '.' || it == '-' }) {
                continue
            }
            // Allow hyphenated / apostrophe names: "Jean-Luc", "O'Brien", "McDonald", "DeSantis"
            val parts = tok.split('-', '\'', '’').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return false
            val validCap = parts.all { p ->
                val pLower = p.lowercase(Locale.ROOT)
                pLower in NAME_PARTICLES ||
                    (p.first().isUpperCase() && p.all { ch -> ch.isLetter() })
            }
            if (!validCap) return false
            if (tok.count { it.isLetter() } >= 2) substantialTokens++
        }
        return substantialTokens >= 1
    }

    private fun toPersonTitleCase(raw: String): String =
        raw.split(' ').joinToString(" ") { tok ->
            val lower = tok.lowercase(Locale.ROOT)
            if (lower in NAME_PARTICLES) lower
            else tok.split('-').joinToString("-") { seg ->
                if (seg.length <= 2 && seg.endsWith('.')) seg.uppercase(Locale.ROOT)
                else seg.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
            }
        }

    private fun looksLikeAffiliationText(rawLower: String): Boolean {
        val padded = " ${rawLower.lowercase(Locale.ROOT)} "
        if (padded.contains("@")) return true
        return AFFILIATION_KEYWORDS.any { kw ->
            val k = kw.lowercase(Locale.ROOT)
            if (k.length <= 4 && !k.contains(' ') && !k.contains('.')) {
                Regex("""\b${Regex.escape(k)}\b""").containsMatchIn(padded)
            } else {
                padded.contains(k)
            }
        }
    }

    private data class SpanBand(
        val spans: List<TitleTextSpan>,
        val yNorm: Float,
        val maxYNorm: Float,
        val fontSizePt: Float,
    )

    internal fun extractAuthorsFromPageSpans(
        spans: List<TitleTextSpan>,
        resolvedTitle: String,
        titleBlock: ExtractedTitleBlock?,
    ): List<String> {
        val normalSpans = spans
            .filterNot { it.isRotated }
            .mapNotNull { span ->
                val t = LocalTitleExtractor.repairPdfMojibake(span.text).replace(WHITESPACE_RE, " ").trim()
                if (t.isEmpty() || !span.fontSizePt.isFinite() || span.fontSizePt <= 1f) null
                else span.copy(text = t)
            }
            .filter { it.yNorm in -0.05f..1.05f }
        if (normalSpans.isEmpty()) return emptyList()

        val bands = groupSpansIntoBands(normalSpans)
        if (bands.isEmpty()) return emptyList()

        // Find where the title ends visually so we only inspect lines below it.
        val titleEndY = findVisualTitleEndY(bands, resolvedTitle, titleBlock)
        val isSparseCover = bands.size <= 10
        val maxAuthorY = if (isSparseCover) 0.94f else 0.62f

        val extracted = ArrayList<String>()
        val seen = HashSet<String>()
        val titleNorm = normalizeSearch(resolvedTitle)

        for (band in bands) {
            if (band.yNorm < titleEndY - 0.004f) continue
            if (band.yNorm > maxAuthorY) break

            val rawLineText = band.spans.joinToString(" ") { it.text }.replace(WHITESPACE_RE, " ").trim()
            if (rawLineText.isEmpty()) continue

            // Stop at Abstract, Introduction, Keywords, or dense body prose.
            if (isAuthorRegionStopLine(rawLineText)) break

            // Skip any line that is still part of the title.
            val normLine = normalizeSearch(rawLineText)
            if (normLine.length >= 6 && titleNorm.contains(normLine)) continue

            // Drop small superscript spans (affiliation numbers/symbols like "1,2", "*", "†") before splitting segments.
            val nonSuperSpans = filterOutSuperscriptSpans(band.spans, band.fontSizePt)
            if (nonSuperSpans.isEmpty()) continue

            // Split horizontally by wide gaps (multi-column author rows like NeurIPS / ICLR / arXiv!).
            val horizontalSegments = splitBandByHorizontalGaps(nonSuperSpans)
            for (seg in horizontalSegments) {
                if (seg.length > 160) continue
                if (EMAIL_RE.containsMatchIn(seg) || URL_HINT_RE.containsMatchIn(seg)) continue
                val splitCandidates = splitAuthorString(seg)
                for (cand in splitCandidates) {
                    val clean = cleanSingleAuthor(cand, strictNameCheck = true) ?: continue
                    val key = normalizeSearch(clean)
                    if (key.isNotBlank() && seen.add(key)) {
                        extracted += clean
                        if (extracted.size >= 20) return extracted
                    }
                }
            }
        }
        return extracted
    }

    private fun groupSpansIntoBands(spans: List<TitleTextSpan>): List<SpanBand> {
        val sorted = spans.sortedWith(compareBy<TitleTextSpan> { it.yNorm }.thenBy { it.xNorm })
        val groups = ArrayList<MutableList<TitleTextSpan>>()
        for (sp in sorted) {
            val target = groups.lastOrNull()?.let { last ->
                val refY = last.first().yNorm
                val refH = max(last.maxOf { it.heightNorm }, sp.heightNorm).coerceAtLeast(0.012f)
                val tol = max(refH * 0.65f, 0.009f)
                if (abs(sp.yNorm - refY) <= tol) last else null
            }
            if (target != null) target += sp else groups += mutableListOf(sp)
        }
        return groups.map { grp ->
            grp.sortBy { it.xNorm }
            val domSize = grp.maxByOrNull { it.text.count { ch -> ch.isLetter() } }?.fontSizePt ?: grp.first().fontSizePt
            val yMin = grp.minOf { it.yNorm }
            val yMax = grp.maxOf { it.yNorm + it.heightNorm }
            SpanBand(grp, yMin, yMax, domSize)
        }
    }

    private fun findVisualTitleEndY(
        bands: List<SpanBand>,
        resolvedTitle: String,
        titleBlock: ExtractedTitleBlock?,
    ): Float {
        if (titleBlock != null) return titleBlock.maxYNorm
        val titleWords = normalizeSearch(resolvedTitle).split(' ').filter { it.length >= 3 }.toSet()
        if (titleWords.isNotEmpty()) {
            var matchedMaxY = -1f
            for (band in bands) {
                if (band.yNorm > 0.55f) break
                val lineWords = normalizeSearch(band.spans.joinToString(" ") { it.text }).split(' ').filter { it.length >= 3 }
                if (lineWords.isNotEmpty() && lineWords.count { it in titleWords } * 2 >= lineWords.size) {
                    matchedMaxY = max(matchedMaxY, band.maxYNorm)
                } else if (matchedMaxY > 0f) {
                    break
                }
            }
            if (matchedMaxY > 0f) return matchedMaxY
        }
        return 0.04f
    }

    private fun filterOutSuperscriptSpans(spans: List<TitleTextSpan>, dominantFontPt: Float): List<TitleTextSpan> {
        if (spans.size <= 1) return spans
        return spans.filter { sp ->
            val isSmall = sp.fontSizePt < dominantFontPt * 0.78f
            val looksMarker = sp.text.length <= 6 && SUPERSCRIPT_ONLY_RE.matches(sp.text.trim())
            !(isSmall && looksMarker)
        }
    }

    private fun splitBandByHorizontalGaps(spans: List<TitleTextSpan>): List<String> {
        if (spans.isEmpty()) return emptyList()
        val segments = ArrayList<String>()
        val sb = StringBuilder()
        var prevEnd = -1f
        for (sp in spans) {
            val charW = (sp.widthNorm / sp.text.length.coerceAtLeast(1)).coerceIn(0.004f, 0.025f)
            if (sb.isNotEmpty()) {
                val gap = sp.xNorm - prevEnd
                val colThreshold = max(0.032f, charW * 3.0f)
                if (gap >= colThreshold) {
                    segments += sb.toString().replace(WHITESPACE_RE, " ").trim()
                    sb.setLength(0)
                } else if (gap > charW * 0.28f && !sb.endsWith(" ") && !sp.text.startsWith(" ")) {
                    sb.append(' ')
                }
            }
            sb.append(sp.text)
            prevEnd = max(prevEnd, sp.xNorm + sp.widthNorm)
        }
        val tail = sb.toString().replace(WHITESPACE_RE, " ").trim()
        if (tail.isNotEmpty()) segments += tail
        return segments
    }

    private fun isAuthorRegionStopLine(line: String): Boolean {
        val trimmed = line.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (Regex("""^(?:a\s*b\s*s\s*t\s*r\s*a\s*c\s*t|abstract|summary|resumen)(?:[\s.:—–\-].*)?$""").matches(lower)) return true
        if (Regex("""^(?:1\.?\s+|i\.?\s+)?introduction\b.*""").matches(lower)) return true
        if (Regex("""^(?:keywords|key\s+words|index\s+terms|ccs\s+concepts)\b.*""").matches(lower)) return true
        if (Regex("""^(?:contents|table\s+of\s+contents)$""").matches(lower)) return true
        // Dense prose sentence starting body text
        if (trimmed.length >= 90 && Regex("""(?i)\b(in\s+this\s+paper|we\s+propose|we\s+present|we\s+introduce|this\s+paper|recent\s+advances)\b""").containsMatchIn(trimmed)) {
            return true
        }
        return false
    }

    // -------------------------------------------------------------------------
    // Column-Aware Reading Order & Abstract / Keywords / Venue Extraction
    // -------------------------------------------------------------------------

    internal fun buildColumnAwareText(spans: List<TitleTextSpan>): String {
        val normal = spans.filterNot { it.isRotated }
            .mapNotNull { sp ->
                val t = LocalTitleExtractor.repairPdfMojibake(sp.text).replace(WHITESPACE_RE, " ").trim()
                if (t.isEmpty()) null else sp.copy(text = t)
            }
        if (normal.isEmpty()) return ""

        // Detect true two-column body start from bands that actually contain side-by-side left & right spans
        // BELOW the last full-width upper header/abstract band (so multi-column author rows above a
        // full-width abstract never trigger premature column splitting).
        val bands = groupSpansIntoBands(normal)
        val lastUpperFullWidthY = bands
            .filter { band ->
                band.yNorm <= 0.65f &&
                    band.spans.any { it.xNorm < 0.42f && (it.xNorm + it.widthNorm) > 0.58f }
            }
            .maxOfOrNull { it.yNorm } ?: -1f

        val dualColumnYs = ArrayList<Float>()
        for (band in bands) {
            if (band.yNorm <= lastUpperFullWidthY) continue
            val spanningMid = band.spans.any { it.xNorm < 0.42f && (it.xNorm + it.widthNorm) > 0.58f }
            if (spanningMid) continue
            val hasLeft = band.spans.any { it.xNorm + it.widthNorm <= 0.53f }
            val hasRight = band.spans.any { it.xNorm >= 0.47f }
            if (hasLeft && hasRight) {
                dualColumnYs += band.yNorm
            }
        }
        if (dualColumnYs.size < 3) {
            return bands.joinToString("\n") { joinBandSpans(it.spans) }
        }

        val colStartY = dualColumnYs.min() - 0.005f
        val topHeader = ArrayList<Pair<Float, String>>()
        val leftCol = ArrayList<Pair<Float, String>>()
        val rightCol = ArrayList<Pair<Float, String>>()
        val bottomFull = ArrayList<Pair<Float, String>>()

        for (band in bands) {
            if (band.yNorm < colStartY) {
                topHeader += band.yNorm to joinBandSpans(band.spans)
                continue
            }
            val leftSpans = band.spans.filter { it.xNorm + it.widthNorm <= 0.53f }
            val rightSpans = band.spans.filter { it.xNorm >= 0.47f }
            val spanningMid = band.spans.any { it.xNorm < 0.42f && (it.xNorm + it.widthNorm) > 0.58f }
            if (!spanningMid && leftSpans.isNotEmpty() && rightSpans.isNotEmpty() && leftSpans.size + rightSpans.size == band.spans.size) {
                leftCol += band.yNorm to joinBandSpans(leftSpans)
                rightCol += band.yNorm to joinBandSpans(rightSpans)
            } else if (!spanningMid && leftSpans.size == band.spans.size && band.spans.maxOf { it.xNorm + it.widthNorm } <= 0.53f) {
                leftCol += band.yNorm to joinBandSpans(leftSpans)
            } else if (!spanningMid && rightSpans.size == band.spans.size && band.spans.minOf { it.xNorm } >= 0.47f) {
                rightCol += band.yNorm to joinBandSpans(rightSpans)
            } else {
                bottomFull += band.yNorm to joinBandSpans(band.spans)
            }
        }

        return buildList {
            addAll(topHeader.sortedBy { it.first }.map { it.second })
            addAll(leftCol.sortedBy { it.first }.map { it.second })
            addAll(rightCol.sortedBy { it.first }.map { it.second })
            addAll(bottomFull.sortedBy { it.first }.map { it.second })
        }.joinToString("\n")
    }

    private fun joinBandSpans(spans: List<TitleTextSpan>): String {
        val sb = StringBuilder()
        var prevEnd = -1f
        for (sp in spans.sortedBy { it.xNorm }) {
            if (sb.isNotEmpty()) {
                val charW = (sp.widthNorm / sp.text.length.coerceAtLeast(1)).coerceIn(0.004f, 0.03f)
                if (sp.xNorm - prevEnd > charW * 0.25f && !sb.endsWith(" ") && !sp.text.startsWith(" ")) {
                    sb.append(' ')
                }
            }
            sb.append(sp.text)
            prevEnd = max(prevEnd, sp.xNorm + sp.widthNorm)
        }
        return sb.toString().replace(WHITESPACE_RE, " ").trim()
    }

    internal fun extractAbstract(pageText: String): String? {
        if (pageText.isBlank()) return null
        val lines = pageText.lines().map { it.trim() }
        val headerRe = Regex("""(?i)^(?:a\s*b\s*s\s*t\s*r\s*a\s*c\s*t|abstract|summary|resumen)\s*(?:[:.\-–—]+\s*(.*))?$""")
        val stopRe = Regex(
            """(?i)^(?:(?:1\.?\s+|i\.?\s+)?introduction\b|keywords\b|key\s+words\b|index\s+terms\b|ccs\s+concepts\b|subject\s+headings\b|acm\s+reference\b|copyright\b|©|preprint\b|published\s+as\b|categories\s+and\s+subject\b|1\s+[A-Z]|I\.\s+[A-Z])""",
        )

        var startIdx = -1
        val collected = ArrayList<String>()
        for (i in lines.indices) {
            val line = lines[i]
            if (line.isEmpty()) continue
            val m = headerRe.matchEntire(line)
            if (m != null) {
                startIdx = i
                val inlineRest = m.groupValues[1].trim()
                if (inlineRest.isNotEmpty()) collected += inlineRest
                break
            }
        }
        if (startIdx < 0) return null

        var blankStreak = 0
        var charCount = collected.sumOf { it.length }
        for (i in (startIdx + 1) until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) {
                blankStreak++
                if (collected.isNotEmpty() && blankStreak >= 2) break
                continue
            }
            blankStreak = 0
            if (stopRe.containsMatchIn(line)) break
            if (ARXIV_STAMP_RE.containsMatchIn(line) || DOI_RE.containsMatchIn(line)) continue
            if (line.matches(Regex("""^\d{1,3}$"""))) continue // page number
            collected += line
            charCount += line.length + 1
            if (charCount >= 1_800) break
        }
        if (collected.isEmpty()) return null
        val joined = rejoinParagraphLines(collected)
        return cleanDescription(joined)
    }

    private fun rejoinParagraphLines(lines: List<String>): String {
        val sb = StringBuilder()
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (sb.isEmpty()) {
                sb.append(trimmed)
            } else if (sb.length >= 2 && sb[sb.length - 1] == '-' && sb[sb.length - 2].isLetter() && trimmed.first().isLowerCase()) {
                sb.deleteCharAt(sb.length - 1)
                sb.append(trimmed)
            } else {
                sb.append(' ').append(trimmed)
            }
        }
        val text = sb.toString().replace(WHITESPACE_RE, " ").trim()
        if (text.length <= 1_800) return text
        val cut = text.take(1_800)
        val lastPeriod = cut.lastIndexOf(". ")
        return if (lastPeriod >= 900) cut.substring(0, lastPeriod + 1) else cut.substringBeforeLast(' ') + "…"
    }

    internal fun cleanDescription(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val text = OpdsParser.plainText(LocalTitleExtractor.repairPdfMojibake(raw))
            .replace(WHITESPACE_RE, " ")
            .trim()
            .replace(Regex("""^[:.\-–—]+\s*"""), "")
            .trim()
        if (text.length < 40) return null
        if (text.split(' ').size < 6) return null
        if (ARXIV_STAMP_RE.matches(text) || DOI_RE.matches(text)) return null
        return text
    }

    internal fun extractKeywordsFromText(pageText: String): List<String> {
        if (pageText.isBlank()) return emptyList()
        val lines = pageText.lines().map { it.trim() }
        val kwHeaderRe = Regex("""(?i)^(?:keywords|key\s+words|index\s+terms)\s*[:.\-–—]+\s*(.*)$""")
        val stopRe = Regex("""(?i)^(?:(?:1\.?\s+|i\.?\s+)?introduction\b|abstract\b|copyright\b|©|1\s+[A-Z])""")
        for (i in lines.indices) {
            val m = kwHeaderRe.matchEntire(lines[i]) ?: continue
            val buf = StringBuilder(m.groupValues[1].trim())
            for (j in (i + 1) until min(lines.size, i + 4)) {
                val next = lines[j]
                if (next.isEmpty() || stopRe.containsMatchIn(next)) break
                if (buf.length + next.length > 260) break
                if (buf.isNotEmpty()) buf.append(' ')
                buf.append(next)
                if (next.endsWith('.')) break
            }
            val combined = buf.toString().trim().trimEnd('.')
            if (combined.isNotEmpty()) return splitKeywords(combined)
        }
        return emptyList()
    }

    internal fun splitKeywords(raw: String): List<String> {
        val cleaned = LocalTitleExtractor.repairPdfMojibake(raw).replace('\n', ' ').trim()
        if (cleaned.isEmpty()) return emptyList()
        val sep = when {
            cleaned.contains(';') -> Regex("""\s*;\s*""")
            cleaned.contains('·') -> Regex("""\s*·\s*""")
            cleaned.contains('•') -> Regex("""\s*•\s*""")
            cleaned.contains('|') -> Regex("""\s*\|\s*""")
            else -> Regex("""\s*,\s*""")
        }
        return cleaned.split(sep).map { it.trim().trimEnd('.') }.filter { it.isNotEmpty() }
    }

    fun cleanTags(rawTags: List<String>): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (raw in rawTags) {
            var t = LocalTitleExtractor.repairPdfMojibake(raw)
                .replace(WHITESPACE_RE, " ")
                .trim(' ', '.', ',', ';', ':', '-', '–', '—', '#')
            if (t.length !in 2..42) continue
            if (t.none { it.isLetter() }) continue
            if (EMAIL_RE.containsMatchIn(t) || URL_HINT_RE.containsMatchIn(t)) continue
            val lower = t.lowercase(Locale.ROOT)
            if (lower in JUNK_TAGS) continue
            if (t == lower) {
                t = t.replaceFirstChar { it.titlecase(Locale.ROOT) }
            }
            val key = normalizeSearch(t)
            if (key.isNotBlank() && seen.add(key)) {
                out += t
                if (out.size >= 8) break
            }
        }
        return out
    }

    internal fun extractVenueFromText(frontText: String): String? {
        if (frontText.isBlank()) return null
        val head = frontText.take(2_400)
        // 1. Explicit conference abbreviation + year (e.g. "ICLR 2026", "NeurIPS 2024", "CVPR 2025")
        KNOWN_CONFERENCE_RE.find(head)?.let { m ->
            val conf = m.groupValues[1].replace(WHITESPACE_RE, " ").trim()
            val rawYear = m.groupValues[2]
            val fullYear = when (rawYear.length) {
                2 -> {
                    val y = rawYear.toIntOrNull()
                    if (y != null && y <= 40) "20$rawYear" else "19$rawYear"
                }
                else -> rawYear
            }
            val yearInt = fullYear.toIntOrNull()
            if (yearInt != null && yearInt in 1970..2099) {
                return "$conf $fullYear"
            }
        }
        // 2. "Published as a conference paper at ..." / "Accepted at ..."
        VENUE_LINE_RE.find(head)?.let { m ->
            val venue = cleanPublisher(m.groupValues[1].trim().trimEnd(',', '.', ';'))
            if (venue != null && venue.length <= 64) return venue
        }
        // 3. Well-known journal header ("IEEE Transactions on ...", "Nature ...", "Journal of ...")
        JOURNAL_HEADER_RE.find(head)?.let { m ->
            val venue = cleanPublisher(m.groupValues[1].trim().trimEnd(',', '.', ';'))
            if (venue != null && venue.length <= 64) return venue
        }
        return null
    }

    internal fun cleanPublisher(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val s = LocalTitleExtractor.repairPdfMojibake(raw)
            .replace(WHITESPACE_RE, " ")
            .trim(' ', '.', ',', ';', ':', '-', '–', '—')
        if (s.length !in 2..80) return null
        if (s.none { it.isLetter() }) return null
        if (EMAIL_RE.containsMatchIn(s) || URL_HINT_RE.containsMatchIn(s)) return null
        if (s.lowercase(Locale.ROOT) in JUNK_PUBLISHERS) return null
        return s
    }

    internal fun formatSeries(name: String?, index: String?): String {
        val cleanName = name?.let(LocalTitleExtractor::repairPdfMojibake)
            ?.replace(WHITESPACE_RE, " ")?.trim().orEmpty()
        if (cleanName.isBlank()) return ""
        val cleanIdx = index?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
            val num = raw.toDoubleOrNull()
            if (num != null && num > 0.0) {
                if (num == num.toLong().toDouble()) num.toLong().toString()
                else raw.trimEnd('0').trimEnd('.')
            } else raw
        }
        return if (!cleanIdx.isNullOrBlank() && !cleanName.contains("#")) "$cleanName #$cleanIdx" else cleanName
    }

    internal fun normalizeLanguage(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = raw.trim().lowercase(Locale.ROOT)
        if (cleaned in setOf("und", "unknown", "x-unknown", "x-default", "none", "zxx")) return ""
        val primary = cleaned.substringBefore('-').substringBefore('_')
        return when (primary) {
            "eng", "english" -> "en"
            "spa", "esp", "spanish", "español" -> "es"
            "fra", "fre", "french", "français" -> "fr"
            "deu", "ger", "german", "deutsch" -> "de"
            "ita", "italian" -> "it"
            "por", "portuguese" -> "pt"
            "jpn", "japanese" -> "ja"
            "zho", "chi", "chinese" -> "zh"
            "kor", "korean" -> "ko"
            "rus", "russian" -> "ru"
            else -> if (primary.length in 2..3 && primary.all { it in 'a'..'z' }) primary else ""
        }
    }

    // -------------------------------------------------------------------------
    // DOI, ISBN & Date Parsing
    // -------------------------------------------------------------------------

    internal fun extractDoi(xmpXml: String?, frontText: String): String? {
        val fromXmp = listOfNotNull(
            extractXmpSingle(xmpXml, "doi"),
            *extractXmpList(xmpXml, "identifier").toTypedArray(),
        ).firstNotNullOfOrNull(::normalizeDoi)
        if (fromXmp != null) return fromXmp
        return DOI_RE.find(frontText)?.groupValues?.getOrNull(1)?.let(::normalizeDoi)
    }

    internal fun normalizeDoi(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .removePrefix("https://doi.org/")
            .removePrefix("http://doi.org/")
            .removePrefix("https://dx.doi.org/")
            .removePrefix("http://dx.doi.org/")
            .replace(Regex("""^doi\s*:?\s*""", RegexOption.IGNORE_CASE), "")
            .trimEnd('.', ',', ';', ')', ']', '>')
        return if (BARE_DOI_RE.matches(cleaned) && cleaned.length <= 120) cleaned else null
    }

    internal fun extractIsbn(xmpXml: String?, frontText: String): String {
        val xmpCandidates = listOfNotNull(extractXmpSingle(xmpXml, "isbn")) +
            extractXmpList(xmpXml, "identifier")
        for (cand in xmpCandidates) {
            normalizeIsbn(cand)?.let { return it }
        }
        for (m in ISBN_LABELED_RE.findAll(frontText)) {
            normalizeIsbn(m.groupValues[1])?.let { return it }
        }
        return ""
    }

    internal fun normalizeIsbn(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val stripped = raw.trim()
            .replace(Regex("""^(?:urn:isbn:|isbn(?:-1[03])?\s*:?\s*)""", RegexOption.IGNORE_CASE), "")
            .replace("-", "")
            .replace(" ", "")
            .uppercase(Locale.ROOT)
        return when (stripped.length) {
            13 -> if (isValidIsbn13(stripped)) stripped else null
            10 -> if (isValidIsbn10(stripped)) stripped else null
            else -> null
        }
    }

    private fun isValidIsbn13(s: String): Boolean {
        if (!s.startsWith("978") && !s.startsWith("979")) return false
        if (!s.all { it.isDigit() }) return false
        var sum = 0
        for (i in 0 until 12) {
            val d = s[i] - '0'
            sum += if (i % 2 == 0) d else d * 3
        }
        val check = (10 - (sum % 10)) % 10
        return check == (s[12] - '0')
    }

    private fun isValidIsbn10(s: String): Boolean {
        var sum = 0
        for (i in 0 until 9) {
            if (!s[i].isDigit()) return false
            sum += (s[i] - '0') * (10 - i)
        }
        val last = when (s[9]) {
            'X' -> 10
            in '0'..'9' -> s[9] - '0'
            else -> return false
        }
        return (sum + last) % 11 == 0
    }

    private fun resolvePublishedAt(
        xmpDates: List<String>,
        arxivDate: String?,
        venueText: String,
        infoCreationDateMs: Long,
    ): Long {
        for (d in xmpDates) {
            val ts = parseFlexibleDate(d)
            if (isRealisticPubTimestamp(ts)) return ts
        }
        parseFlexibleDate(arxivDate).takeIf(::isRealisticPubTimestamp)?.let { return it }
        // Year from venue (e.g. "ICLR 2026")
        Regex("""\b(19[7-9]\d|20[0-4]\d)\b""").find(venueText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { yr ->
            val ts = LocalDate.of(yr, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            if (isRealisticPubTimestamp(ts)) return ts
        }
        if (isRealisticPubTimestamp(infoCreationDateMs)) return infoCreationDateMs
        return 0L
    }

    internal fun parseFlexibleDate(raw: String?): Long {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isBlank()) return 0L
        OpdsParser.parseTimestamp(trimmed).takeIf { it > 0L }?.let { return it }
        // "2 Aug 2023" or "15 January 2024"
        Regex("""^(\d{1,2})\s+([A-Za-z]{3,9})\s+(\d{4})$""").matchEntire(trimmed)?.let { m ->
            val day = m.groupValues[1].toIntOrNull() ?: return 0L
            val month = MONTH_MAP[m.groupValues[2].lowercase(Locale.ROOT)] ?: return 0L
            val year = m.groupValues[3].toIntOrNull() ?: return 0L
            return runCatching { LocalDate.of(year, month, day).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
                .getOrDefault(0L)
        }
        // "2024-05" or "2024"
        Regex("""^(\d{4})(?:-(\d{1,2}))?$""").matchEntire(trimmed)?.let { m ->
            val year = m.groupValues[1].toIntOrNull() ?: return 0L
            val month = m.groupValues[2].toIntOrNull()?.coerceIn(1, 12) ?: 1
            return runCatching { LocalDate.of(year, month, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
                .getOrDefault(0L)
        }
        return 0L
    }

    private fun isRealisticPubTimestamp(epochMs: Long): Boolean {
        if (epochMs <= 0L) return false
        val year = java.time.Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC).year
        val maxYear = Year.now().value + 1
        return year in 1900..maxYear
    }

    fun formatPublicationYear(publishedAt: Long, seenAt: Long = 0L): String? {
        if (publishedAt <= 0L) return null
        // Avoid showing a synthetic import timestamp when publishedAt was simply defaulted to seenAt.
        if (seenAt > 0L && abs(publishedAt - seenAt) < 5_000L) return null
        val year = java.time.Instant.ofEpochMilli(publishedAt).atZone(ZoneOffset.UTC).year
        val maxYear = Year.now().value + 1
        return if (year in 1900..maxYear) year.toString() else null
    }
}
