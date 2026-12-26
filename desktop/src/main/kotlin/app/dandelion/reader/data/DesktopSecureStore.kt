package app.dandelion.reader.data

import app.dandelion.reader.ai.OpenRouterConfig
import app.dandelion.reader.desktop.DesktopPaths
import app.dandelion.reader.network.*
import com.sun.jna.platform.win32.Crypt32Util
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts credentials at rest:
 * - On Windows: uses Win32 DPAPI (`CryptProtectData` / `CryptUnprotectData`), scoped to the current Windows user account.
 * - On Linux/macOS: uses AES-256-GCM with a user-private `0600` local key file.
 */
class DesktopSecretVault(private val secretsDir: File) {
    private val keyFile = File(secretsDir, ".vault.key")
    private val random = SecureRandom()

    fun seal(name: String, plaintext: String) {
        secretsDir.mkdirs()
        val data = plaintext.toByteArray(Charsets.UTF_8)
        val payload = if (DesktopPaths.isWindows) {
            val protectedBytes = Crypt32Util.cryptProtectData(data)
            "dpapi:" + Base64.getEncoder().encodeToString(protectedBytes)
        } else {
            val iv = ByteArray(12).also(random::nextBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, loadOrCreateLocalKey(), GCMParameterSpec(128, iv))
            val ct = cipher.doFinal(data)
            val combined = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ct, 0, combined, iv.size, ct.size)
            "aesgcm:" + Base64.getEncoder().encodeToString(combined)
        }
        val target = File(secretsDir, "$name.sealed")
        val tmp = File(secretsDir, "$name.sealed.tmp")
        tmp.writeText(payload, Charsets.UTF_8)
        setOwnerOnlyPermissions(tmp)
        if (!tmp.renameTo(target)) {
            target.writeText(payload, Charsets.UTF_8)
            tmp.delete()
        }
        setOwnerOnlyPermissions(target)
    }

    fun unseal(name: String): String? {
        val target = File(secretsDir, "$name.sealed")
        if (!target.isFile) return null
        val raw = target.readText(Charsets.UTF_8).trim()
        if (raw.isBlank()) return null
        return when {
            raw.startsWith("dpapi:") -> {
                val bytes = Base64.getDecoder().decode(raw.removePrefix("dpapi:"))
                String(Crypt32Util.cryptUnprotectData(bytes), Charsets.UTF_8)
            }
            raw.startsWith("aesgcm:") -> {
                val combined = Base64.getDecoder().decode(raw.removePrefix("aesgcm:"))
                if (combined.size < 28) error("Corrupted sealed secret")
                val iv = combined.copyOfRange(0, 12)
                val ct = combined.copyOfRange(12, combined.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, loadOrCreateLocalKey(), GCMParameterSpec(128, iv))
                String(cipher.doFinal(ct), Charsets.UTF_8)
            }
            else -> error("Unknown sealed secret format")
        }
    }

    fun clear(name: String) {
        File(secretsDir, "$name.sealed").delete()
    }

    private fun loadOrCreateLocalKey(): SecretKey {
        if (keyFile.isFile) {
            val bytes = Base64.getDecoder().decode(keyFile.readText(Charsets.UTF_8).trim())
            return SecretKeySpec(bytes, "AES")
        }
        val key = KeyGenerator.getInstance("AES").apply { init(256, random) }.generateKey()
        secretsDir.mkdirs()
        keyFile.writeText(Base64.getEncoder().encodeToString(key.encoded), Charsets.UTF_8)
        setOwnerOnlyPermissions(keyFile)
        return key
    }

    private fun setOwnerOnlyPermissions(file: File) {
        runCatching {
            Files.setPosixFilePermissions(
                file.toPath(),
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }
}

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

class DesktopConnectionStore(private val vault: DesktopSecretVault) {
    private val mutableServers = MutableStateFlow<List<Connection>>(emptyList())
    private val mutable = MutableStateFlow<Connection?>(null)
    val servers = mutableServers.asStateFlow()
    val connection = mutable.asStateFlow()
    var unreadable = false; private set

    @Synchronized fun load() {
        val raw = runCatching { vault.unseal("calibre_connections") }.getOrElse {
            unreadable = true
            return
        } ?: return
        runCatching {
            val catalog = ConnectionCodec.decode(raw)
            mutableServers.value = catalog.servers
            mutable.value = catalog.active
        }.onFailure { unreadable = true }
    }

    @Synchronized fun save(connection: Connection, makeActive: Boolean = true) {
        val updated = mutableServers.value.toMutableList()
        val idx = updated.indexOfFirst { it.id == connection.id }
        if (idx >= 0) updated[idx] = connection else updated += connection
        val activeId = if (makeActive) connection.id else (mutable.value?.id ?: connection.id)
        persist(StoredServerCatalog(activeId, updated))
    }

    @Synchronized fun select(serverId: String) {
        val target = mutableServers.value.firstOrNull { it.id == serverId } ?: return
        persist(StoredServerCatalog(target.id, mutableServers.value))
    }

    @Synchronized fun remove(serverId: String) {
        val updated = mutableServers.value.filterNot { it.id == serverId }
        if (updated.isEmpty()) {
            clear()
        } else {
            val activeId = mutable.value?.id?.takeIf { id -> updated.any { it.id == id } } ?: updated.first().id
            persist(StoredServerCatalog(activeId, updated))
        }
    }

    @Synchronized fun clear() {
        vault.clear("calibre_connections")
        mutableServers.value = emptyList()
        mutable.value = null
        unreadable = false
    }

    private fun persist(catalog: StoredServerCatalog) {
        vault.seal("calibre_connections", ConnectionCodec.encode(catalog))
        mutableServers.value = catalog.servers
        mutable.value = catalog.active
        unreadable = false
    }
}

class DesktopShelfmarkStore(private val vault: DesktopSecretVault) {
    private val mutable = MutableStateFlow<ShelfmarkConnection?>(null)
    val connection = mutable.asStateFlow()
    var unreadable = false; private set

    @Synchronized fun load() {
        val raw = runCatching { vault.unseal("shelfmark_connection") }.getOrElse {
            unreadable = true
            return
        } ?: return
        runCatching {
            val json = JSONObject(raw)
            val endpoint = json.getString("endpoint")
            val allowHttp = json.optBoolean("allowHttp", false)
            val routesArray = json.optJSONArray("routes")
            val routes = if (routesArray != null && routesArray.length() > 0) {
                List(routesArray.length()) { idx ->
                    val r = routesArray.getJSONObject(idx)
                    ServerRoute(
                        endpoint = r.getString("endpoint"),
                        allowHttp = r.optBoolean("allowHttp", false),
                    )
                }
            } else {
                listOf(ServerRoute(endpoint, allowHttp))
            }
            mutable.value = ShelfmarkConnection(
                endpoint = endpoint,
                apiKey = json.optString("apiKey"),
                allowHttp = allowHttp,
                name = json.optString("name"),
                routes = routes,
            )
        }.onFailure { unreadable = true }
    }

    @Synchronized fun save(connection: ShelfmarkConnection) {
        val routesArray = JSONArray()
        for (r in connection.allRoutes) {
            routesArray.put(JSONObject().put("endpoint", r.endpoint).put("allowHttp", r.allowHttp))
        }
        val payload = JSONObject()
            .put("endpoint", connection.endpoint)
            .put("apiKey", connection.apiKey)
            .put("allowHttp", connection.allowHttp)
            .put("name", connection.name)
            .put("routes", routesArray)
            .toString()
        vault.seal("shelfmark_connection", payload)
        mutable.value = connection
        unreadable = false
    }

    @Synchronized fun clear() {
        vault.clear("shelfmark_connection")
        mutable.value = null
        unreadable = false
    }
}

internal data class StoredSuwayomiCatalog(val activeId: String?, val servers: List<SuwayomiConnection>) {
    val active: SuwayomiConnection? get() = servers.firstOrNull { it.id == activeId } ?: servers.firstOrNull()
}

class DesktopSuwayomiStore(private val vault: DesktopSecretVault) {
    private val mutableServers = MutableStateFlow<List<SuwayomiConnection>>(emptyList())
    private val mutable = MutableStateFlow<SuwayomiConnection?>(null)
    val servers = mutableServers.asStateFlow()
    val connection = mutable.asStateFlow()
    var unreadable = false; private set

    @Synchronized fun load() {
        val raw = runCatching { vault.unseal("suwayomi_connections") }.getOrElse {
            unreadable = true
            return
        } ?: return
        runCatching {
            val json = JSONObject(raw)
            val arr = json.optJSONArray("servers") ?: JSONArray()
            val list = ArrayList<SuwayomiConnection>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                val endpoint = item.getString("endpoint")
                val allowHttp = item.optBoolean("allowHttp", false)
                val routesArr = item.optJSONArray("routes")
                val routes = if (routesArr != null && routesArr.length() > 0) {
                    List(routesArr.length()) { idx ->
                        val r = routesArr.getJSONObject(idx)
                        ServerRoute(r.getString("endpoint"), r.optBoolean("allowHttp", false))
                    }
                } else {
                    listOf(ServerRoute(endpoint, allowHttp))
                }
                val authMode = runCatching { SuwayomiAuthMode.valueOf(item.optString("authMode", "NONE")) }
                    .getOrDefault(SuwayomiAuthMode.NONE)
                val id = item.optString("id").ifBlank { stableHash("suwayomi:${endpoint.trimEnd('/')}") }
                list += SuwayomiConnection(
                    endpoint = endpoint,
                    authMode = authMode,
                    username = item.optString("username"),
                    password = item.optString("password"),
                    bearerToken = item.optString("token"),
                    refreshToken = item.optString("refreshToken"),
                    allowHttp = allowHttp,
                    id = id,
                    name = item.optString("name"),
                    routes = routes,
                )
            }
            val activeId = json.optString("activeId").takeIf { it.isNotBlank() } ?: list.firstOrNull()?.id
            val catalog = StoredSuwayomiCatalog(activeId, list)
            mutableServers.value = catalog.servers
            mutable.value = catalog.active
        }.onFailure { unreadable = true }
    }

    @Synchronized fun save(connection: SuwayomiConnection, makeActive: Boolean = true) {
        val updated = mutableServers.value.toMutableList()
        val idx = updated.indexOfFirst { it.id == connection.id }
        if (idx >= 0) updated[idx] = connection else updated += connection
        val activeId = if (makeActive) connection.id else (mutable.value?.id ?: connection.id)
        persist(StoredSuwayomiCatalog(activeId, updated))
    }

    @Synchronized fun select(serverId: String) {
        val target = mutableServers.value.firstOrNull { it.id == serverId } ?: return
        persist(StoredSuwayomiCatalog(target.id, mutableServers.value))
    }

    @Synchronized fun remove(serverId: String) {
        val updated = mutableServers.value.filterNot { it.id == serverId }
        if (updated.isEmpty()) clear()
        else {
            val activeId = mutable.value?.id?.takeIf { id -> updated.any { it.id == id } } ?: updated.first().id
            persist(StoredSuwayomiCatalog(activeId, updated))
        }
    }

    @Synchronized fun clear() {
        vault.clear("suwayomi_connections")
        mutableServers.value = emptyList()
        mutable.value = null
        unreadable = false
    }

    private fun persist(catalog: StoredSuwayomiCatalog) {
        val arr = JSONArray()
        for (s in catalog.servers) {
            val routes = JSONArray()
            for (r in s.allRoutes) {
                routes.put(JSONObject().put("endpoint", r.endpoint).put("allowHttp", r.allowHttp))
            }
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("endpoint", s.endpoint)
                    .put("authMode", s.authMode.name)
                    .put("username", s.username)
                    .put("password", s.password)
                    .put("token", s.bearerToken)
                    .put("refreshToken", s.refreshToken)
                    .put("allowHttp", s.allowHttp)
                    .put("routes", routes),
            )
        }
        val payload = JSONObject()
            .put("activeId", catalog.activeId.orEmpty())
            .put("servers", arr)
            .toString()
        vault.seal("suwayomi_connections", payload)
        mutableServers.value = catalog.servers
        mutable.value = catalog.active
        unreadable = false
    }
}

class DesktopOpenRouterStore(private val vault: DesktopSecretVault) {
    private val mutable = MutableStateFlow(OpenRouterConfig())
    val config = mutable.asStateFlow()
    var unreadable = false
        private set

    @Synchronized
    fun load() {
        val raw = runCatching { vault.unseal("openrouter_config") }.getOrElse {
            unreadable = true
            return
        } ?: return
        runCatching {
            val j = JSONObject(raw)
            mutable.value = OpenRouterConfig(
                apiKey = j.optString("apiKey").trim(),
                modelSlug = j.optString("modelSlug").trim(),
                modelName = j.optString("modelName").trim(),
            )
            unreadable = false
        }.onFailure { unreadable = true }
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
        val payload = JSONObject()
            .put("v", 1)
            .put("apiKey", cleaned.apiKey)
            .put("modelSlug", cleaned.modelSlug)
            .put("modelName", cleaned.modelName)
            .toString()
        vault.seal("openrouter_config", payload)
        mutable.value = cleaned
        unreadable = false
    }

    @Synchronized
    fun clear() {
        vault.clear("openrouter_config")
        mutable.value = OpenRouterConfig()
        unreadable = false
    }
}
