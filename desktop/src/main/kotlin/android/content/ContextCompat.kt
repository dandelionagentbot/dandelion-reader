package android.content

import android.content.res.AssetManager
import android.content.res.Resources
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

abstract class Context {
    abstract fun getSharedPreferences(name: String, mode: Int): SharedPreferences
    abstract fun getCacheDir(): File
    abstract fun getFilesDir(): File
    open fun getExternalFilesDir(type: String?): File? = getFilesDir()
    open fun getPackageName(): String = "app.dandelion.reader.desktop"
    open fun getApplicationContext(): Context = this
    open fun getResources(): Resources = Resources.getSystem()
    open fun getAssets(): AssetManager = AssetManager()
    open fun startActivity(intent: Intent) {}
    open fun getString(resId: Int): String = ""
    open fun getClassLoader(): ClassLoader = Context::class.java.classLoader

    companion object {
        const val MODE_PRIVATE: Int = 0
    }
}

open class ContextWrapper(private var base: Context?) : Context() {
    open fun attachBaseContext(base: Context?) {
        this.base = base
    }

    fun getBaseContext(): Context? = base

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        requireNotNull(base).getSharedPreferences(name, mode)

    override fun getCacheDir(): File = requireNotNull(base).getCacheDir()
    override fun getFilesDir(): File = requireNotNull(base).getFilesDir()
    override fun getExternalFilesDir(type: String?): File? = base?.getExternalFilesDir(type)
    override fun getPackageName(): String = base?.getPackageName() ?: super.getPackageName()
    override fun getApplicationContext(): Context = base?.getApplicationContext() ?: this
    override fun getResources(): Resources = base?.getResources() ?: super.getResources()
    override fun getAssets(): AssetManager = base?.getAssets() ?: super.getAssets()
}

interface SharedPreferences {
    fun getAll(): Map<String, *>
    fun getString(key: String, defValue: String?): String?
    fun getStringSet(key: String, defValues: Set<String>?): Set<String>?
    fun getInt(key: String, defValue: Int): Int
    fun getLong(key: String, defValue: Long): Long
    fun getFloat(key: String, defValue: Float): Float
    fun getBoolean(key: String, defValue: Boolean): Boolean
    fun contains(key: String): Boolean
    fun edit(): Editor
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putStringSet(key: String, values: Set<String>?): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putFloat(key: String, value: Float): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun commit(): Boolean
        fun apply()
    }

    fun interface OnSharedPreferenceChangeListener {
        fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?)
    }
}

class JsonFileSharedPreferences(private val file: File) : SharedPreferences {
    private val lock = Any()
    private val values = ConcurrentHashMap<String, Any>()
    private val listeners = ConcurrentHashMap.newKeySet<SharedPreferences.OnSharedPreferenceChangeListener>()

    init {
        loadFromDisk()
    }

    private fun loadFromDisk() {
        if (!file.isFile) return
        runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            for (key in root.keys()) {
                val entry = root.optJSONObject(key) ?: continue
                when (entry.optString("t")) {
                    "s" -> values[key] = entry.optString("v")
                    "i" -> values[key] = entry.optInt("v")
                    "l" -> values[key] = entry.optLong("v")
                    "f" -> values[key] = entry.optDouble("v").toFloat()
                    "b" -> values[key] = entry.optBoolean("v")
                    "ss" -> {
                        val arr = entry.optJSONArray("v") ?: JSONArray()
                        val set = LinkedHashSet<String>()
                        for (idx in 0 until arr.length()) set += arr.optString(idx)
                        values[key] = set
                    }
                }
            }
        }
    }

    private fun persist() {
        runCatching {
            file.parentFile?.mkdirs()
            val root = JSONObject()
            for ((k, v) in values) {
                val entry = JSONObject()
                when (v) {
                    is String -> entry.put("t", "s").put("v", v)
                    is Int -> entry.put("t", "i").put("v", v)
                    is Long -> entry.put("t", "l").put("v", v)
                    is Float -> entry.put("t", "f").put("v", v.toDouble())
                    is Boolean -> entry.put("t", "b").put("v", v)
                    is Set<*> -> entry.put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
                    else -> continue
                }
                root.put(k, entry)
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    override fun getAll(): Map<String, *> = HashMap(values)

    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
        (values[key] as? Set<String>)?.let(::LinkedHashSet) ?: defValues

    override fun getInt(key: String, defValue: Int): Int = (values[key] as? Number)?.toInt() ?: defValue
    override fun getLong(key: String, defValue: Long): Long = (values[key] as? Number)?.toLong() ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = (values[key] as? Number)?.toFloat() ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, Any?>()
        private var clearAll = false

        override fun putString(key: String, value: String?) = apply { pending[key] = value }
        override fun putStringSet(key: String, values: Set<String>?) = apply { pending[key] = values?.let(::LinkedHashSet) }
        override fun putInt(key: String, value: Int) = apply { pending[key] = value }
        override fun putLong(key: String, value: Long) = apply { pending[key] = value }
        override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
        override fun remove(key: String) = apply { pending[key] = null }
        override fun clear() = apply { clearAll = true }

        override fun commit(): Boolean {
            val changedKeys = ArrayList<String>()
            synchronized(lock) {
                if (clearAll) {
                    changedKeys += values.keys
                    values.clear()
                }
                for ((k, v) in pending) {
                    if (v == null) values.remove(k) else values[k] = v
                    changedKeys += k
                }
                persist()
            }
            for (k in changedKeys) {
                for (l in listeners) runCatching { l.onSharedPreferenceChanged(this@JsonFileSharedPreferences, k) }
            }
            return true
        }

        override fun apply() {
            commit()
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners.add(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners.remove(listener)
    }
}

class Intent(private var action: String? = null, private var data: Uri? = null) {
    private val extras = LinkedHashMap<String, Any?>()
    private var flags: Int = 0

    constructor() : this(null, null)
    constructor(action: String) : this(action, null)

    fun getAction(): String? = action
    fun setAction(action: String?): Intent = apply { this.action = action }
    fun getData(): Uri? = data
    fun setData(data: Uri?): Intent = apply { this.data = data }
    fun putExtra(name: String, value: String?): Intent = apply { extras[name] = value }
    fun putExtra(name: String, value: Int): Intent = apply { extras[name] = value }
    fun putExtra(name: String, value: Boolean): Intent = apply { extras[name] = value }
    fun putExtra(name: String, value: Long): Intent = apply { extras[name] = value }
    fun getStringExtra(name: String): String? = extras[name] as? String
    fun setFlags(flags: Int): Intent = apply { this.flags = flags }
    fun addFlags(flags: Int): Intent = apply { this.flags = this.flags or flags }

    companion object {
        const val ACTION_VIEW = "android.intent.action.VIEW"
        const val FLAG_ACTIVITY_NEW_TASK = 0x10000000
    }
}

open class ActivityNotFoundException(message: String? = null) : RuntimeException(message)
