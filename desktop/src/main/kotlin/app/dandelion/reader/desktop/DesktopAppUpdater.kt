package app.dandelion.reader.desktop

import app.dandelion.reader.BuildConfig
import app.dandelion.reader.network.AppUpdateState
import app.dandelion.reader.network.GitHubReleaseClient
import app.dandelion.reader.network.ReleaseUpdateInfo
import app.dandelion.reader.network.UpdateCheckResult
import app.dandelion.reader.network.UpdatePlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class DesktopAppUpdater(
    private val paths: DesktopPaths,
    private val scope: CoroutineScope,
    private val releaseClient: GitHubReleaseClient = GitHubReleaseClient(),
    private val currentVersion: String = BuildConfig.VERSION_NAME,
    private val platformOverride: UpdatePlatform? = null,
) {
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private val updatesDir: File
        get() = File(paths.appDataDir, "updates").apply { mkdirs() }

    fun detectPlatform(): UpdatePlatform {
        platformOverride?.let { return it }
        return when {
            DesktopPaths.isWindows -> UpdatePlatform.WINDOWS_EXE
            !System.getenv("APPIMAGE").isNullOrBlank() -> UpdatePlatform.LINUX_APPIMAGE
            isInstalledFromDeb() -> UpdatePlatform.LINUX_DEB
            else -> UpdatePlatform.LINUX_APPIMAGE
        }
    }

    fun checkForUpdates() {
        if (_state.value.isBusy) return
        scope.launch {
            _state.value = AppUpdateState.Checking
            val platform = detectPlatform()
            val result = releaseClient.checkLatestRelease(currentVersion, platform)
            result.fold(
                onSuccess = { check ->
                    _state.value = when (check) {
                        is UpdateCheckResult.UpToDate ->
                            AppUpdateState.UpToDate(check.currentVersion, check.latestVersion)
                        is UpdateCheckResult.Available ->
                            AppUpdateState.UpdateAvailable(check.release)
                        is UpdateCheckResult.NoCompatibleAsset ->
                            AppUpdateState.Error("Release v${check.latestVersion} has no package for this platform.")
                    }
                },
                onFailure = { err ->
                    _state.value = AppUpdateState.Error(err.message ?: "Could not check for updates.")
                },
            )
        }
    }

    fun downloadAndInstall(onRequestAppExit: () -> Unit) {
        val current = _state.value
        if (current.isBusy) return
        val release = current.availableRelease ?: return

        scope.launch {
            _state.value = AppUpdateState.Downloading(
                release = release,
                progress = 0f,
                bytesRead = 0L,
                totalBytes = release.asset.sizeBytes,
            )

            val destFile = File(updatesDir, release.asset.name)
            val downloadResult = releaseClient.downloadAsset(
                release = release,
                destinationFile = destFile,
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
                _state.value = AppUpdateState.Error(
                    message = err.message ?: "Update download failed.",
                    release = release,
                )
                return@launch
            }

            try {
                val shouldExit = installDownloadedUpdate(release, downloaded)
                if (shouldExit) {
                    _state.value = AppUpdateState.Installing(release, 1f, "Restarting…")
                    delay(350L)
                    onRequestAppExit()
                }
            } catch (t: Throwable) {
                _state.value = AppUpdateState.Error(
                    message = t.message ?: "Could not install update.",
                    release = release,
                )
            }
        }
    }

    private suspend fun installDownloadedUpdate(release: ReleaseUpdateInfo, file: File): Boolean =
        withContext(Dispatchers.IO) {
            if (!file.isFile || file.length() <= 0L) {
                throw IOException("Downloaded update file is missing or empty.")
            }
            val platform = detectPlatform()
            when (platform) {
                UpdatePlatform.WINDOWS_EXE -> installWindowsExe(release, file)
                UpdatePlatform.LINUX_APPIMAGE -> installLinuxAppImage(release, file)
                UpdatePlatform.LINUX_DEB -> installLinuxDeb(release, file)
                UpdatePlatform.ANDROID -> throw IOException("Unsupported desktop platform.")
            }
        }

    private fun installWindowsExe(release: ReleaseUpdateInfo, installerExe: File): Boolean {
        _state.value = AppUpdateState.Installing(release, 0.55f, "Installing v${release.version}…")
        val pid = ProcessHandle.current().pid().toString()
        val cmd = mutableListOf(
            installerExe.absolutePath,
            "--silent-update",
            "--wait-pid",
            pid,
        )
        detectWindowsInstallDir()?.let { dir ->
            cmd.add("--install-dir")
            cmd.add(dir.absolutePath)
        }
        ProcessBuilder(cmd)
            .directory(installerExe.parentFile)
            .start()
        return true
    }

    private fun installLinuxAppImage(release: ReleaseUpdateInfo, downloadedAppImage: File): Boolean {
        _state.value = AppUpdateState.Installing(release, 0.45f, "Staging AppImage…")
        downloadedAppImage.setExecutable(true, false)

        val currentAppImagePath = System.getenv("APPIMAGE")?.takeIf { it.isNotBlank() }
        val currentAppImage = currentAppImagePath?.let(::File)
        val pid = ProcessHandle.current().pid()

        if (currentAppImage != null && currentAppImage.parentFile?.canWrite() == true) {
            val staged = File(currentAppImage.parentFile, ".${currentAppImage.name}.update")
            downloadedAppImage.copyTo(staged, overwrite = true)
            staged.setExecutable(true, false)
            downloadedAppImage.delete()

            _state.value = AppUpdateState.Installing(release, 0.85f, "Applying update & restarting…")
            val script = """
                pid="$1"
                staged="$2"
                target="$3"
                i=0
                while kill -0 "${'$'}pid" 2>/dev/null && [ "${'$'}i" -lt 60 ]; do
                  sleep 0.2
                  i=$((i + 1))
                done
                mv -f "${'$'}staged" "${'$'}target" && chmod +x "${'$'}target" && nohup "${'$'}target" >/dev/null 2>&1 &
            """.trimIndent()
            ProcessBuilder("/bin/sh", "-c", script, "dandelion-updater", pid.toString(), staged.absolutePath, currentAppImage.absolutePath)
                .start()
            return true
        }

        // Not launched via AppImage (e.g. dev run): launch the downloaded AppImage directly and exit
        _state.value = AppUpdateState.Installing(release, 0.85f, "Launching v${release.version}…")
        ProcessBuilder("/bin/sh", "-c", """nohup "$1" >/dev/null 2>&1 &""", "dandelion-updater", downloadedAppImage.absolutePath)
            .start()
        return true
    }

    private fun installLinuxDeb(release: ReleaseUpdateInfo, debFile: File): Boolean {
        _state.value = AppUpdateState.Installing(release, 0.45f, "Installing package…")
        val hasPkexec = isCommandAvailable("pkexec")
        if (!hasPkexec) {
            WindowsPlatform.openInFileManager(debFile)
            _state.value = AppUpdateState.Error(
                message = "Downloaded ${debFile.name}. Install with: sudo apt install ${debFile.absolutePath}",
                release = release,
            )
            return false
        }

        val proc = ProcessBuilder(
            "pkexec",
            "/bin/sh",
            "-c",
            """apt-get install -y --allow-downgrades "$1" || (dpkg -i "$1" && apt-get -f install -y)""",
            "dandelion-deb-updater",
            debFile.absolutePath,
        ).redirectErrorStream(true).start()
        val exitCode = proc.waitFor()
        if (exitCode == 126 || exitCode == 127) {
            // User dismissed PolicyKit authorization prompt
            _state.value = AppUpdateState.UpdateAvailable(release)
            return false
        }
        if (exitCode != 0) {
            throw IOException("Package installation failed (exit code $exitCode).")
        }

        _state.value = AppUpdateState.Installing(release, 0.9f, "Restarting…")
        val launcher = findInstalledDebBinary()
        if (launcher != null) {
            val pid = ProcessHandle.current().pid()
            val script = """
                pid="$1"
                bin="$2"
                i=0
                while kill -0 "${'$'}pid" 2>/dev/null && [ "${'$'}i" -lt 40 ]; do
                  sleep 0.2
                  i=$((i + 1))
                done
                nohup "${'$'}bin" >/dev/null 2>&1 &
            """.trimIndent()
            ProcessBuilder("/bin/sh", "-c", script, "dandelion-relaunch", pid.toString(), launcher.absolutePath).start()
            return true
        }
        return true
    }

    private fun detectWindowsInstallDir(): File? {
        return runCatching {
            val codeLocation = DesktopAppUpdater::class.java.protectionDomain?.codeSource?.location?.toURI()
                ?.let(::File) ?: return null
            var cur: File? = if (codeLocation.isFile) codeLocation.parentFile else codeLocation
            repeat(3) {
                val dir = cur ?: return null
                if (File(dir, "DandelionReader.exe").isFile) return dir
                cur = dir.parentFile
            }
            null
        }.getOrNull()
    }

    private fun isInstalledFromDeb(): Boolean {
        val codePath = runCatching {
            DesktopAppUpdater::class.java.protectionDomain?.codeSource?.location?.path.orEmpty()
        }.getOrDefault("")
        if (codePath.startsWith("/opt/dandelion-reader/")) return true
        return findInstalledDebBinary() != null &&
            runCatching {
                ProcessBuilder("dpkg-query", "-W", "-f=\${Status}", "dandelion-reader")
                    .redirectErrorStream(true)
                    .start()
                    .waitFor() == 0
            }.getOrDefault(false)
    }

    private fun findInstalledDebBinary(): File? {
        val candidates = listOf(
            File("/opt/dandelion-reader/bin/dandelion-reader"),
            File("/opt/dandelion-reader/bin/Dandelion Reader"),
            File("/usr/bin/dandelion-reader"),
        )
        return candidates.firstOrNull { it.isFile && it.canExecute() }
    }

    private fun isCommandAvailable(command: String): Boolean = runCatching {
        ProcessBuilder("/bin/sh", "-c", "command -v \"$1\" >/dev/null 2>&1", "check-cmd", command)
            .start()
            .waitFor() == 0
    }.getOrDefault(false)
}
