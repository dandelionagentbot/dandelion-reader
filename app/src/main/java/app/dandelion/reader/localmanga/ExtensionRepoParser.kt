package app.dandelion.reader.localmanga

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URLDecoder
import java.util.Locale
import java.util.zip.GZIPInputStream

data class LocalExtensionRepo(
    val url: String,
    val name: String,
    val badgeLabel: String = "",
    val website: String = "",
    val iconUrl: String? = null,
    val signingKey: String = "",
    val extensionCount: Int = 0,
    val addedAt: Long = System.currentTimeMillis(),
)

data class LocalRepoSourceEntry(
    val id: Long,
    val name: String,
    val lang: String,
    val baseUrl: String = "",
)

data class LocalRepoExtension(
    val pkgName: String,
    val name: String,
    val lang: String,
    val versionName: String,
    val versionCode: Long,
    val libVersion: String = "1.6",
    val apkUrl: String,
    val jarUrl: String? = null,
    val iconUrl: String? = null,
    val isNsfw: Boolean = false,
    val repoUrl: String = "",
    val repoName: String = "",
    val sources: List<LocalRepoSourceEntry> = emptyList(),
)

/**
 * Fetches and decodes both modern Mihon v2 protobuf repositories (`index.pb`, gzipped or raw)
 * and legacy Tachiyomi JSON repositories (`index.min.json` / `index.json`).
 */
object ExtensionRepoParser {
    private const val MAX_INDEX_BYTES = 16 * 1024 * 1024

    fun normalizeRepoUrl(rawInput: String): String {
        var trimmed = rawInput.trim()
        require(trimmed.isNotBlank()) { "Enter an extension repository URL." }

        // Support Mihon / Tachiyomi deep links: tachiyomi://add-repo?url=...
        if (trimmed.startsWith("tachiyomi://", ignoreCase = true) ||
            trimmed.startsWith("mihon://", ignoreCase = true)
        ) {
            val query = trimmed.substringAfter('?', "")
            val extracted = query.split('&')
                .mapNotNull { part ->
                    val eq = part.indexOf('=')
                    if (eq <= 0) null
                    else part.substring(0, eq).lowercase(Locale.ROOT) to
                        runCatching { URLDecoder.decode(part.substring(eq + 1), "UTF-8") }.getOrDefault(part.substring(eq + 1))
                }
                .firstOrNull { it.first == "url" }
                ?.second
                ?.trim()
            if (!extracted.isNullOrBlank()) trimmed = extracted
        }

        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed = "https://$trimmed"
        }

        // Convert github.com/<owner>/<repo>/(blob|raw)/<ref>/<path> -> raw.githubusercontent.com/<owner>/<repo>/<ref>/<path>
        val githubRegex = Regex("^https?://(?:www\\.)?github\\.com/([^/]+)/([^/]+)/(?:blob|raw)/(.+)$", RegexOption.IGNORE_CASE)
        githubRegex.matchEntire(trimmed)?.let { m ->
            trimmed = "https://raw.githubusercontent.com/${m.groupValues[1]}/${m.groupValues[2]}/${m.groupValues[3]}"
        }

        val parsed = trimmed.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Enter a valid repository URL (e.g. https://…/index.pb or index.min.json).")
        require(parsed.scheme == "https" || parsed.scheme == "http") {
            "Repository URL must use http:// or https://."
        }
        return parsed.toString()
    }

    fun fetchRepository(
        rawUrl: String,
        client: OkHttpClient,
    ): Pair<LocalExtensionRepo, List<LocalRepoExtension>> {
        val normalized = normalizeRepoUrl(rawUrl)
        val candidates = buildCandidateUrls(normalized)
        var lastError: Throwable? = null
        for (candidate in candidates) {
            try {
                val bytes = downloadBytes(candidate, client)
                return when {
                    candidate.endsWith(".pb", ignoreCase = true) || looksLikeGzipOrProtobuf(bytes) -> {
                        parseIndexPb(candidate, bytes, client)
                    }
                    else -> {
                        parseIndexJson(candidate, bytes, client)
                    }
                }
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw (lastError as? Exception) ?: IOException("Could not load extension repository from $normalized.")
    }

    internal fun buildCandidateUrls(normalized: String): List<String> {
        val lower = normalized.lowercase(Locale.ROOT)
        if (lower.endsWith(".pb") || lower.endsWith(".json")) {
            val out = mutableListOf(normalized)
            // If user entered a legacy index.min.json URL that migrated to index.pb (like Keiyoushi), auto-fallback!
            if (lower.endsWith("/index.min.json") || lower.endsWith("/index.json")) {
                val base = normalized.substringBeforeLast('/')
                out += "$base/index.pb"
            }
            return out
        }
        val base = normalized.trimEnd('/')
        return listOf("$base/index.pb", "$base/index.min.json", "$base/index.json")
    }

    private fun looksLikeGzipOrProtobuf(bytes: ByteArray): Boolean {
        if (bytes.size < 2) return false
        if (bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) return true
        // JSON always starts with whitespace followed by '[' or '{'
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code) continue
            return c != '['.code && c != '{'.code
        }
        return false
    }

