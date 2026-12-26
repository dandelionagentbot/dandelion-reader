package android.os

import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object Build {
    const val MODEL: String = "Desktop"
    const val MANUFACTURER: String = "Dandelion"
    const val DEVICE: String = "Desktop"
    const val BRAND: String = "Dandelion"
    const val PRODUCT: String = "Dandelion"

    @JvmField
    val SUPPORTED_ABIS: Array<String> = arrayOf("x86_64")

    object VERSION {
        const val SDK_INT: Int = 34
        const val RELEASE: String = "14"
    }
}

class Bundle {
    private val map = LinkedHashMap<String, Any?>()
    fun putString(key: String, value: String?) { map[key] = value }
    fun getString(key: String): String? = map[key] as? String
    fun putInt(key: String, value: Int) { map[key] = value }
    fun getInt(key: String, defaultValue: Int = 0): Int = (map[key] as? Int) ?: defaultValue
    fun putBoolean(key: String, value: Boolean) { map[key] = value }
    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean = (map[key] as? Boolean) ?: defaultValue
    fun containsKey(key: String): Boolean = map.containsKey(key)
}

object SystemClock {
    private val bootNanos = System.nanoTime()

    @JvmStatic
    fun elapsedRealtime(): Long = (System.nanoTime() - bootNanos) / 1_000_000L

    @JvmStatic
    fun uptimeMillis(): Long = elapsedRealtime()

    @JvmStatic
    fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}

class LocaleList(private val locales: Array<Locale>) {
    fun size(): Int = locales.size
    fun get(index: Int): Locale = locales[index]
    fun isEmpty(): Boolean = locales.isEmpty()

    companion object {
        @JvmStatic
        fun getDefault(): LocaleList = LocaleList(arrayOf(Locale.getDefault()))
    }
}

class Looper private constructor() {
    companion object {
        private val main = Looper()

        @JvmStatic
        fun getMainLooper(): Looper = main

        @JvmStatic
        fun myLooper(): Looper? = null
    }
}

open class Handler @JvmOverloads constructor(private val looper: Looper = Looper.getMainLooper()) {
    fun post(r: Runnable): Boolean {
        executor.execute(r)
        return true
    }

    fun postDelayed(r: Runnable, delayMillis: Long): Boolean {
        executor.schedule(r, delayMillis.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        return true
    }

    companion object {
        private val executor = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "dandelion-compat-handler").apply { isDaemon = true }
        }
    }
}
