package app.dandelion.reader.network

import app.dandelion.reader.data.stableHash
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class RouteDraft(val address: String, val allowHttp: Boolean)

data class ServerRoute(
    val endpoint: String,
    val allowHttp: Boolean,
    val searchTemplate: String? = null,
) {
    val url: HttpUrl get() = requireNotNull(endpoint.toHttpUrlOrNull())
    fun at(endpoint: String, search: String? = searchTemplate) = ServerRoute(endpoint.trimEnd('/'), allowHttp, search)
}

class Connection(
    val endpoint: String,
    val username: String,
    val password: String,
    val allowHttp: Boolean,
    val searchTemplate: String? = null,
    val id: String = stableHash(endpoint.trimEnd('/')),
    val name: String = "",
    val routes: List<ServerRoute> = listOf(ServerRoute(endpoint, allowHttp, searchTemplate)),
) {
    val url: HttpUrl get() = requireNotNull(endpoint.toHttpUrlOrNull())
    val libraryKey: String get() = id
    val displayName: String get() = name.ifBlank { endpoint.toHttpUrlOrNull()?.host ?: endpoint }
    val allRoutes: List<ServerRoute> get() = routes.ifEmpty { listOf(ServerRoute(endpoint, allowHttp, searchTemplate)) }
    val activeRoute: ServerRoute get() = allRoutes.firstOrNull { it.endpoint == endpoint } ?: allRoutes.first()

    fun orderedRoutes(): List<ServerRoute> {
        val current = activeRoute
        return listOf(current) + allRoutes.filter { it.endpoint != current.endpoint }
    }

    override fun toString(): String = "Connection([redacted])"

    fun at(endpoint: String, search: String? = searchTemplate): Connection {
        val normalized = endpoint.trimEnd('/')
        val current = activeRoute
        val updatedRoutes = allRoutes.map { route ->
            if (route.endpoint == current.endpoint) route.at(normalized, search) else route
        }
        return Connection(normalized, username, password, current.allowHttp, search, id, name, updatedRoutes)
    }

    fun withRoute(route: ServerRoute): Connection {
        val updatedRoutes = if (allRoutes.any { it.endpoint == route.endpoint }) {
            allRoutes.map { if (it.endpoint == route.endpoint) route else it }
        } else {
            allRoutes + route
        }
        return Connection(route.endpoint, username, password, route.allowHttp, route.searchTemplate, id, name, updatedRoutes)
    }

    /**
     * Rewrites a cached link (e.g. a cover or PDF URL learned via another route of this server)
     * onto [target], preserving reverse-proxy path prefixes and query strings.
     * Links outside this server's approved routes are returned unchanged so TrustedHttp rejects them.
     */
    fun rewriteUrlForRoute(value: String, target: ServerRoute = activeRoute): String {
        val parsed = value.toHttpUrlOrNull() ?: return value
        val targetUrl = target.url
        if (ServerAddress.sameOrigin(parsed, targetUrl)) return value
        val source = allRoutes.firstOrNull { ServerAddress.sameOrigin(parsed, it.url) } ?: return value
        val sourcePrefix = source.url.encodedPath.trimEnd('/')
        val targetPrefix = targetUrl.encodedPath.trimEnd('/')
        val path = parsed.encodedPath
        val rewrittenPath = when {
            path == sourcePrefix || path.startsWith("$sourcePrefix/") ->
                targetPrefix + path.removePrefix(sourcePrefix)
            sourcePrefix.endsWith("/opds") && targetPrefix.endsWith("/opds") -> {
                val srcBase = sourcePrefix.removeSuffix("/opds")
                val tgtBase = targetPrefix.removeSuffix("/opds")
                if (path == srcBase || path.startsWith("$srcBase/")) tgtBase + path.removePrefix(srcBase) else path
            }
            else -> path
        }.ifEmpty { "/" }
        return targetUrl.newBuilder()
            .encodedPath(rewrittenPath)
            .encodedQuery(parsed.encodedQuery)
            .build()
            .toString()
    }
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
open class CatalogException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)