    private fun downloadBytes(url: String, client: OkHttpClient): ByteArray {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "*/*")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Repository returned HTTP ${resp.code} for $url")
            val body = resp.body
            val len = body.contentLength()
            if (len > MAX_INDEX_BYTES) throw IOException("Repository index exceeds maximum allowed size.")
            val bytes = body.bytes()
            if (bytes.size > MAX_INDEX_BYTES) throw IOException("Repository index exceeds maximum allowed size.")
            return bytes
        }
    }

    internal fun parseIndexPb(
        indexUrl: String,
        rawBytes: ByteArray,
        client: OkHttpClient? = null,
    ): Pair<LocalExtensionRepo, List<LocalRepoExtension>> {
        val bytes = maybeGunzip(rawBytes)
        val reader = ProtoReader(bytes)
        var repoName = ""
        var badgeLabel = ""
        var signingKey = ""
        var website = ""
        var iconUrl: String? = null
        var extListBytes: ByteArray? = null
        var extListUrl: String? = null

        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            when (fieldNum) {
                1 -> repoName = reader.readString()
                2 -> badgeLabel = reader.readString()
                3 -> signingKey = reader.readString()
                4 -> {
                    val contactBytes = reader.readBytes()
                    val cr = ProtoReader(contactBytes)
                    while (cr.hasRemaining()) {
                        val ctag = cr.readVarint()
                        val cfn = (ctag ushr 3).toInt()
                        val cwt = (ctag and 7L).toInt()
                        if (cfn == 1 && cwt == 2) website = cr.readString()
                        else cr.skip(cwt)
                    }
                }
                5 -> iconUrl = reader.readString().takeIf { it.isNotBlank() }
                101 -> extListBytes = reader.readBytes()
                102 -> extListUrl = reader.readString().takeIf { it.isNotBlank() }
                else -> reader.skip(wireType)
            }
        }

        if (extListBytes == null && !extListUrl.isNullOrBlank() && client != null) {
            val resolved = resolveUrl(indexUrl, extListUrl)
            extListBytes = maybeGunzip(downloadBytes(resolved, client))
        }

        val effectiveName = repoName.ifBlank { deriveRepoNameFromUrl(indexUrl) }
        val extensions = if (extListBytes != null) {
            parsePbExtensionList(indexUrl, effectiveName, extListBytes)
        } else {
            emptyList()
        }

        val repo = LocalExtensionRepo(
            url = indexUrl,
            name = effectiveName,
            badgeLabel = badgeLabel,
            website = website,
            iconUrl = iconUrl?.let { resolveUrl(indexUrl, it) },
            signingKey = signingKey,
            extensionCount = extensions.size,
        )
        return repo to extensions
    }

    private fun parsePbExtensionList(
        indexUrl: String,
        repoName: String,
        listBytes: ByteArray,
    ): List<LocalRepoExtension> {
        val reader = ProtoReader(listBytes)
        val out = ArrayList<LocalRepoExtension>()
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
            if (fn == 1 && wt == 2) {
                parsePbExtension(indexUrl, repoName, reader.readBytes())?.let(out::add)
            } else {
                reader.skip(wt)
            }
        }
        return out
    }

    private fun parsePbExtension(
        indexUrl: String,
        repoName: String,
        extBytes: ByteArray,
    ): LocalRepoExtension? {
        val r = ProtoReader(extBytes)
        var name = ""
        var pkg = ""
        var apkUrl = ""
        var iconUrl: String? = null
        var jarUrl: String? = null
        var libVersion = "1.6"
        var versionCode = 0L
        var versionName = ""
        var contentWarning = 0L
        val sources = ArrayList<LocalRepoSourceEntry>()

        while (r.hasRemaining()) {
            val tag = r.readVarint()
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
            when (fn) {
                1 -> name = r.readString()
                2 -> pkg = r.readString()
                3 -> {
                    val rr = ProtoReader(r.readBytes())
                    while (rr.hasRemaining()) {
                        val rtag = rr.readVarint()
                        val rfn = (rtag ushr 3).toInt()
                        val rwt = (rtag and 7L).toInt()
                        when {
                            rfn == 1 && rwt == 2 -> apkUrl = rr.readString()
                            rfn == 2 && rwt == 2 -> iconUrl = rr.readString().takeIf { it.isNotBlank() }
                            rfn == 501 && rwt == 2 -> jarUrl = rr.readString().takeIf { it.isNotBlank() }
                            else -> rr.skip(rwt)
                        }
                    }
                }
                4 -> libVersion = r.readString()
                5 -> versionCode = r.readVarint()
                6 -> versionName = r.readString()
                7 -> contentWarning = r.readVarint()
                8 -> {
                    val sr = ProtoReader(r.readBytes())
                    var sid = 0L
                    var sname = ""
                    var slang = ""
                    var shome = ""
                    while (sr.hasRemaining()) {
                        val stag = sr.readVarint()
                        val sfn = (stag ushr 3).toInt()
                        val swt = (stag and 7L).toInt()
                        when {
                            sfn == 1 && swt == 0 -> sid = sr.readVarint()
                            sfn == 2 && swt == 2 -> sname = sr.readString()
                            sfn == 3 && swt == 2 -> slang = sr.readString()
                            sfn == 4 && swt == 2 -> shome = sr.readString()
                            else -> sr.skip(swt)
                        }
                    }
                    if (sname.isNotBlank()) {
                        sources += LocalRepoSourceEntry(sid, sname, normalizeLegacyLang(slang), shome)
                    }
                }
                else -> r.skip(wt)
            }
        }
        if (pkg.isBlank() || (apkUrl.isBlank() && jarUrl.isNullOrBlank())) return null
        val langs = sources.map { it.lang }.filter { it.isNotBlank() }.toSet()
        val effectiveLang = when {
            langs.size == 1 -> langs.first()
            langs.size > 1 -> "all"
            else -> extractLangFromPkg(pkg)
        }
        return LocalRepoExtension(
            pkgName = pkg,
            name = cleanExtensionDisplayName(name.ifBlank { pkg }),
            lang = effectiveLang,
            versionName = versionName,
            versionCode = versionCode,
            libVersion = libVersion,
            apkUrl = if (apkUrl.isNotBlank()) resolveUrl(indexUrl, apkUrl) else "",
            jarUrl = jarUrl?.let { resolveUrl(indexUrl, it) },
            iconUrl = iconUrl?.let { resolveUrl(indexUrl, it) },
            isNsfw = contentWarning == 3L,
            repoUrl = indexUrl,
            repoName = repoName,
            sources = sources,
        )
    }

    internal fun parseIndexJson(
        indexUrl: String,
        rawBytes: ByteArray,
        client: OkHttpClient? = null,
    ): Pair<LocalExtensionRepo, List<LocalRepoExtension>> {
        val text = String(maybeGunzip(rawBytes), Charsets.UTF_8).trim()
        val baseDir = indexUrl.substringBeforeLast('/')

        // Optional repo.json metadata alongside index.min.json
        var repoName = deriveRepoNameFromUrl(indexUrl)
        var badgeLabel = ""
        var website = ""
        var signingKey = ""
        if (client != null) {
            runCatching {
                val metaBytes = downloadBytes("$baseDir/repo.json", client)
                val metaRoot = JSONObject(String(metaBytes, Charsets.UTF_8))
                val meta = metaRoot.optJSONObject("meta") ?: metaRoot
                meta.optString("name").takeIf { it.isNotBlank() }?.let { repoName = it }
                meta.optString("shortName").takeIf { it.isNotBlank() }?.let { badgeLabel = it }
                meta.optString("website").takeIf { it.isNotBlank() }?.let { website = it }
                meta.optString("signingKeyFingerprint").takeIf { it.isNotBlank() }?.let { signingKey = it }
            }
        }

        val array = when {
            text.startsWith("[") -> JSONArray(text)
            text.startsWith("{") -> {
                val obj = JSONObject(text)
                obj.optString("name").takeIf { it.isNotBlank() }?.let { repoName = it }
                obj.optJSONArray("extensions") ?: JSONArray()
            }
            else -> throw IOException("Unrecognized repository index format.")
        }

        val extensions = ArrayList<LocalRepoExtension>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val pkg = obj.optString("pkg").ifBlank { obj.optString("packageName") }
            val apk = obj.optString("apk").ifBlank { obj.optString("apkUrl") }
            if (pkg.isBlank() || apk.isBlank()) continue
            val apkUrl = if (apk.startsWith("http://", true) || apk.startsWith("https://", true)) {
                apk
            } else {
                "$baseDir/apk/${apk.trimStart('/')}"
            }
            val jarRaw = obj.optString("jar").ifBlank { obj.optString("jarUrl") }.takeIf { it.isNotBlank() }
            val jarUrl = jarRaw?.let {
                if (it.startsWith("http://", true) || it.startsWith("https://", true)) it
                else "$baseDir/jar/${it.trimStart('/')}"
            }
            val iconRaw = obj.optString("iconUrl").takeIf { it.isNotBlank() }
            val iconUrl = iconRaw?.let { resolveUrl(indexUrl, it) } ?: "$baseDir/icon/$pkg.png"
            val sourcesArr = obj.optJSONArray("sources") ?: JSONArray()
            val sources = ArrayList<LocalRepoSourceEntry>(sourcesArr.length())
            for (s in 0 until sourcesArr.length()) {
                val so = sourcesArr.optJSONObject(s) ?: continue
                val sname = so.optString("name")
                if (sname.isBlank()) continue
                sources += LocalRepoSourceEntry(
                    id = so.optString("id").toLongOrNull() ?: so.optLong("id", 0L),
                    name = sname,
                    lang = normalizeLegacyLang(so.optString("lang").ifBlank { obj.optString("lang") }),
                    baseUrl = so.optString("baseUrl"),
                )
            }
            val versionName = obj.optString("version")
            val libVersion = versionName.split('.').take(2).joinToString(".").ifBlank { "1.4" }
            extensions += LocalRepoExtension(
                pkgName = pkg,
                name = cleanExtensionDisplayName(obj.optString("name", pkg)),
                lang = normalizeLegacyLang(obj.optString("lang").ifBlank { extractLangFromPkg(pkg) }),
                versionName = versionName,
                versionCode = obj.optLong("code", 0L),
                libVersion = libVersion,
                apkUrl = apkUrl,
                jarUrl = jarUrl,
                iconUrl = iconUrl,
                isNsfw = obj.optInt("nsfw", 0) == 1 || obj.optBoolean("nsfw", false),
                repoUrl = indexUrl,
                repoName = repoName,
                sources = sources,
            )
        }

        val repo = LocalExtensionRepo(
            url = indexUrl,
            name = repoName,
            badgeLabel = badgeLabel,
            website = website,
            signingKey = signingKey,
            extensionCount = extensions.size,
        )
        return repo to extensions
    }

    private fun maybeGunzip(bytes: ByteArray): ByteArray {
        if (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) {
            return GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
        }
        return bytes
    }

    private fun resolveUrl(baseUrl: String, target: String): String {
        if (target.startsWith("http://", true) || target.startsWith("https://", true)) return target
        return baseUrl.toHttpUrlOrNull()?.resolve(target)?.toString() ?: target
    }

    private fun cleanExtensionDisplayName(raw: String): String =
        raw.removePrefix("Tachiyomi: ").removePrefix("Mihon: ").trim()

    private fun normalizeLegacyLang(lang: String): String = when (lang.trim().lowercase(Locale.ROOT)) {
        "mul", "all" -> "all"
        "und", "other", "" -> "other"
        else -> lang.trim()
    }

    private fun extractLangFromPkg(pkg: String): String {
        val parts = pkg.split('.')
        val extIdx = parts.indexOf("extension")
        return if (extIdx >= 0 && extIdx + 1 < parts.size) parts[extIdx + 1] else "all"
    }

    private fun deriveRepoNameFromUrl(url: String): String {
        val http = url.toHttpUrlOrNull() ?: return url
        val segs = http.pathSegments.filter { it.isNotBlank() }
        return when {
            http.host.contains("githubusercontent.com", true) && segs.size >= 2 -> "${segs[0]}/${segs[1]}"
            else -> http.host
        }
    }

    /** Minimal zero-dependency protobuf wire-format decoder. */
    private class ProtoReader(private val buf: ByteArray) {
        private var pos = 0

        fun hasRemaining(): Boolean = pos < buf.size

        fun readVarint(): Long {
            var shift = 0
            var result = 0L
            while (pos < buf.size) {
                val b = buf[pos++].toInt() and 0xFF
                result = result or ((b.toLong() and 0x7FL) shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
                if (shift > 64) throw IOException("Malformed protobuf varint.")
            }
            throw IOException("Unexpected EOF while reading protobuf varint.")
        }

        fun readBytes(): ByteArray {
            val len = readVarint().toInt()
            if (len < 0 || pos + len > buf.size) throw IOException("Malformed protobuf length $len.")
            val slice = buf.copyOfRange(pos, pos + len)
            pos += len
            return slice
        }

        fun readString(): String = String(readBytes(), Charsets.UTF_8)

        fun skip(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> {
                    pos += 8
                    if (pos > buf.size) throw IOException("Unexpected EOF skipping 64-bit field.")
                }
                2 -> {
                    val len = readVarint().toInt()
                    if (len < 0 || pos + len > buf.size) throw IOException("Unexpected EOF skipping bytes field.")
                    pos += len
                }
                5 -> {
                    pos += 4
                    if (pos > buf.size) throw IOException("Unexpected EOF skipping 32-bit field.")
                }
                else -> throw IOException("Unsupported protobuf wire type $wireType.")
            }
        }
    }
}
