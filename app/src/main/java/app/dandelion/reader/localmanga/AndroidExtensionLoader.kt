package app.dandelion.reader.localmanga

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dalvik.system.DexClassLoader
import java.io.File

/**
 * Loads Mihon/Tachiyomi extension APKs directly from app-private storage via [DexClassLoader],
 * without requiring system APK installation or `REQUEST_INSTALL_PACKAGES`.
 * Marks the APK read-only prior to loading to comply with Android 14+ Safer Dynamic Code Loading.
 */
class AndroidExtensionLoader(private val context: Context) : LocalExtensionLoader {
    override val preferJarArtifact: Boolean = false

    override fun loadExtension(
        pkgName: String,
        artifactFile: File,
        workDir: File,
    ): LoadedLocalExtension {
        val classes = runCatching {
            BinaryAxmlParser.parseArchive(artifactFile).sourceClasses
        }.getOrElse { emptyList() }.ifEmpty {
            resolveClassesFromPackageManager(artifactFile)
        }
        require(classes.isNotEmpty()) {
            "Extension $pkgName does not declare tachiyomi.extension.class in AndroidManifest.xml."
        }

        // Android 14+ (API 34+) requires dynamically loaded DEX/APK files to be read-only.
        artifactFile.setWritable(false, false)
        artifactFile.setReadable(true, false)

        val optDir = File(workDir, "odex").apply { mkdirs() }
        val classLoader = DexClassLoader(
            artifactFile.absolutePath,
            optDir.absolutePath,
            null,
            context.classLoader,
        )
        val sources = LocalExtensionInstantiator.instantiateSources(classLoader, classes)
        return LoadedLocalExtension(pkgName = pkgName, sources = sources, classLoader = classLoader)
    }

    private fun resolveClassesFromPackageManager(apkFile: File): List<String> {
        val flags = PackageManager.GET_META_DATA
        val pkgInfo = if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(flags.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } ?: return emptyList()
        val raw = pkgInfo.applicationInfo?.metaData?.getString("tachiyomi.extension.class").orEmpty()
        return BinaryAxmlParser.resolveSourceClasses(pkgInfo.packageName.orEmpty(), raw)
    }
}
