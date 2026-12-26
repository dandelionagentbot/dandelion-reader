package android.net

import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

open class Uri internal constructor(private val raw: String) {
    private val parsed: URI? = runCatching { URI(raw) }.getOrNull()

    fun getScheme(): String? = parsed?.scheme
    fun getAuthority(): String? = parsed?.authority
    fun getEncodedAuthority(): String? = parsed?.rawAuthority
    fun getHost(): String? = parsed?.host
    fun getPort(): Int = parsed?.port ?: -1
    fun getPath(): String? = parsed?.path
    fun getEncodedPath(): String? = parsed?.rawPath
    fun getQuery(): String? = parsed?.query
    fun getEncodedQuery(): String? = parsed?.rawQuery
    fun getFragment(): String? = parsed?.fragment
    fun getEncodedFragment(): String? = parsed?.rawFragment

    fun getPathSegments(): List<String> =
        getPath().orEmpty().split('/').filter { it.isNotEmpty() }

    fun getLastPathSegment(): String? = getPathSegments().lastOrNull()

    fun getQueryParameters(key: String): List<String> {
        val q = getEncodedQuery() ?: return emptyList()
        val out = ArrayList<String>()
        for (pair in q.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val k = decode(if (eq >= 0) pair.substring(0, eq) else pair)
            if (k == key) {
                out += if (eq >= 0) decode(pair.substring(eq + 1)) else ""
            }
        }
        return out
    }

    fun getQueryParameter(key: String): String? = getQueryParameters(key).firstOrNull()

    fun getQueryParameterNames(): Set<String> {
        val q = getEncodedQuery() ?: return emptySet()
        val out = LinkedHashSet<String>()
        for (pair in q.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            out += decode(if (eq >= 0) pair.substring(0, eq) else pair)
        }
        return out
    }

    fun buildUpon(): Builder = Builder().apply {
        scheme(getScheme())
        encodedAuthority(getEncodedAuthority())
        encodedPath(getEncodedPath())
        encodedQuery(getEncodedQuery())
        encodedFragment(getEncodedFragment())
    }

    override fun toString(): String = raw
    override fun equals(other: Any?): Boolean = other is Uri && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()

    class Builder {
        private var scheme: String? = null
        private var authority: String? = null
        private var path = StringBuilder()
        private var query = StringBuilder()
        private var fragment: String? = null

        fun scheme(scheme: String?): Builder = apply { this.scheme = scheme }
        fun authority(authority: String?): Builder = apply { this.authority = authority }
        fun encodedAuthority(authority: String?): Builder = apply { this.authority = authority }

        fun path(path: String?): Builder = apply {
            this.path.setLength(0)
            if (!path.isNullOrEmpty()) this.path.append(path)
        }

        fun encodedPath(path: String?): Builder = path(path)

        fun appendPath(newSegment: String): Builder = apply {
            if (path.isEmpty() || path.last() != '/') path.append('/')
            path.append(encode(newSegment))
        }

        fun appendEncodedPath(newSegment: String): Builder = apply {
            if (path.isEmpty() || path.last() != '/') path.append('/')
            path.append(newSegment.trimStart('/'))
        }

        fun query(query: String?): Builder = apply {
            this.query.setLength(0)
            if (!query.isNullOrEmpty()) this.query.append(query)
        }

        fun encodedQuery(query: String?): Builder = query(query)

        fun appendQueryParameter(key: String, value: String): Builder = apply {
            if (query.isNotEmpty()) query.append('&')
            query.append(encode(key)).append('=').append(encode(value))
        }

        fun clearQuery(): Builder = apply { query.setLength(0) }

        fun fragment(fragment: String?): Builder = apply { this.fragment = fragment?.let { encode(it) } }
        fun encodedFragment(fragment: String?): Builder = apply { this.fragment = fragment }

        fun build(): Uri {
            val sb = StringBuilder()
            if (!scheme.isNullOrEmpty()) sb.append(scheme).append(':')
            if (authority != null) sb.append("//").append(authority)
            if (path.isNotEmpty()) {
                if (authority != null && path[0] != '/') sb.append('/')
                sb.append(path)
            }
            if (query.isNotEmpty()) sb.append('?').append(query)
            if (!fragment.isNullOrEmpty()) sb.append('#').append(fragment)
            return Uri(sb.toString())
        }
    }

    companion object {
        @JvmField
        val EMPTY: Uri = Uri("")

        @JvmStatic
        fun parse(uriString: String): Uri = Uri(uriString)

        @JvmStatic
        fun fromFile(file: File): Uri = Uri(file.toURI().toString())

        @JvmStatic
        @JvmOverloads
        fun encode(s: String?, allow: String? = null): String {
            if (s == null) return ""
            val encoded = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
            if (allow.isNullOrEmpty()) return encoded
            var out = encoded
            for (ch in allow) {
                val hex = URLEncoder.encode(ch.toString(), "UTF-8")
                out = out.replace(hex, ch.toString(), ignoreCase = true)
            }
            return out
        }

        @JvmStatic
        fun decode(s: String?): String =
            if (s == null) "" else runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
    }
}
