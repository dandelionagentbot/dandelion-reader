package app.dandelion.reader.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.dandelion.reader.ai.OpenRouterConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object OpenRouterConfigCodec {
    fun encode(config: OpenRouterConfig): String = JSONObject()
        .put("v", 1)
        .put("apiKey", config.apiKey.trim())
        .put("modelSlug", config.modelSlug.trim())
        .put("modelName", config.modelName.trim())
        .toString()

    fun decode(raw: String): OpenRouterConfig {
        val json = JSONObject(raw)
        return OpenRouterConfig(
            apiKey = json.optString("apiKey").trim(),
            modelSlug = json.optString("modelSlug").trim(),
            modelName = json.optString("modelName").trim(),
        )
    }
}

/** Keystore-backed AES/GCM local storage for the OpenRouter API key and selected model slug. */
class SecureOpenRouterStore(context: Context) {
    private val prefs = context.getSharedPreferences("openrouter.v1", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(OpenRouterConfig())
    val config = mutable.asStateFlow()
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
            val decoded = OpenRouterConfigCodec.decode(
                String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8),
            )
            mutable.value = decoded
            unreadable = false
        } catch (_: Exception) {
            unreadable = true
        }
    }

    @Synchronized
    fun save(config: OpenRouterConfig) {
        val cleaned = OpenRouterConfig(
            apiKey = config.apiKey.trim(),
            modelSlug = config.modelSlug.trim(),
            modelName = config.modelName.trim(),
        )
        if (cleaned.apiKey.isEmpty() && cleaned.modelSlug.isEmpty()) {
            clear()
            return
        }
        val payload = OpenRouterConfigCodec.encode(cleaned).toByteArray(Charsets.UTF_8)
        val sealed = try {
            encrypt(payload)
        } catch (_: GeneralSecurityException) {
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(ALIAS) } }
            encrypt(payload)
        }
        check(prefs.edit().putString("sealed", Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()) {
            "Could not securely save OpenRouter settings."
        }
        mutable.value = cleaned
        unreadable = false
    }

    @Synchronized
    fun clear() {
        check(prefs.edit().remove("sealed").commit()) {
            "Could not remove OpenRouter settings."
        }
        mutable.value = OpenRouterConfig()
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
        private const val ALIAS = "dandelion.openrouter.v1"
    }
}
