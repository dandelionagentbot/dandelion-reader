package app.dandelion.reader.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.dandelion.reader.network.Connection
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** Only the IV and authenticated ciphertext reach disk. Key material never leaves Android Keystore. */
class SecureConnectionStore(context: Context) {
    private val prefs = context.getSharedPreferences("connection.v1", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow<Connection?>(null)
    val connection = mutable.asStateFlow()
    var unreadable = false; private set

    @Synchronized fun load() {
        val saved = prefs.getString("sealed", null) ?: return
        try {
            val bytes = Base64.decode(saved, Base64.NO_WRAP)
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            val json = JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
            mutable.value = Connection(json.getString("endpoint"), json.getString("username"), json.getString("password"),
                json.getBoolean("allowHttp"), json.optString("search").takeIf { it.isNotBlank() })
        } catch (_: Exception) { unreadable = true }
    }

    @Synchronized fun save(connection: Connection) {
        val json = JSONObject().put("endpoint", connection.endpoint).put("username", connection.username)
            .put("password", connection.password).put("allowHttp", connection.allowHttp).put("search", connection.searchTemplate.orEmpty())
        val payload = json.toString().toByteArray(Charsets.UTF_8)
        val sealed = try {
            encrypt(payload)
        } catch (_: GeneralSecurityException) {
            // If the Keystore key was invalidated or corrupted, rotate the alias and retry once.
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(ALIAS) } }
            encrypt(payload)
        }
        check(prefs.edit().putString("sealed", Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()) { "Could not securely save the connection." }
        mutable.value = connection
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
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    companion object { private const val ALIAS = "dandelion.connection.v1" }
}
