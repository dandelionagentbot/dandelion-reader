package android.webkit

import android.content.Context
import android.net.Uri
import android.view.View
import java.io.InputStream
import java.util.Locale

fun interface ValueCallback<T> {
    fun onReceiveValue(value: T)
}

interface WebResourceRequest {
    fun getUrl(): Uri
    fun isForMainFrame(): Boolean = true
    fun hasGesture(): Boolean = false
    fun getMethod(): String = "GET"
    fun getRequestHeaders(): Map<String, String> = emptyMap()
}

open class WebResourceResponse @JvmOverloads constructor(
    private var mimeType: String? = null,
    private var encoding: String? = null,
    private var statusCode: Int = 200,
    private var reasonPhrase: String = "OK",
    private var responseHeaders: Map<String, String> = emptyMap(),
    private var data: InputStream? = null,
) {
    fun getMimeType(): String? = mimeType
    fun getEncoding(): String? = encoding
    fun getStatusCode(): Int = statusCode
    fun getReasonPhrase(): String = reasonPhrase
    fun getResponseHeaders(): Map<String, String> = responseHeaders
    fun getData(): InputStream? = data
}

class ConsoleMessage(
    private val message: String = "",
    private val sourceId: String = "",
    private val lineNumber: Int = 0,
    private val level: MessageLevel = MessageLevel.LOG,
) {
    enum class MessageLevel { TIP, LOG, WARNING, ERROR, DEBUG }
    fun message(): String = message
    fun sourceId(): String = sourceId
    fun lineNumber(): Int = lineNumber
    fun messageLevel(): MessageLevel = level
}

abstract class RenderProcessGoneDetail {
    abstract fun didCrash(): Boolean
    open fun rendererPriorityAtExit(): Int = 0
}

open class WebSettings {
    private var jsEnabled = false
    private var domStorageEnabled = false
    private var loadWithOverviewMode = false
    private var useWideViewPort = false
    private var blockNetworkImage = false
    private var mixedContentMode = 0
    private var userAgentString: String? = null

    fun getJavaScriptEnabled(): Boolean = jsEnabled
    fun setJavaScriptEnabled(flag: Boolean) { jsEnabled = flag }
    fun getDomStorageEnabled(): Boolean = domStorageEnabled
    fun setDomStorageEnabled(flag: Boolean) { domStorageEnabled = flag }
    fun getLoadWithOverviewMode(): Boolean = loadWithOverviewMode
    fun setLoadWithOverviewMode(overview: Boolean) { loadWithOverviewMode = overview }
    fun getUseWideViewPort(): Boolean = useWideViewPort
    fun setUseWideViewPort(use: Boolean) { useWideViewPort = use }
    fun getBlockNetworkImage(): Boolean = blockNetworkImage
    fun setBlockNetworkImage(flag: Boolean) { blockNetworkImage = flag }
    fun getMixedContentMode(): Int = mixedContentMode
    fun setMixedContentMode(mode: Int) { mixedContentMode = mode }
    fun getUserAgentString(): String? = userAgentString
    fun setUserAgentString(ua: String?) { userAgentString = ua }
}

open class WebViewClient {
    open fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? = null
    open fun onPageFinished(view: WebView?, url: String?) {}
    open fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean = false
}

open class WebChromeClient {
    open fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = false
}

open class WebView(context: Context) : View(context) {
    private val settings = WebSettings()
    private var client: WebViewClient? = null
    private var chromeClient: WebChromeClient? = null

    fun getSettings(): WebSettings = settings
    fun setWebViewClient(client: WebViewClient?) { this.client = client }
    fun setWebChromeClient(client: WebChromeClient?) { this.chromeClient = client }
    fun addJavascriptInterface(obj: Any, name: String) {}
    fun loadUrl(url: String) {}
    fun loadUrl(url: String, additionalHttpHeaders: Map<String, String>) {}
    fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
        resultCallback?.onReceiveValue("null")
    }
    fun stopLoading() {}
    fun destroy() {}

    companion object {
        @JvmStatic
        fun getWebViewClassLoader(): ClassLoader = WebView::class.java.classLoader
    }
}

class MimeTypeMap private constructor() {
    private val extToMime = mapOf(
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "avif" to "image/avif",
        "bmp" to "image/bmp",
        "svg" to "image/svg+xml",
        "json" to "application/json",
        "html" to "text/html",
        "xml" to "application/xml",
        "txt" to "text/plain",
        "pdf" to "application/pdf",
    )

    fun getMimeTypeFromExtension(extension: String?): String? =
        extension?.lowercase(Locale.ROOT)?.let { extToMime[it] }

    fun getExtensionFromMimeType(mimeType: String?): String? =
        extToMime.entries.firstOrNull { it.value.equals(mimeType, ignoreCase = true) }?.key

    companion object {
        private val singleton = MimeTypeMap()

        @JvmStatic
        fun getSingleton(): MimeTypeMap = singleton

        @JvmStatic
        fun getFileExtensionFromUrl(url: String?): String {
            if (url.isNullOrBlank()) return ""
            val clean = url.substringBefore('#').substringBefore('?')
            val filename = clean.substringAfterLast('/')
            val dot = filename.lastIndexOf('.')
            return if (dot >= 0 && dot < filename.lastIndex) filename.substring(dot + 1) else ""
        }
    }
}

open class CookieManager {
    open fun getCookie(url: String?): String? = null
    open fun setCookie(url: String?, value: String?) {}
    open fun removeAllCookies(callback: ValueCallback<Boolean>?) { callback?.onReceiveValue(true) }
    open fun flush() {}

    companion object {
        private val instance = CookieManager()

        @JvmStatic
        fun getInstance(): CookieManager = instance
    }
}
