package app.dandelion.reader.network

import app.dandelion.reader.data.stableHash
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class SuwayomiAuthMode(val label: String, val helper: String) {
    NONE("None", "No authentication — open LAN or reverse-proxy protected server."),
    BASIC("Basic Auth", "HTTP Basic auth (Suwayomi BASIC_AUTH mode)."),
    SIMPLE_LOGIN("UI Login (JWT)", "GraphQL JWT login/refresh tokens (Suwayomi UI_LOGIN mode)."),
    COOKIE_LOGIN("Simple Login (Cookie)", "Form/session cookie auth via /login.html (Suwayomi SIMPLE_LOGIN mode)."),
    BEARER("Bearer Token", "Static access token sent in the Authorization header."),
}

class SuwayomiConnection(
    val endpoint: String,
    val authMode: SuwayomiAuthMode = SuwayomiAuthMode.NONE,
    val username: String = "",
    val password: String = "",
    val bearerToken: String = "",
    val refreshToken: String = "",
    val allowHttp: Boolean = false,
    val id: String = stableHash("suwayomi:" + endpoint.trimEnd('/')),
    val name: String = "",
    val routes: List<ServerRoute> = listOf(ServerRoute(endpoint.trimEnd('/'), allowHttp)),
) {
    val url: HttpUrl get() = requireNotNull(endpoint.toHttpUrlOrNull())
    val displayName: String get() = name.ifBlank { endpoint.toHttpUrlOrNull()?.host ?: endpoint }
    val allRoutes: List<ServerRoute> get() = routes.ifEmpty { listOf(ServerRoute(endpoint.trimEnd('/'), allowHttp)) }
    val activeRoute: ServerRoute get() = allRoutes.firstOrNull { it.endpoint == endpoint } ?: allRoutes.first()
    val graphqlUrl: String get() = "${endpoint.trimEnd('/')}/api/graphql"

    fun orderedRoutes(): List<ServerRoute> {
        val current = activeRoute
        return listOf(current) + allRoutes.filter { it.endpoint != current.endpoint }
    }

    override fun toString(): String = "SuwayomiConnection([redacted])"

    fun withRoute(route: ServerRoute): SuwayomiConnection {
        val normalized = route.endpoint.trimEnd('/')
        val cleanRoute = route.at(normalized)
        val updatedRoutes = if (allRoutes.any { it.endpoint == normalized }) {
            allRoutes.map { if (it.endpoint == normalized) cleanRoute else it }
        } else {
            allRoutes + cleanRoute
        }
        return SuwayomiConnection(
            endpoint = normalized,
            authMode = authMode,
            username = username,
            password = password,
            bearerToken = bearerToken,
            refreshToken = refreshToken,
            allowHttp = cleanRoute.allowHttp,
            id = id,
            name = name,
            routes = updatedRoutes,
        )
    }

    fun withTokens(accessToken: String, refreshToken: String = this.refreshToken): SuwayomiConnection =
        SuwayomiConnection(
            endpoint = endpoint,
            authMode = authMode,
            username = username,
            password = password,
            bearerToken = accessToken,
            refreshToken = refreshToken,
            allowHttp = allowHttp,
            id = id,
            name = name,
            routes = allRoutes,
        )

    /**
     * Resolves a relative Suwayomi path (e.g. `/api/v1/manga/12/thumbnail`) or rewrites
     * a full URL learned on another approved route onto [target].
     * Any link targeting an unapproved external origin is returned unchanged so checkedUrl rejects it.
     */
    fun resolveMediaUrl(value: String, target: ServerRoute = activeRoute): String {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return trimmed
        val targetUrl = target.url
        if (!trimmed.contains("://")) {
            val resolved = if (trimmed.startsWith("/")) {
                val basePrefix = targetUrl.encodedPath.trimEnd('/')
                val combined = if (basePrefix.isNotEmpty() && !trimmed.startsWith("$basePrefix/")) {
                    basePrefix + trimmed
                } else {
                    trimmed
                }
                runCatching {
                    targetUrl.newBuilder()
                        .encodedPath(combined.substringBefore('?'))
                        .encodedQuery(trimmed.substringAfter('?', "").ifEmpty { null })
                        .build()
                }.getOrElse { targetUrl.resolve(combined) ?: return trimmed }
            } else {
                targetUrl.resolve(trimmed) ?: return trimmed
            }
            return resolved.toString()
        }
        val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed
        if (ServerAddress.sameOrigin(parsed, targetUrl)) return trimmed
        val source = allRoutes.firstOrNull { ServerAddress.sameOrigin(parsed, it.url) } ?: return trimmed
        val sourcePrefix = source.url.encodedPath.trimEnd('/')
        val targetPrefix = targetUrl.encodedPath.trimEnd('/')
        val path = parsed.encodedPath
        val rewrittenPath = if (path == sourcePrefix || path.startsWith("$sourcePrefix/")) {
            targetPrefix + path.removePrefix(sourcePrefix)
        } else {
            path
        }.ifEmpty { "/" }
        return runCatching {
            targetUrl.newBuilder()
                .encodedPath(rewrittenPath)
                .encodedQuery(parsed.encodedQuery)
                .build()
                .toString()
        }.getOrDefault(trimmed)
    }
}

object SuwayomiAddress {
    fun normalize(input: String, allowHttp: Boolean): HttpUrl {
        val trimmed = input.trim()
        require(trimmed.isNotBlank()) { "Enter your Suwayomi server address." }
        val qualified = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val base = qualified.toHttpUrlOrNull() ?: throw IllegalArgumentException("Enter a valid HTTP or HTTPS address.")
        require(base.username.isEmpty() && base.password.isEmpty()) { "Enter credentials in the fields below, not in the address." }
        require(base.query == null && base.fragment == null) { "Use the Suwayomi base URL without a query or fragment." }
        require(base.isHttps || allowHttp) { "Approve HTTP for this trusted server first." }
        var path = base.encodedPath.trimEnd('/')
        when {
            path.endsWith("/api/graphql") -> path = path.removeSuffix("/api/graphql")
            path.endsWith("/graphql") -> path = path.removeSuffix("/graphql")
        }
        return base.newBuilder().encodedPath(path.ifEmpty { "/" }).build()
    }
}
