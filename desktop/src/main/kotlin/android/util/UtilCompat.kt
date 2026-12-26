package android.util

import java.util.Base64 as JBase64

object Base64 {
    const val DEFAULT = 0
    const val NO_PADDING = 1
    const val NO_WRAP = 2
    const val CRLF = 4
    const val URL_SAFE = 8
    const val NO_CLOSE = 16

    @JvmStatic
    fun decode(str: String, flags: Int): ByteArray = decode(str.toByteArray(Charsets.UTF_8), flags)

    @JvmStatic
    fun decode(input: ByteArray, flags: Int): ByteArray {
        val cleaned = String(input, Charsets.UTF_8).replace(Regex("\\s+"), "")
        val decoder = if ((flags and URL_SAFE) != 0) JBase64.getUrlDecoder() else JBase64.getDecoder()
        return decoder.decode(cleaned)
    }

    @JvmStatic
    fun encode(input: ByteArray, flags: Int): ByteArray = encodeToString(input, flags).toByteArray(Charsets.US_ASCII)

    @JvmStatic
    fun encodeToString(input: ByteArray, flags: Int): String {
        var encoder = if ((flags and URL_SAFE) != 0) JBase64.getUrlEncoder() else JBase64.getEncoder()
        if ((flags and NO_PADDING) != 0) encoder = encoder.withoutPadding()
        return encoder.encodeToString(input)
    }
}

object Log {
    const val VERBOSE = 2
    const val DEBUG = 3
    const val INFO = 4
    const val WARN = 5
    const val ERROR = 6
    const val ASSERT = 7

    @JvmStatic fun v(tag: String?, msg: String?): Int = 0
    @JvmStatic fun v(tag: String?, msg: String?, tr: Throwable?): Int = 0
    @JvmStatic fun d(tag: String?, msg: String?): Int = 0
    @JvmStatic fun d(tag: String?, msg: String?, tr: Throwable?): Int = 0
    @JvmStatic fun i(tag: String?, msg: String?): Int = 0
    @JvmStatic fun i(tag: String?, msg: String?, tr: Throwable?): Int = 0
    @JvmStatic fun w(tag: String?, msg: String?): Int = 0
    @JvmStatic fun w(tag: String?, msg: String?, tr: Throwable?): Int = 0
    @JvmStatic fun w(tag: String?, tr: Throwable?): Int = 0
    @JvmStatic fun e(tag: String?, msg: String?): Int = 0
    @JvmStatic fun e(tag: String?, msg: String?, tr: Throwable?): Int = 0
    @JvmStatic fun wtf(tag: String?, msg: String?): Int = 0
    @JvmStatic fun wtf(tag: String?, tr: Throwable?): Int = 0
    @JvmStatic fun isLoggable(tag: String?, level: Int): Boolean = false
}

class DisplayMetrics {
    @JvmField var density: Float = 1.0f
    @JvmField var densityDpi: Int = 160
    @JvmField var scaledDensity: Float = 1.0f
    @JvmField var widthPixels: Int = 1440
    @JvmField var heightPixels: Int = 900
    @JvmField var xdpi: Float = 160f
    @JvmField var ydpi: Float = 160f
}
