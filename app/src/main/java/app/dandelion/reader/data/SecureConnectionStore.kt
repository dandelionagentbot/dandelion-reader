package app.dandelion.reader.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.dandelion.reader.network.Connection
import app.dandelion.reader.network.ServerRoute
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class StoredServerCatalog(val activeId: String?, val servers: List<Connection>) {
    val active: Connection? get() = servers.firstOrNull { it.id == activeId } ?: servers.firstOrNull()
}

internal object ConnectionCodec {
    fun encode(catalog: StoredServerCatalog): String {
        val array = JSONArray()
        for (server in catalog.servers) {
            val routesArray = JSONArray()
            for (route in server.allRoutes) {
                routesArray.put(
                    JSONObject()
                        .put("endpoint", route.endpoint)
                        .put("allowHttp", route.allowHttp)
                        .put("search", route.searchTemplate.orEmpty()),
                )
            }
            array.put(
                JSONObject()
                    .put("id", server.id)
                    .put("name", server.name)
                    .put("endpoint", server.endpoint)
                    .put("username", server.username)
                    .put("password", server.password)
                    .put("allowHttp", server.allowHttp)
                    .put("search", server.searchTemplate.orEmpty())
                    .put("routes", routesArray),
            )
        }
        return JSONObject()
            .put("v", 2)
            .put("activeId", catalog.activeId.orEmpty())
            .put("servers", array)
            .toString()
    }

    fun decode(raw: String): StoredServerCatalog {
        val json = JSONObject(raw)
        if (json.optInt("v", 1) < 2 || !json.has("servers")) {
            val endpoint = json.getString("endpoint")
            val allowHttp = json.getBoolean("allowHttp")
            val search = json.optString("search").takeIf { it.isNotBlank() }
            val connection = Connection(
                endpoint = endpoint,
                username = json.getString("username"),
                password = json.getString("password"),
                allowHttp = allowHttp,
                searchTemplate = search,
            )
            return StoredServerCatalog(connection.id, listOf(connection))
        }
        val serversArray = json.optJSONArray("servers") ?: JSONArray()
        val servers = ArrayList<Connection>(serversArray.length())
        for (i in 0 until serversArray.length()) {
            val item = serversArray.getJSONObject(i)
            val endpoint = item.getString("endpoint")
            val allowHttp = item.getBoolean("allowHttp")
            val search = item.optString("search").takeIf { it.isNotBlank() }
            val routesArray = item.optJSONArray("routes")
            val routes = if (routesArray != null && routesArray.length() > 0) {
                List(routesArray.length()) { idx ->
                    val r = routesArray.getJSONObject(idx)
                    ServerRoute(
                        endpoint = r.getString("endpoint"),
                        allowHttp = r.getBoolean("allowHttp"),
                        searchTemplate = r.optString("search").takeIf { it.isNotBlank() },
                    )
                }
            } else {
                listOf(ServerRoute(endpoint, allowHttp, search))
            }
            val id = item.optString("id").ifBlank { stableHash(endpoint.trimEnd('/')) }
            servers += Connection(
                endpoint = endpoint,
                username = item.getString("username"),
                password = item.getString("password"),
                allowHttp = allowHttp,
                searchTemplate = search,
                id = id,
                name = item.optString("name"),
                routes = routes,
            )
        }
        val activeId = json.optString("activeId").takeIf { it.isNotBlank() } ?: servers.firstOrNull()?.id
        return StoredServerCatalog(activeId, servers)
    }
}

/** Only the IV and authenticated ciphertext reach disk. Key material never leaves Android Keystore. */
class SecureConnectionStore(context: Context) {
    private val prefs = context.getSharedPreferences("connection.v1", Context.MODE_PRIVATE)
    private val mutableServers = MutableStateFlow<List<Connection>>(emptyList())
    private val mutable = MutableStateFlow<Connection?>(null)
    val servers = mutableServers.asStateFlow()
    val connection = mutable.asStateFlow()
    var unreadable = false; private set

    @Synchronized internal fun setActiveForTest(connection: Connection?) {
        mutableServers.value = listOfNotNull(connection)
        mutable.value = connection
        unreadable = false
    }

    @Synchronized fun load() {
        val saved = prefs.getString("sealed", null) ?: return
        try {
            val bytes = Base64.decode(saved, Base64.NO_WRAP)
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            val catalog = ConnectionCodec.decode(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
            mutableServers.value = catalog.servers
            mutable.value = catalog.active
            unreadable = false
        } catch (_: Exception) { unreadable = true }
    }

    @Synchronized fun save(connection: Connection) {
        val existing = mutableServers.value
        val updated = if (existing.any { it.id == connection.id }) {
            existing.map { if (it.id == connection.id) connection else it }
        } else {
            existing + connection
        }
        persist(StoredServerCatalog(connection.id, updated))
    }

    @Synchronized fun select(serverId: String) {
        val existing = mutableServers.value
        val chosen = existing.firstOrNull { it.id == serverId } ?: return
        persist(StoredServerCatalog(chosen.id, existing))
    }

    @Synchronized fun updateActiveRoute(serverId: String, route: ServerRoute) {
        val existing = mutableServers.value
        val target = existing.firstOrNull { it.id == serverId } ?: return
        val updatedServer = target.withRoute(route)
        if (updatedServer.endpoint == target.endpoint && updatedServer.searchTemplate == target.searchTemplate) return
        val updated = existing.map { if (it.id == serverId) updatedServer else it }
        val activeId = mutable.value?.id ?: serverId
        persist(StoredServerCatalog(activeId, updated))
    }

    @Synchronized fun remove(serverId: String) {
        val remaining = mutableServers.value.filterNot { it.id == serverId }
        val nextActive = if (mutable.value?.id == serverId) remaining.firstOrNull()?.id else mutable.value?.id
        if (remaining.isEmpty()) {
            check(prefs.edit().remove("sealed").commit()) { "Could not remove saved connections." }
            mutableServers.value = emptyList()
            mutable.value = null
            unreadable = false
        } else {
            persist(StoredServerCatalog(nextActive, remaining))
        }
    }

    private fun persist(catalog: StoredServerCatalog) {
        val payload = ConnectionCodec.encode(catalog).toByteArray(Charsets.UTF_8)
        val sealed = try {
            encrypt(payload)
        } catch (_: GeneralSecurityException) {
            // If the Keystore key was invalidated or corrupted, rotate the alias and retry once.
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(ALIAS) } }
            encrypt(payload)
        }
        check(prefs.edit().putString("sealed", Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()) { "Could not securely save the connection." }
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
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    companion object { private const val ALIAS = "dandelion.connection.v1" }
}
