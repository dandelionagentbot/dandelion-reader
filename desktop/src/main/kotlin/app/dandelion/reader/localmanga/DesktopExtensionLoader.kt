package app.dandelion.reader.localmanga

import com.googlecode.d2j.dex.Dex2jar
import com.googlecode.d2j.reader.MultiDexFileReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Loads Mihon/Tachiyomi extensions on Desktop JVM (Linux & Windows):
 * - Uses pre-built `.jar` artifacts directly when provided by the repository (e.g. Keiyoushi `index.pb`).
 * - Falls back to translating `classes*.dex` inside legacy `.apk` extensions to JVM bytecode via `dex2jar`.
 */
class DesktopExtensionLoader : LocalExtensionLoader {
    override val preferJarArtifact: Boolean = true

    override fun loadExtension(
        pkgName: String,
        artifactFile: File,
        workDir: File,
    ): LoadedLocalExtension {
        val manifest = BinaryAxmlParser.parseArchive(artifactFile)
        require(manifest.sourceClasses.isNotEmpty()) {
            "Extension $pkgName does not declare tachiyomi.extension.class in AndroidManifest.xml."
        }

        val jarToLoad = if (hasJvmClasses(artifactFile)) {
            artifactFile
        } else {
            val convertedJar = File(workDir, "converted.jar")
            convertApkDexToJar(artifactFile, convertedJar)
            convertedJar
        }

        val classLoader = URLClassLoader(
            arrayOf(jarToLoad.toURI().toURL()),
            DesktopExtensionLoader::class.java.classLoader,
        )
        val sources = try {
            LocalExtensionInstantiator.instantiateSources(classLoader, manifest.sourceClasses)
        } catch (t: Throwable) {
            runCatching { classLoader.close() }
            throw t
        }
        return LoadedLocalExtension(pkgName = pkgName, sources = sources, classLoader = classLoader)
    }

    private fun hasJvmClasses(archive: File): Boolean = ZipFile(archive).use { zf ->
        val entries = zf.entries()
        while (entries.hasMoreElements()) {
            if (entries.nextElement().name.endsWith(".class")) return true
        }
        false
    }

    private fun convertApkDexToJar(apkFile: File, outJar: File) {
        val rawClassesJar = File(outJar.parentFile, "dex2jar-raw.jar")
        try {
            val apkBytes = Files.readAllBytes(apkFile.toPath())
            val reader = MultiDexFileReader.open(apkBytes)
            Dex2jar.from(reader)
                .skipDebug(true)
                .reUseReg(false)
                .topoLogicalSort()
                .computeFrames(true)
                .to(rawClassesJar.toPath())

            // Merge converted .class files with original AndroidManifest.xml and assets/ from APK
            val written = HashSet<String>()
            ZipOutputStream(FileOutputStream(outJar)).use { zos ->
                ZipFile(rawClassesJar).use { classesZip ->
                    val en = classesZip.entries()
                    while (en.hasMoreElements()) {
                        val e = en.nextElement()
                        if (e.isDirectory || !written.add(e.name)) continue
                        zos.putNextEntry(ZipEntry(e.name))
                        classesZip.getInputStream(e).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
                ZipFile(apkFile).use { apkZip ->
                    val en = apkZip.entries()
                    while (en.hasMoreElements()) {
                        val e = en.nextElement()
                        if (e.isDirectory) continue
                        val keep = e.name == "AndroidManifest.xml" || e.name.startsWith("assets/")
                        if (!keep || !written.add(e.name)) continue
                        zos.putNextEntry(ZipEntry(e.name))
                        apkZip.getInputStream(e).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
        } catch (t: Throwable) {
            outJar.delete()
            throw IOException("Failed to translate APK bytecode for Desktop JVM: ${t.message}", t)
        } finally {
            rawClassesJar.delete()
        }
    }
}
