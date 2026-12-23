package app.dandelion.reader.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

enum class UpdatePlatform {
    ANDROID,
    WINDOWS_EXE,
    LINUX_APPIMAGE,
    LINUX_DEB,
}

data class AppVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null,
) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        return when {
            preRelease == null && other.preRelease == null -> 0
            preRelease == null -> 1
            other.preRelease == null -> -1
            else -> preRelease.compareTo(other.preRelease, ignoreCase = true)
        }
    }

    override fun toString(): String = buildString {
        append("$major.$minor.$patch")
        if (!preRelease.isNullOrBlank()) append("-$preRelease")
    }

    companion object {
        private val SEMVER = Regex("""^[vV]?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+.*)?$""")

        fun parse(raw: String): AppVersion? {
            val match = SEMVER.matchEntire(raw.trim()) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: 0
            val patch = match.groupValues[3].toIntOrNull() ?: 0
            val pre = match.groupValues[4].takeIf { it.isNotBlank() }
            return AppVersion(major, minor, patch, pre)
        }

        fun isNewer(candidate: String, current: String): Boolean {
            val c = parse(candidate) ?: return false
            val cur = parse(current) ?: return false
            return c > cur
        }
    }
}

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

data class ReleaseUpdateInfo(
    val tagName: String,
    val version: String,
    val title: String,
    val htmlUrl: String,
    val asset: ReleaseAsset,
    val expectedSha256: String? = null,
)

sealed interface UpdateCheckResult {
    data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateCheckResult
    data class Available(val release: ReleaseUpdateInfo) : UpdateCheckResult
    data class NoCompatibleAsset(val latestVersion: String, val htmlUrl: String) : UpdateCheckResult
}

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class UpToDate(val currentVersion: String, val latestVersion: String) : AppUpdateState
    data class UpdateAvailable(val release: ReleaseUpdateInfo) : AppUpdateState
    data class Downloading(
        val release: ReleaseUpdateInfo,
        val progress: Float,
        val bytesRead: Long,
        val totalBytes: Long,
    ) : AppUpdateState
    data class Installing(
        val release: ReleaseUpdateInfo,
        val progress: Float,
        val status: String = "Installing update…",
    ) : AppUpdateState
    data class NeedsPermission(
        val release: ReleaseUpdateInfo,
        val message: String,
    ) : AppUpdateState
    data class Error(
        val message: String,
        val release: ReleaseUpdateInfo? = null,
    ) : AppUpdateState

    val availableRelease: ReleaseUpdateInfo?
        get() = when (this) {
            is UpdateAvailable -> release
            is NeedsPermission -> release
            is Error -> release
            else -> null
        }

    val canStartUpdate: Boolean
        get() = availableRelease != null

    val isBusy: Boolean
        get() = this is Checking || this is Downloading || this is Installing

    val ringProgress: Float?
        get() = when (this) {
            is Downloading -> (progress.coerceIn(0f, 1f) * 0.85f)
            is Installing -> (0.85f + progress.coerceIn(0f, 1f) * 0.15f)
            else -> null
        }
}

