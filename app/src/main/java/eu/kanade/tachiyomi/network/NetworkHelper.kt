package eu.kanade.tachiyomi.network

import android.content.Context
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import okhttp3.Cache
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class DandelionCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val now = System.currentTimeMillis()
        for (cookie in cookies) {
            val domainKey = cookie.domain.lowercase()
            val list = store.computeIfAbsent(domainKey) { mutableListOf() }
            synchronized(list) {
                list.removeAll { it.name == cookie.name && it.path == cookie.path && it.domain == cookie.domain }
                if (cookie.expiresAt > now) {
                    list.add(cookie)
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val host = url.host.lowercase()
        val matched = ArrayList<Cookie>()
        for ((domain, list) in store) {
            if (host == domain || host.endsWith(".$domain")) {
                synchronized(list) {
                    list.removeAll { it.expiresAt <= now }
                    for (cookie in list) {
                        if (cookie.matches(url)) matched += cookie
                    }
                }
            }
        }
        return matched
    }

    fun get(url: HttpUrl): List<Cookie> = loadForRequest(url)

    fun removeAll() {
        store.clear()
    }
}

class NetworkHelper(
    private val context: Context,
    private val userAgent: String = DEFAULT_USER_AGENT,
) {
    val cookieJar: DandelionCookieJar = DandelionCookieJar()

    val client: OkHttpClient by lazy {
        val cacheDir = runCatching { File(context.getCacheDir(), "local_manga_http_cache") }
            .getOrElse { File(System.getProperty("java.io.tmpdir", "."), "dandelion_manga_http_cache") }
        cacheDir.mkdirs()
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(2, TimeUnit.MINUTES)
            .cache(Cache(cacheDir, 10L * 1024 * 1024))
            .addInterceptor(UncaughtExceptionInterceptor())
            .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
            .addInterceptor(CloudflareInterceptor())
            .build()
    }

    @Deprecated("The regular client handles Cloudflare by default")
    @Suppress("UNUSED")
    val cloudflareClient: OkHttpClient get() = client

    fun defaultUserAgentProvider(): String = userAgent.trim()

    companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
