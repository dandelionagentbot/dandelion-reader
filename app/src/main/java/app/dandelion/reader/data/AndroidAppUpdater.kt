package app.dandelion.reader.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import app.dandelion.reader.BuildConfig
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.MainActivity
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.network.AppUpdateState
import app.dandelion.reader.network.GitHubReleaseClient
import app.dandelion.reader.network.ReleaseUpdateInfo
import app.dandelion.reader.network.UpdateCheckResult
import app.dandelion.reader.network.UpdatePlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException

class AndroidAppUpdater(
    private val context: Context,
    private val scope: CoroutineScope,
    private val releaseClient: GitHubReleaseClient = GitHubReleaseClient(),
    private val currentVersion: String = BuildConfig.VERSION_NAME,
) {
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    @Volatile
    private var activeInstallRelease: ReleaseUpdateInfo? = null

    private val updatesDir: File
        get() = File(context.cacheDir, "updates").apply { mkdirs() }

    private val relaunchMarkerFile: File
        get() = File(updatesDir, RELAUNCH_MARKER_NAME)

    fun checkForUpdates() {
        if (_state.value.isBusy) return
        scope.launch {
            _state.value = AppUpdateState.Checking
            val result = releaseClient.checkLatestRelease(currentVersion, UpdatePlatform.ANDROID)
            result.fold(
                onSuccess = { check ->
                    _state.value = when (check) {
                        is UpdateCheckResult.UpToDate ->
                            AppUpdateState.UpToDate(check.currentVersion, check.latestVersion)
                        is UpdateCheckResult.Available ->
                            AppUpdateState.UpdateAvailable(check.release)
                        is UpdateCheckResult.NoCompatibleAsset ->
                            AppUpdateState.Error(tr("Release v${check.latestVersion} has no Android APK.", "La versión v${check.latestVersion} no tiene APK para Android."))
                    }
                },
                onFailure = { err ->
                    _state.value = AppUpdateState.Error(err.message ?: tr("Could not check for updates.", "No se han podido comprobar las actualizaciones."))
                },
            )
        }
    }

    fun onHostResumed() {
        val current = _state.value
        if (current is AppUpdateState.NeedsPermission && canInstallPackages()) {
            downloadAndInstall()
        }
    }

    fun downloadAndInstall() {
        val current = _state.value
        if (current.isBusy) return
        val release = current.availableRelease ?: return

        if (!canInstallPackages()) {
            _state.value = AppUpdateState.NeedsPermission(
                release = release,
                message = tr(
                    "Allow installing updates for Dandelion Reader, then tap the cloud icon again.",
                    "Permite instalar actualizaciones para Dandelion Reader y vuelve a pulsar el icono de la nube.",
                ),
            )
            openInstallPermissionSettings()
            return
        }

        scope.launch {
            activeInstallRelease = release
            _state.value = AppUpdateState.Downloading(
                release = release,
                progress = 0f,
                bytesRead = 0L,
                totalBytes = release.asset.sizeBytes,
            )

            val apkFile = File(updatesDir, release.asset.name)
            val downloadResult = releaseClient.downloadAsset(
                release = release,
                destinationFile = apkFile,
                currentVersion = currentVersion,
            ) { progress, bytesRead, totalBytes ->
                _state.value = AppUpdateState.Downloading(
                    release = release,
                    progress = progress,
                    bytesRead = bytesRead,
                    totalBytes = totalBytes,
                )
            }

            val downloaded = downloadResult.getOrElse { err ->
                activeInstallRelease = null
                _state.value = AppUpdateState.Error(
                    message = err.message ?: tr("Update download failed.", "Error al descargar la actualización."),
                    release = release,
                )
                return@launch
            }

            try {
                installApkInPlace(release, downloaded)
            } catch (t: Throwable) {
                relaunchMarkerFile.delete()
                activeInstallRelease = null
                _state.value = AppUpdateState.Error(
                    message = t.message ?: tr("Could not start update installer.", "No se pudo iniciar el instalador de la actualización."),
                    release = release,
                )
            }
        }
    }

    internal fun handleInstallStatus(status: Int, statusMessage: String?) {
        val release = activeInstallRelease ?: _state.value.availableRelease
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                activeInstallRelease = null
                cleanCachedApks()
                if (release != null) {
                    _state.value = AppUpdateState.Installing(release, 1f, tr("Restarting…", "Reiniciando…"))
                }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                relaunchMarkerFile.delete()
                activeInstallRelease = null
                if (release != null) {
                    _state.value = AppUpdateState.UpdateAvailable(release)
                }
            }
            else -> {
                relaunchMarkerFile.delete()
                activeInstallRelease = null
                val reason = when (status) {
                    PackageInstaller.STATUS_FAILURE_CONFLICT ->
                        tr("App signature conflicts with the installed build.", "La firma de la aplicación no coincide con la versión instalada.")
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                        tr("This update is not compatible with this device.", "Esta actualización no es compatible con este dispositivo.")
                    PackageInstaller.STATUS_FAILURE_STORAGE ->
                        tr("Not enough free storage to install the update.", "No hay suficiente espacio libre para instalar la actualización.")
                    PackageInstaller.STATUS_FAILURE_BLOCKED ->
                        tr("Installation was blocked by system policy.", "La instalación ha sido bloqueada por la política del sistema.")
                    else -> statusMessage?.takeIf { it.isNotBlank() } ?: tr("Update installation failed.", "Error al instalar la actualización.")
                }
                _state.value = AppUpdateState.Error(reason, release)
            }
        }
    }

    private fun canInstallPackages(): Boolean =
        runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(true)

    private fun openInstallPermissionSettings() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private suspend fun installApkInPlace(release: ReleaseUpdateInfo, apkFile: File) = withContext(Dispatchers.IO) {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            throw IOException(tr("Downloaded APK is missing or empty.", "El archivo APK descargado no existe o está vacío."))
        }
        _state.value = AppUpdateState.Installing(release, 0.2f, tr("Staging update…", "Preparando actualización…"))

        // Mark pending relaunch so MY_PACKAGE_REPLACED reboots the updated app automatically
        runCatching { relaunchMarkerFile.writeText(System.currentTimeMillis().toString()) }

        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apkFile.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }

        val sessionId = installer.createSession(params)
        var session: PackageInstaller.Session? = null
        try {
            session = installer.openSession(sessionId)
            val total = apkFile.length().coerceAtLeast(1L)
            var written = 0L
            FileInputStream(apkFile).use { input ->
                session.openWrite("dandelion-update.apk", 0L, apkFile.length()).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buf, 0, read)
                        written += read
                        val stageFrac = 0.2f + 0.7f * (written.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        _state.value = AppUpdateState.Installing(release, stageFrac, tr("Installing v${release.version}…", "Instalando v${release.version}…"))
                    }
                    session.fsync(output)
                }
            }

            _state.value = AppUpdateState.Installing(release, 0.95f, tr("Installing v${release.version}…", "Instalando v${release.version}…"))
            val callbackIntent = Intent(context, AppUpdateInstallReceiver::class.java).apply {
                action = ACTION_INSTALL_RESULT
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags)
            session.commit(pendingIntent.intentSender)
            _state.value = AppUpdateState.Installing(release, 1f, tr("Installing & restarting…", "Instalando y reiniciando…"))
        } catch (t: Throwable) {
            runCatching { session?.abandon() }
            runCatching { installer.abandonSession(sessionId) }
            throw t
        } finally {
            runCatching { session?.close() }
        }
    }

    private fun cleanCachedApks() {
        runCatching {
            updatesDir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".apk", ignoreCase = true) || f.name.endsWith(".part", ignoreCase = true)) {
                    f.delete()
                }
            }
        }
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "app.dandelion.reader.ACTION_UPDATE_INSTALL_RESULT"
        internal const val RELAUNCH_MARKER_NAME = "pending_relaunch"
        internal const val RELAUNCH_WINDOW_MS = 10L * 60L * 1000L
    }
}

class AppUpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidAppUpdater.ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirmIntent != null) {
                runCatching {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirmIntent)
                }.onFailure { err ->
                    (context.applicationContext as? DandelionApplication)
                        ?.appUpdater
                        ?.handleInstallStatus(PackageInstaller.STATUS_FAILURE, err.message)
                }
            }
            return
        }

        (context.applicationContext as? DandelionApplication)
            ?.appUpdater
            ?.handleInstallStatus(status, message)
    }
}

class AppUpdateRelaunchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val updatesDir = File(context.cacheDir, "updates")
        val marker = File(updatesDir, AndroidAppUpdater.RELAUNCH_MARKER_NAME)
        val markedAt = runCatching { marker.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() }.getOrNull()
        runCatching { marker.delete() }
        runCatching {
            updatesDir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".apk", ignoreCase = true) || f.name.endsWith(".part", ignoreCase = true)) {
                    f.delete()
                }
            }
        }
        val shouldRelaunch = markedAt != null && (System.currentTimeMillis() - markedAt) in 0L..AndroidAppUpdater.RELAUNCH_WINDOW_MS
        if (!shouldRelaunch) return

        runCatching {
            val launch = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            context.startActivity(launch)
        }
    }
}
