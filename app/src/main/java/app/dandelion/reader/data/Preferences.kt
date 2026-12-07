package app.dandelion.reader.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.readerPreferences by preferencesDataStore("reader")
data class AppPreferences(
    val mode: ReadingMode = ReadingMode.CONTINUOUS,
    val keepAwake: Boolean = true,
    val cropMargins: Boolean = true,
    val syncKey: String = "",
    val lastSync: Long = 0,
)

class Preferences(context: Context) {
    private val store = context.readerPreferences
    val values = store.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.map {
        AppPreferences(
            mode = runCatching { ReadingMode.valueOf(it[MODE].orEmpty()) }.getOrDefault(ReadingMode.CONTINUOUS),
            keepAwake = it[AWAKE] ?: true,
            cropMargins = it[CROP_MARGINS] ?: true,
            syncKey = it[SYNC_KEY].orEmpty(),
            lastSync = it[SYNC_TIME] ?: 0,
        )
    }
    suspend fun mode(mode: ReadingMode) { store.edit { it[MODE] = mode.name } }
    suspend fun keepAwake(value: Boolean) { store.edit { it[AWAKE] = value } }
    suspend fun cropMargins(value: Boolean) { store.edit { it[CROP_MARGINS] = value } }
    suspend fun synced(key: String) { store.edit { it[SYNC_KEY] = key; it[SYNC_TIME] = System.currentTimeMillis() } }
    companion object {
        private val MODE = stringPreferencesKey("mode")
        private val AWAKE = booleanPreferencesKey("keep_awake")
        private val CROP_MARGINS = booleanPreferencesKey("crop_margins")
        private val SYNC_KEY = stringPreferencesKey("sync_key")
        private val SYNC_TIME = longPreferencesKey("sync_time")
    }
}
