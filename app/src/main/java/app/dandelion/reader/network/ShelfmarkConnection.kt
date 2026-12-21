package app.dandelion.reader.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class ShelfmarkConnection(
    val endpoint: String,
    val apiKey: String,
    val allowHttp: Boolean = false,
    val name: String = "",
    routes: List<ServerRoute> = listOf(ServerRoute(endpoint.trimEnd('/'), allowHttp)),
) {
    val allRoutes: List<ServerRoute> = routes
        .map { it.copy(endpoint = it.endpoint.trimEnd('/')) }
        .ifEmpty { listOf(ServerRoute(endpoint.trimEnd('/'), allowHttp)) }
        .distinctBy { it.endpoint }
    val activeRoute: ServerRoute
        get() = allRoutes.firstOrNull { it.endpoint == normalizedEndpoint } ?: ServerRoute(normalizedEndpoint, allowHttp)
    val normalizedEndpoint: String get() = endpoint.trimEnd('/')
    val url: HttpUrl get() = requireNotNull(normalizedEndpoint.toHttpUrlOrNull())
    val displayName: String get() = name.ifBlank { normalizedEndpoint.toHttpUrlOrNull()?.host ?: normalizedEndpoint }

    fun withRoute(route: ServerRoute): ShelfmarkConnection {
        val clean = route.copy(endpoint = route.endpoint.trimEnd('/'))
        val updated = if (allRoutes.any { it.endpoint == clean.endpoint }) {
            allRoutes.map { if (it.endpoint == clean.endpoint) clean else it }
        } else {
            listOf(clean) + allRoutes
        }
        return ShelfmarkConnection(
            endpoint = clean.endpoint,
            apiKey = apiKey,
            allowHttp = clean.allowHttp,
            name = name,
            routes = updated,
        )
    }

    fun resolvePath(path: String): String {
        val trimmed = path.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        val clean = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return "$normalizedEndpoint$clean"
    }

    override fun toString(): String = "ShelfmarkConnection([redacted])"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ShelfmarkConnection) return false
        return normalizedEndpoint == other.normalizedEndpoint &&
            apiKey == other.apiKey &&
            allowHttp == other.allowHttp &&
            name == other.name &&
            allRoutes == other.allRoutes
    }

    override fun hashCode(): Int {
        var result = normalizedEndpoint.hashCode()
        result = 31 * result + apiKey.hashCode()
        result = 31 * result + allowHttp.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + allRoutes.hashCode()
        return result
    }
}

object ShelfmarkAddress {
    fun parse(input: String, allowHttp: Boolean): HttpUrl {
        val trimmed = input.trim()
        require(trimmed.isNotBlank()) { "Enter your Shelfmark server address." }
        val qualified = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val base = qualified.toHttpUrlOrNull() ?: throw IllegalArgumentException("Enter a valid HTTP or HTTPS address.")
        require(base.username.isEmpty() && base.password.isEmpty()) {
            "Enter the API key in the field below, not in the address."
        }
        require(base.query == null && base.fragment == null) {
            "Use the Shelfmark server address without a query or fragment."
        }
        require(base.isHttps || allowHttp) {
            "Approve HTTP for this trusted server first."
        }
        val strippedPath = base.encodedPath.trimEnd('/')
            .removeSuffix("/api")
            .ifEmpty { "/" }
        return base.newBuilder().encodedPath(strippedPath).build()
    }
}
