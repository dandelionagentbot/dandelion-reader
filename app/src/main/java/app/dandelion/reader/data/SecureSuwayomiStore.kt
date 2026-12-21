package app.dandelion.reader.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.dandelion.reader.network.ServerRoute
import app.dandelion.reader.network.SuwayomiAuthMode
import app.dandelion.reader.network.SuwayomiConnection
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

internal data class StoredSuwayomiCatalog(
    val activeId: String?,
    val servers: List<SuwayomiConnection>,
) {
    val active: SuwayomiConnection? get() = servers.firstOrNull { it.id == activeId } ?: servers.firstOrNull()
}

internal object SuwayomiConnectionCodec {
    fun encode(catalog: StoredSuwayomiCatalog): String {
        val array = JSONArray()
        for (server in catalog.servers) {
            val routesArray = JSONArray()
            for (route in server.allRoutes) {
                routesArray.put(
                    JSONObject()
                        .put("endpoint", route.endpoint)
                        .put("allowHttp", route.allowHttp),
                )
            }
            array.put(
                JSONObject()
                    .put("id", server.id)
                    .put("name", server.name)
                    .put("endpoint", server.endpoint)
                    .put("authMode", server.authMode.name)
                    .put("username", server.username)
                    .put("password", server.password)
                    .put("bearerToken", server.bearerToken)
                    .put("refreshToken", server.refreshToken)
                    .put("allowHttp", server.allowHttp)
                    .put("routes", routesArray),
            )
        }
        return JSONObject()
            .put("v", 1)
            .put("activeId", catalog.activeId.orEmpty())
            .put("servers", array)
            .toString()
    }

    fun decode(raw: String): StoredSuwayomiCatalog {
        val json = JSONObject(raw)
        val serversArray = json.optJSONArray("servers") ?: JSONArray()
        val servers = ArrayList<SuwayomiConnection>(serversArray.length())
        for (i in 0 until serversArray.length()) {
            val item = serversArray.getJSONObject(i)
            val endpoint = item.getString("endpoint").trimEnd('/')
            val allowHttp = item.optBoolean("allowHttp", false)
            val routesArray = item.optJSONArray("routes")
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
            val authMode = runCatching {
                SuwayomiAuthMode.valueOf(item.optString("authMode", SuwayomiAuthMode.NONE.name))
            }.getOrDefault(SuwayomiAuthMode.NONE)
            val id = item.optString("id").ifBlank { stableHash("suwayomi:$endpoint") }
            servers += SuwayomiConnection(
                endpoint = endpoint,
                authMode = authMode,
                username = item.optString("username"),
                password = item.optString("password"),
                bearerToken = item.optString("bearerToken"),
                refreshToken = item.optString("refreshToken"),
                allowHttp = allowHttp,
                id = id,
                name = item.optString("name"),
                routes = routes,
            )
        }
        val activeId = json.optString("activeId").takeIf { it.isNotBlank() } ?: servers.firstOrNull()?.id
        return StoredSuwayomiCatalog(activeId, servers)
    }
}

/**
 * Android Keystore-backed encrypted store for Suwayomi-Server connections & tokens.
 * Separate from Calibre-Web's `connection.v1` so both modes operate independently.
 */
class SecureSuwayomiStore(context: Context) {
    private val prefs = context.getSharedPreferences("suwayomi.connection.v1", Context.MODE_PRIVATE)
    private val mutableServers = MutableStateFlow<List<SuwayomiConnection>>(emptyList())
    private val mutable = MutableStateFlow<SuwayomiConnection?>(null)
    val servers = mutableServers.asStateFlow()
    val connection = mutable.asStateFlow()
    var unreadable = false; private set

    @Synchronized fun load() {
        val saved = prefs.getString("sealed", null) ?: return
        try {
            val bytes = Base64.decode(saved, Base64.NO_WRAP)
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            val catalog = SuwayomiConnectionCodec.decode(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
            mutableServers.value = catalog.servers
            mutable.value = catalog.active
            unreadable = false
        } catch (_: Exception) {
            unreadable = true
        }
    }

    @Synchronized fun save(connection: SuwayomiConnection) {
        val existing = mutableServers.value
        val updated = if (existing.any { it.id == connection.id }) {
            existing.map { if (it.id == connection.id) connection else it }
        } else {
            existing + connection
        }
        persist(StoredSuwayomiCatalog(connection.id, updated))
    }

    @Synchronized fun select(serverId: String) {
        val existing = mutableServers.value
        val chosen = existing.firstOrNull { it.id == serverId } ?: return
        persist(StoredSuwayomiCatalog(chosen.id, existing))
    }

    @Synchronized fun updateActiveRoute(serverId: String, route: ServerRoute) {
        val existing = mutableServers.value
        val target = existing.firstOrNull { it.id == serverId } ?: return
        val updatedServer = target.withRoute(route)
        if (updatedServer.endpoint == target.endpoint && updatedServer.allowHttp == target.allowHttp) return
        val updated = existing.map { if (it.id == serverId) updatedServer else it }
        val activeId = mutable.value?.id ?: serverId
        persist(StoredSuwayomiCatalog(activeId, updated))
    }

    @Synchronized fun updateTokens(serverId: String, accessToken: String, refreshToken: String) {
        val existing = mutableServers.value
        val target = existing.firstOrNull { it.id == serverId } ?: return
        if (target.bearerToken == accessToken && target.refreshToken == refreshToken) return
        val updatedServer = target.withTokens(accessToken, refreshToken)
        val updated = existing.map { if (it.id == serverId) updatedServer else it }
        val activeId = mutable.value?.id ?: serverId
        persist(StoredSuwayomiCatalog(activeId, updated))
    }

    @Synchronized internal fun setInMemoryForTest(connection: SuwayomiConnection) {
        mutableServers.value = listOf(connection)
        mutable.value = connection
        unreadable = false
    }

    @Synchronized fun remove(serverId: String) {
        val remaining = mutableServers.value.filterNot { it.id == serverId }
        val nextActive = if (mutable.value?.id == serverId) remaining.firstOrNull()?.id else mutable.value?.id
        if (remaining.isEmpty()) {
            check(prefs.edit().remove("sealed").commit()) { "Could not remove saved Suwayomi connections." }
            mutableServers.value = emptyList()
            mutable.value = null
            unreadable = false
        } else {
            persist(StoredSuwayomiCatalog(nextActive, remaining))
        }
    }

    private fun persist(catalog: StoredSuwayomiCatalog) {
        val payload = SuwayomiConnectionCodec.encode(catalog).toByteArray(Charsets.UTF_8)
        val sealed = try {
            encrypt(payload)
        } catch (_: GeneralSecurityException) {
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(ALIAS) } }
            encrypt(payload)
        }
        check(prefs.edit().putString("sealed", Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()) {
            "Could not securely save the Suwayomi connection."
        }
        mutableServers.value = catalog.servers
        mutable.value = catalog.active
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
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
        }.generateKey()
    }

    companion object {
        private const val ALIAS = "dandelion.suwayomi.v1"
    }
}
