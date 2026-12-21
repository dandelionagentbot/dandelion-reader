package app.dandelion.reader.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.dandelion.reader.network.ServerRoute
import app.dandelion.reader.network.ShelfmarkConnection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object ShelfmarkConnectionCodec {
    fun encode(connection: ShelfmarkConnection): String {
        val routesArray = JSONArray()
        for (route in connection.allRoutes) {
            routesArray.put(
                JSONObject()
                    .put("endpoint", route.endpoint)
                    .put("allowHttp", route.allowHttp),
            )
        }
        return JSONObject()
            .put("v", 2)
            .put("endpoint", connection.normalizedEndpoint)
            .put("apiKey", connection.apiKey)
            .put("allowHttp", connection.allowHttp)
            .put("name", connection.name)
            .put("routes", routesArray)
            .toString()
    }

    fun decode(raw: String): ShelfmarkConnection {
        val json = JSONObject(raw)
        val endpoint = json.getString("endpoint").trimEnd('/')
        require(endpoint.isNotBlank()) { "Missing Shelfmark endpoint." }
        val allowHttp = json.optBoolean("allowHttp", false)
        val routesArray = json.optJSONArray("routes")
        val routes = if (routesArray != null && routesArray.length() > 0) {
            List(routesArray.length()) { idx ->
                val r = routesArray.getJSONObject(idx)
                ServerRoute(
                    endpoint = r.getString("endpoint").trimEnd('/'),
                    allowHttp = r.optBoolean("allowHttp", false),
                )
            }
        } else {
            listOf(ServerRoute(endpoint, allowHttp))
        }
        return ShelfmarkConnection(
            endpoint = endpoint,
            apiKey = json.optString("apiKey"),
            allowHttp = allowHttp,
            name = json.optString("name"),
            routes = routes,
        )
    }
}

/** Keystore-backed AES/GCM storage for the Shelfmark server URL and API key. */
class SecureShelfmarkStore(context: Context) {
    private val prefs = context.getSharedPreferences("shelfmark.v1", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow<ShelfmarkConnection?>(null)
    val connection = mutable.asStateFlow()
    var unreadable = false
        private set

    @Synchronized
    fun load() {
        val saved = prefs.getString("sealed", null) ?: return
        try {
            val bytes = Base64.decode(saved, Base64.NO_WRAP)
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            val decoded = ShelfmarkConnectionCodec.decode(
                String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8),
            )
            mutable.value = decoded
            unreadable = false
        } catch (_: Exception) {
            unreadable = true
        }
    }

    @Synchronized
    fun save(connection: ShelfmarkConnection) {
        val payload = ShelfmarkConnectionCodec.encode(connection).toByteArray(Charsets.UTF_8)
        val sealed = try {
            encrypt(payload)
        } catch (_: GeneralSecurityException) {
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(ALIAS) } }
            encrypt(payload)
        }
        check(prefs.edit().putString("sealed", Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()) {
            "Could not securely save the Shelfmark connection."
        }
        mutable.value = connection
        unreadable = false
    }

    @Synchronized
    fun clear() {
        check(prefs.edit().remove("sealed").commit()) {
            "Could not remove the saved Shelfmark connection."
        }
        mutable.value = null
        unreadable = false
    }

    private fun encrypt(payload: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(payload)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
        }.generateKey()
    }

    companion object {
        private const val ALIAS = "dandelion.shelfmark.v1"
    }
}