class GitHubReleaseClient(
    private val client: OkHttpClient = defaultClient(),
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
    private val owner: String = DEFAULT_OWNER,
    private val repo: String = DEFAULT_REPO,
) {
    private val normalizedBaseUrl: String = apiBaseUrl.trimEnd('/')
    private val configuredHost: String? = normalizedBaseUrl.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT)

    suspend fun checkLatestRelease(
        currentVersion: String,
        platform: UpdatePlatform,
    ): Result<UpdateCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val latestJson = fetchLatestReleaseJson(currentVersion)
                ?: throw IOException("No published releases found.")
            val tagName = latestJson.optString("tag_name").trim()
            if (tagName.isBlank()) throw IOException("Release metadata is missing a version tag.")
            val cleanVersion = tagName.removePrefix("v").removePrefix("V")
            val htmlUrl = latestJson.optString("html_url").ifBlank {
                "https://github.com/$owner/$repo/releases/tag/$tagName"
            }
            val title = latestJson.optString("name").ifBlank { "Dandelion Reader $tagName" }

            if (!AppVersion.isNewer(cleanVersion, currentVersion)) {
                return@runCatching UpdateCheckResult.UpToDate(
                    currentVersion = currentVersion.removePrefix("v").removePrefix("V"),
                    latestVersion = cleanVersion,
                )
            }

            val assets = parseAssets(latestJson.optJSONArray("assets"))
            val matched = selectAsset(assets, platform)
                ?: return@runCatching UpdateCheckResult.NoCompatibleAsset(cleanVersion, htmlUrl)

            val shaAsset = assets.firstOrNull { it.name.equals("SHA256SUMS", ignoreCase = true) }
            val expectedSha = shaAsset?.let { fetchExpectedSha256(it.downloadUrl, matched.name, currentVersion) }

            UpdateCheckResult.Available(
                ReleaseUpdateInfo(
                    tagName = tagName,
                    version = cleanVersion,
                    title = title,
                    htmlUrl = htmlUrl,
                    asset = matched,
                    expectedSha256 = expectedSha,
                ),
            )
        }
    }

    suspend fun downloadAsset(
        release: ReleaseUpdateInfo,
        destinationFile: File,
        currentVersion: String,
        onProgress: (progress: Float, bytesRead: Long, totalBytes: Long) -> Unit = { _, _, _ -> },
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val url = release.asset.downloadUrl.toHttpUrlOrNull()
                ?: throw IOException("Invalid update download URL.")
            ensureTrustedDownloadUrl(url)

            destinationFile.parentFile?.mkdirs()
            val partFile = File(destinationFile.parentFile, "${destinationFile.name}.part")
            if (partFile.exists()) partFile.delete()

            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", userAgent(currentVersion))
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("Download failed (HTTP ${response.code}).")
                    }
                    ensureTrustedDownloadUrl(response.request.url)
                    val body = response.body ?: throw IOException("Empty download response.")
                    val totalBytes = body.contentLength().takeIf { it > 0L } ?: release.asset.sizeBytes
                    val digest = MessageDigest.getInstance("SHA-256")
                    var bytesRead = 0L
                    var lastReportedPct = -1

                    onProgress(0f, 0L, totalBytes)
                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                output.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                bytesRead += read
                                if (totalBytes > 0L) {
                                    val frac = (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                    val pct = (frac * 100f).toInt()
                                    if (pct != lastReportedPct || bytesRead == totalBytes) {
                                        lastReportedPct = pct
                                        onProgress(frac, bytesRead, totalBytes)
                                    }
                                }
                            }
                            output.flush()
                        }
                    }

                    if (bytesRead <= 0L) throw IOException("Downloaded file is empty.")
                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    val expectedSha = release.expectedSha256?.lowercase(Locale.ROOT)
                    if (expectedSha != null && actualSha != expectedSha) {
                        throw IOException("Update verification failed (SHA-256 mismatch).")
                    }
                    onProgress(1f, bytesRead, totalBytes.coerceAtLeast(bytesRead))
                }

                if (destinationFile.exists() && !destinationFile.delete()) {
                    throw IOException("Could not replace existing update file.")
                }
                if (!partFile.renameTo(destinationFile)) {
                    partFile.copyTo(destinationFile, overwrite = true)
                    partFile.delete()
                }
                destinationFile
            } catch (t: Throwable) {
                partFile.delete()
                throw t
            }
        }
    }

    private fun fetchLatestReleaseJson(currentVersion: String): JSONObject? {
        val latestReq = Request.Builder()
            .url("$normalizedBaseUrl/repos/$owner/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", userAgent(currentVersion))
            .build()
        client.newCall(latestReq).execute().use { resp ->
            if (resp.isSuccessful) {
                val text = resp.body?.string().orEmpty()
                if (text.isNotBlank()) return JSONObject(text)
            } else if (resp.code == 403 && resp.header("X-RateLimit-Remaining") == "0") {
                throw IOException("GitHub rate limit reached. Try again later.")
            } else if (resp.code != 404) {
                throw IOException("Update check failed (HTTP ${resp.code}).")
            }
        }

        // Fallback to releases list if /latest returns 404
        val listReq = Request.Builder()
            .url("$normalizedBaseUrl/repos/$owner/$repo/releases?per_page=10")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", userAgent(currentVersion))
            .build()
        client.newCall(listReq).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Update check failed (HTTP ${resp.code}).")
            val array = JSONArray(resp.body?.string().orEmpty())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                if (!obj.optBoolean("draft", false) && !obj.optBoolean("prerelease", false)) {
                    return obj
                }
            }
        }
        return null
    }

    private fun fetchExpectedSha256(urlString: String, assetName: String, currentVersion: String): String? {
        return runCatching {
            val url = urlString.toHttpUrlOrNull() ?: return null
            ensureTrustedDownloadUrl(url)
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", userAgent(currentVersion))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                ensureTrustedDownloadUrl(resp.request.url)
                parseSha256Sums(resp.body?.string().orEmpty())[assetName]
            }
        }.getOrNull()
    }

    private fun ensureTrustedDownloadUrl(url: HttpUrl) {
        val host = url.host.lowercase(Locale.ROOT)
        val isConfiguredLocalTestHost = configuredHost != null && host == configuredHost &&
            (host == "localhost" || host == "127.0.0.1" || host == "::1")
        if (isConfiguredLocalTestHost) return
        if (!url.isHttps) throw IOException("Refusing insecure non-HTTPS update download.")
        val trusted = host == "github.com" ||
            host == "api.github.com" ||
            host.endsWith(".githubusercontent.com") ||
            (configuredHost != null && host == configuredHost)
        if (!trusted) {
            throw IOException("Refusing update download from untrusted host: $host")
        }
    }

    private fun userAgent(version: String): String = "DandelionReader/${version.ifBlank { "0" }}"

    companion object {
        const val DEFAULT_OWNER = "dandelionagentbot"
        const val DEFAULT_REPO = "dandelion-reader"
        const val DEFAULT_API_BASE_URL = "https://api.github.com"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        internal fun parseAssets(array: JSONArray?): List<ReleaseAsset> {
            if (array == null) return emptyList()
            val result = ArrayList<ReleaseAsset>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                val url = obj.optString("browser_download_url").trim()
                val size = obj.optLong("size", 0L)
                if (name.isNotBlank() && url.isNotBlank()) {
                    result.add(ReleaseAsset(name = name, downloadUrl = url, sizeBytes = size))
                }
            }
            return result
        }

        internal fun selectAsset(assets: List<ReleaseAsset>, platform: UpdatePlatform): ReleaseAsset? {
            return when (platform) {
                UpdatePlatform.ANDROID ->
                    assets.firstOrNull { it.name.equals("DandelionReader-Android.apk", ignoreCase = true) }
                        ?: assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) && !it.name.contains("debug", ignoreCase = true) }
                        ?: assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }

                UpdatePlatform.WINDOWS_EXE ->
                    assets.firstOrNull { it.name.equals("DandelionReader-Setup-Windows-x64.exe", ignoreCase = true) }
                        ?: assets.firstOrNull { it.name.endsWith(".exe", ignoreCase = true) && it.name.contains("setup", ignoreCase = true) }
                        ?: assets.firstOrNull { it.name.endsWith(".exe", ignoreCase = true) }

                UpdatePlatform.LINUX_APPIMAGE ->
                    assets.firstOrNull { it.name.equals("DandelionReader-Linux-x64.AppImage", ignoreCase = true) }
                        ?: assets.firstOrNull { it.name.endsWith(".AppImage", ignoreCase = true) }

                UpdatePlatform.LINUX_DEB ->
                    assets.firstOrNull { it.name.equals("DandelionReader-Linux-x64.deb", ignoreCase = true) }
                        ?: assets.firstOrNull { it.name.endsWith(".deb", ignoreCase = true) }
            }
        }

        internal fun parseSha256Sums(content: String): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            val regex = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+)$""")
            for (rawLine in content.lineSequence()) {
                val line = rawLine.trim()
                val match = regex.matchEntire(line) ?: continue
                val hash = match.groupValues[1].lowercase(Locale.ROOT)
                val fileName = match.groupValues[2].trim().substringAfterLast('/')
                if (fileName.isNotBlank()) map[fileName] = hash
            }
            return map
        }
    }
}
