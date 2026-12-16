package app.dandelion.reader.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.io.IOException

private val Context.readerPreferences by preferencesDataStore("reader")

data class SyncValidator(
    val etag: String? = null,
    val lastModified: String? = null,
)

data class AppPreferences(
    val mode: ReadingMode = ReadingMode.CONTINUOUS,
    val pageTheme: PageTheme = PageTheme.ORIGINAL,
    val keepAwake: Boolean = true,
    val cropMargins: Boolean = true,
    val syncKey: String = "",
    val lastSync: Long = 0,
    val syncValidators: Map<String, SyncValidator> = emptyMap(),
)

class Preferences(context: Context) {
    private val store = context.readerPreferences
    val values = store.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.map {
        AppPreferences(
            mode = runCatching { ReadingMode.valueOf(it[MODE].orEmpty()) }.getOrDefault(ReadingMode.CONTINUOUS),
            pageTheme = runCatching { PageTheme.valueOf(it[PAGE_THEME].orEmpty()) }.getOrDefault(PageTheme.ORIGINAL),
            keepAwake = it[AWAKE] ?: true,
            cropMargins = it[CROP_MARGINS] ?: true,
            syncKey = it[SYNC_KEY].orEmpty(),
            lastSync = it[SYNC_TIME] ?: 0,
            syncValidators = decodeValidators(it[SYNC_VALIDATORS].orEmpty()),
        )
    }

    suspend fun mode(mode: ReadingMode) { store.edit { it[MODE] = mode.name } }
    suspend fun pageTheme(theme: PageTheme) { store.edit { it[PAGE_THEME] = theme.name } }
    suspend fun keepAwake(value: Boolean) { store.edit { it[AWAKE] = value } }
    suspend fun cropMargins(value: Boolean) { store.edit { it[CROP_MARGINS] = value } }
    suspend fun synced(key: String, validator: SyncValidator? = null) {
        store.edit { prefs ->
            prefs[SYNC_KEY] = key
            prefs[SYNC_TIME] = System.currentTimeMillis()
            if (validator != null) {
                val map = decodeValidators(prefs[SYNC_VALIDATORS].orEmpty()).toMutableMap()
                if (validator.etag.isNullOrBlank() && validator.lastModified.isNullOrBlank()) map.remove(key)
                else map[key] = validator
                prefs[SYNC_VALIDATORS] = encodeValidators(map)
            }
        }
    }
    suspend fun clearValidator(key: String) {
        store.edit { prefs ->
            val map = decodeValidators(prefs[SYNC_VALIDATORS].orEmpty()).toMutableMap()
            if (map.remove(key) != null) prefs[SYNC_VALIDATORS] = encodeValidators(map)
        }
    }

    companion object {
        private val MODE = stringPreferencesKey("mode")
        private val PAGE_THEME = stringPreferencesKey("page_theme")
        private val AWAKE = booleanPreferencesKey("keep_awake")
        private val CROP_MARGINS = booleanPreferencesKey("crop_margins")
        private val SYNC_KEY = stringPreferencesKey("sync_key")
        private val SYNC_TIME = longPreferencesKey("sync_time")
        private val SYNC_VALIDATORS = stringPreferencesKey("sync_validators")

        internal fun encodeValidators(map: Map<String, SyncValidator>): String {
            val root = JSONObject()
            for ((key, v) in map) {
                val obj = JSONObject()
                if (!v.etag.isNullOrBlank()) obj.put("etag", v.etag)
                if (!v.lastModified.isNullOrBlank()) obj.put("lastModified", v.lastModified)
                root.put(key, obj)
            }
            return root.toString()
        }

        internal fun decodeValidators(raw: String): Map<String, SyncValidator> {
            if (raw.isBlank()) return emptyMap()
            return runCatching {
                val root = JSONObject(raw)
                val out = HashMap<String, SyncValidator>()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = root.optJSONObject(key) ?: continue
                    val etag = obj.optString("etag").takeIf { it.isNotBlank() }
                    val lastModified = obj.optString("lastModified").takeIf { it.isNotBlank() }
                    if (etag != null || lastModified != null) out[key] = SyncValidator(etag, lastModified)
                }
                out
            }.getOrDefault(emptyMap())
        }
    }
}
