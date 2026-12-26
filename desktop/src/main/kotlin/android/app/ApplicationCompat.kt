package android.app

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.JsonFileSharedPreferences
import android.content.SharedPreferences
import android.os.Bundle
import java.io.File
import java.util.concurrent.ConcurrentHashMap

open class Application(base: Context? = null) : ContextWrapper(base) {
    constructor() : this(null)

    open fun onCreate() {}
}

open class Activity(base: Context? = null) : ContextWrapper(base) {
    constructor() : this(null)

    private var intent: Intent? = null

    open fun onCreate(savedInstanceState: Bundle?) {}
    open fun getIntent(): Intent? = intent
    open fun setIntent(newIntent: Intent?) {
        intent = newIntent
    }
    open fun finish() {}
}

/**
 * Concrete desktop [Context] storing extension [SharedPreferences], files, and HTTP caches
 * inside Dandelion Reader's `appDataDir/local_manga/`.
 */
class DesktopAndroidContext(rootDir: File) : Context() {
    private val filesDirectory = File(rootDir, "files").apply { mkdirs() }
    private val cacheDirectory = File(rootDir, "cache").apply { mkdirs() }
    private val prefsDirectory = File(rootDir, "prefs").apply { mkdirs() }
    private val prefsCache = ConcurrentHashMap<String, SharedPreferences>()

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return prefsCache.computeIfAbsent(safeName) {
            JsonFileSharedPreferences(File(prefsDirectory, "$safeName.json"))
        }
    }

    override fun getCacheDir(): File = cacheDirectory
    override fun getFilesDir(): File = filesDirectory
}
