package app.dandelion.reader.network

import app.dandelion.reader.data.stableHash
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class Connection(
    val endpoint: String,
    val username: String,
    val password: String,
    val allowHttp: Boolean,
    val searchTemplate: String? = null,
) {
    val url: HttpUrl get() = requireNotNull(endpoint.toHttpUrlOrNull())
    val libraryKey: String get() = stableHash(endpoint.trimEnd('/'))
    override fun toString(): String = "Connection([redacted])"
    fun at(endpoint: String, search: String? = searchTemplate) = Connection(endpoint, username, password, allowHttp, search)
}

object ServerAddress {
    fun candidates(input: String, allowHttp: Boolean): List<HttpUrl> {
        val trimmed = input.trim()
        require(trimmed.isNotBlank()) { "Enter your server address." }
        val qualified = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val base = qualified.toHttpUrlOrNull() ?: throw IllegalArgumentException("Enter a valid HTTP or HTTPS address.")
        require(base.username.isEmpty() && base.password.isEmpty()) { "Enter credentials in the fields below, not in the address." }
        require(base.query == null && base.fragment == null) { "Use the server or OPDS address without a query or fragment." }
        require(base.isHttps || allowHttp) { "Approve HTTP for this trusted server first." }
        val clean = base.newBuilder().encodedPath(base.encodedPath.trimEnd('/').ifEmpty { "/" }).build()
        if (clean.pathSegments.lastOrNull() == "opds") return listOf(clean)
        val opds = clean.newBuilder().encodedPath(clean.encodedPath.trimEnd('/') + "/opds").build()
        return listOf(opds, clean).distinct()
    }
    fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean = a.scheme == b.scheme && a.host == b.host && a.port == b.port
}

class AuthenticationException : java.io.IOException("Check your username and password.")
class CatalogException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)
