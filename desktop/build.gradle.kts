import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.compose")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        freeCompilerArgs.add("-Xcontext-parameters")
    }
}

val syncSharedSources by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/main/java")) {
        include("app/dandelion/reader/network/**")
        include("app/dandelion/reader/ai/**")
        include("app/dandelion/reader/translate/**")
        include("app/dandelion/reader/tts/**")
        include("app/dandelion/reader/epub/**")
        include("app/dandelion/reader/localmanga/**")
        exclude("app/dandelion/reader/localmanga/AndroidExtensionLoader.kt")
        include("eu/kanade/tachiyomi/**")
        exclude("eu/kanade/tachiyomi/util/ImageDecoder.kt")
        include("tachiyomi/**")
        include("mihon/**")
        include("app/dandelion/reader/data/BookFormat.kt")
        include("app/dandelion/reader/data/DrawingSupport.kt")
        include("app/dandelion/reader/data/LocalBookMetadataExtractor.kt")
        include("app/dandelion/reader/data/LocalComicSupport.kt")
        include("app/dandelion/reader/data/LocalCoverFraming.kt")
        include("app/dandelion/reader/data/LocalFolderSupport.kt")
        include("app/dandelion/reader/data/LocalTitleExtractor.kt")
        include("app/dandelion/reader/data/PaperReadingLayout.kt")
        include("app/dandelion/reader/data/PdfHighlightSupport.kt")
        include("app/dandelion/reader/ui/AnnotationExportDialog.kt")
        include("app/dandelion/reader/ui/HighlighterColorPicker.kt")
        include("app/dandelion/reader/ui/Symbols.kt")
        include("app/dandelion/reader/i18n/**")
    }
    into(layout.buildDirectory.dir("generated/shared-src"))
}

val syncSharedResources by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/main/resources")) {
        include("ai/**")
    }
    into(layout.buildDirectory.dir("generated/shared-res"))
}

sourceSets {
    main {
        kotlin {
            srcDir("src/main/kotlin")
            srcDir(syncSharedSources)
        }
        resources {
            srcDir(syncSharedResources)
        }
    }
}

val windowsRuntimeOnly by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

val pdfiumVersion = "chromium-8230"
val pdfiumCacheDir = file("${gradle.gradleUserHomeDir}/caches/dandelion-pdfium/$pdfiumVersion")

fun ensurePdfiumArchive(fileName: String, url: String, expectedSha256: String): File {
    pdfiumCacheDir.mkdirs()
    val target = File(pdfiumCacheDir, fileName)
    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { inp ->
            val buf = ByteArray(32768)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
    if (!target.isFile || sha256(target) != expectedSha256) {
        val tmp = File(pdfiumCacheDir, "$fileName.part")
        URI(url).toURL().openStream().use { inp ->
            tmp.outputStream().use { out -> inp.copyTo(out) }
        }
        val actual = sha256(tmp)
        check(actual == expectedSha256) {
            "SHA-256 mismatch for $fileName: expected $expectedSha256, got $actual"
        }
        tmp.renameTo(target)
    }
    return target
}

val pdfiumLinuxNativesJar by tasks.registering(Jar::class) {
    archiveFileName.set("pdfium-natives-linux-x64-$pdfiumVersion.jar")
    destinationDirectory.set(layout.buildDirectory.dir("pdfium-natives"))
    from({
        val tgz = ensurePdfiumArchive(
            fileName = "pdfium-linux-x64.tgz",
            url = "https://github.com/bblanchon/pdfium-binaries/releases/download/chromium/8230/pdfium-linux-x64.tgz",
            expectedSha256 = "c6574db9540041abed514ec5ab51a764a281b9c36bee764b81397ac39ead63a8",
        )
        tarTree(resources.gzip(tgz)).matching { include("lib/libpdfium.so") }
    }) {
        eachFile { path = "native/linux-x64/libpdfium.so" }
        includeEmptyDirs = false
    }
}

val pdfiumWindowsNativesJar by tasks.registering(Jar::class) {
    archiveFileName.set("pdfium-natives-windows-x64-$pdfiumVersion.jar")
    destinationDirectory.set(layout.buildDirectory.dir("pdfium-natives"))
    from({
        val tgz = ensurePdfiumArchive(
            fileName = "pdfium-win-x64.tgz",
            url = "https://github.com/bblanchon/pdfium-binaries/releases/download/chromium/8230/pdfium-win-x64.tgz",
            expectedSha256 = "87e9e231c61305fb571cd18e2fa19f9d95a2f3604bd2214a82153da9bfaebdfa",
        )
        tarTree(resources.gzip(tgz)).matching { include("bin/pdfium.dll") }
    }) {
        eachFile { path = "native/windows-x64/pdfium.dll" }
        includeEmptyDirs = false
    }
}

dependencies {
    implementation("org.jsoup:jsoup:1.21.2")
    windowsRuntimeOnly("org.jsoup:jsoup:1.21.2")
    runtimeOnly(files(pdfiumLinuxNativesJar))
    windowsRuntimeOnly(files(pdfiumWindowsNativesJar))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.compose.foundation:foundation:1.10.0")
    implementation("org.jetbrains.compose.ui:ui:1.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json-okio:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("com.squareup.okhttp3:okhttp-brotli:5.3.2")
    implementation("com.squareup.okhttp3:okhttp-zstd:5.3.2")
    implementation("io.reactivex:rxjava:1.3.8")
    implementation("uy.kohesive.injekt:injekt-core:1.16.1")
    implementation("org.mozilla:rhino:1.8.0")
    implementation("de.femtopedia.dex2jar:dex-translator:2.4.39")
    implementation("org.json:json:20250517")
    implementation("net.sf.kxml:kxml2:2.3.0")
    implementation("org.xerial:sqlite-jdbc:3.53.4.0")
    implementation("org.apache.pdfbox:pdfbox:3.0.8")
    implementation("org.apache.pdfbox:jbig2-imageio:3.0.4")
    implementation("com.twelvemonkeys.imageio:imageio-jpeg:3.12.0")
    implementation("com.github.jai-imageio:jai-imageio-jpeg2000:1.4.0")
    implementation("net.java.dev.jna:jna:5.19.1")
    implementation("net.java.dev.jna:jna-platform:5.19.1")
    implementation("com.dylibso.chicory:runtime:1.7.5")
    implementation("com.dylibso.chicory:wasi:1.7.5")
    implementation("com.microsoft.onnxruntime:onnxruntime:1.23.2")
    implementation("io.github.realburst:unrar5j:v3.0.1")

    // Windows x64 runtime classpath for cross-platform Windows portable packaging
    windowsRuntimeOnly(compose.desktop.windows_x64)
    windowsRuntimeOnly("org.jetbrains.compose.material3:material3:1.9.0")
    windowsRuntimeOnly("org.jetbrains.compose.foundation:foundation:1.10.0")
    windowsRuntimeOnly("org.jetbrains.compose.ui:ui:1.10.0")
    windowsRuntimeOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    windowsRuntimeOnly("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    windowsRuntimeOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    windowsRuntimeOnly("org.jetbrains.kotlinx:kotlinx-serialization-json-okio:1.9.0")
    windowsRuntimeOnly("com.squareup.okhttp3:okhttp:5.3.2")
    windowsRuntimeOnly("com.squareup.okhttp3:okhttp-brotli:5.3.2")
    windowsRuntimeOnly("com.squareup.okhttp3:okhttp-zstd:5.3.2")
    windowsRuntimeOnly("io.reactivex:rxjava:1.3.8")
    windowsRuntimeOnly("uy.kohesive.injekt:injekt-core:1.16.1")
    windowsRuntimeOnly("org.mozilla:rhino:1.8.0")
    windowsRuntimeOnly("de.femtopedia.dex2jar:dex-translator:2.4.39")
    windowsRuntimeOnly("org.json:json:20250517")
    windowsRuntimeOnly("net.sf.kxml:kxml2:2.3.0")
    windowsRuntimeOnly("org.xerial:sqlite-jdbc:3.53.4.0")
    windowsRuntimeOnly("org.apache.pdfbox:pdfbox:3.0.8")
    windowsRuntimeOnly("org.apache.pdfbox:jbig2-imageio:3.0.4")
    windowsRuntimeOnly("com.twelvemonkeys.imageio:imageio-jpeg:3.12.0")
    windowsRuntimeOnly("com.github.jai-imageio:jai-imageio-jpeg2000:1.4.0")
    windowsRuntimeOnly("net.java.dev.jna:jna:5.19.1")
    windowsRuntimeOnly("net.java.dev.jna:jna-platform:5.19.1")
    windowsRuntimeOnly("com.dylibso.chicory:runtime:1.7.5")
    windowsRuntimeOnly("com.dylibso.chicory:wasi:1.7.5")
    windowsRuntimeOnly("com.microsoft.onnxruntime:onnxruntime:1.23.2")
    windowsRuntimeOnly("io.github.realburst:unrar5j:v3.0.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:5.3.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

fun jarContentHash(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(16384)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().take(6).joinToString("") { "%02x".format(it) }
}

tasks.register<Sync>("stageWindowsLibs") {
    dependsOn(tasks.named("jar"))
    // Use unique content-hashed filenames for dependency JARs so identically named artifacts
    // from different Maven groups (e.g. androidx.compose.runtime:runtime-desktop vs
    // org.jetbrains.compose.runtime:runtime-desktop) never overwrite or exclude each other.
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(tasks.named("jar"))
    from(windowsRuntimeOnly) {
        eachFile {
            val src = file
            val baseName = src.nameWithoutExtension
            val ext = src.extension
            name = "$baseName-${jarContentHash(src)}.$ext"
        }
    }
    into(layout.buildDirectory.dir("windows-stage/lib"))

    doLast {
        val libDir = destinationDir
        val jars = libDir.listFiles { f -> f.isFile && f.extension.equals("jar", ignoreCase = true) }
            ?.toList().orEmpty()
        val expectedCount = windowsRuntimeOnly.files.size + 1
        check(jars.size == expectedCount) {
            "Expected $expectedCount staged Windows JARs in $libDir, found ${jars.size}"
        }
        val requiredEntries = mutableSetOf(
            "app/dandelion/reader/desktop/MainKt.class",
            "androidx/compose/runtime/Composer.class",
            "androidx/compose/runtime/saveable/Saver.class",
            "androidx/compose/ui/window/Application_desktopKt.class",
            "org/jetbrains/skiko/SkiaLayer.class",
            "org/sqlite/JDBC.class",
            "org/jsoup/Jsoup.class",
            "com/twelvemonkeys/imageio/plugins/jpeg/JPEGImageReader.class",
            "org/apache/pdfbox/jbig2/JBIG2ImageReader.class",
            "skiko-windows-x64.dll",
            "native/windows-x64/pdfium.dll",
            "ai/micropython-wasi.wasm",
            "com/dylibso/chicory/runtime/Instance.class",
            "ai/onnxruntime/OrtEnvironment.class",
            "eu/kanade/tachiyomi/source/Source.class",
            "com/googlecode/d2j/dex/Dex2jar.class",
            "be/stef/rar/RarArchive.class",
            "dandelion-reader.svg",
            "dandelion-reader.png",
        )
        for (jar in jars) {
            ZipFile(jar).use { zf ->
                val iter = requiredEntries.iterator()
                while (iter.hasNext()) {
                    if (zf.getEntry(iter.next()) != null) {
                        iter.remove()
                    }
                }
            }
            if (requiredEntries.isEmpty()) break
        }
        check(requiredEntries.isEmpty()) {
            "Staged Windows classpath is missing required runtime entries: $requiredEntries"
        }
        logger.lifecycle("Verified ${jars.size} Windows JARs in ${libDir.absolutePath}")
    }
}

tasks.register<JavaExec>("generateWindowsIcon") {
    group = "build"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.dandelion.reader.desktop.IconGeneratorKt")
    args(file("src/main/resources/dandelion-reader.ico").absolutePath)
}

compose.desktop {
    application {
        mainClass = "app.dandelion.reader.desktop.MainKt"
        jvmArgs += listOf(
            "-Xmx768m",
            "-XX:+UseG1GC",
            "-XX:+ExplicitGCInvokesConcurrent",
            "-XX:MaxHeapFreeRatio=25",
            "-XX:MinHeapFreeRatio=10",
            "-XX:G1PeriodicGCInterval=15000",
            "-XX:SoftRefLRUPolicyMSPerMB=50",
            "-Dskiko.gpu.resourceCacheLimit=67108864",
            "-Xrs",
            "-XX:-CreateCoredumpOnCrash",
        )
        if (System.getProperty("os.name", "").lowercase().contains("linux")) {
            jvmArgs += "-XX:ErrorFile=/tmp/dandelion-reader-hs_err_pid%p.log"
        }
        providers.gradleProperty("desktopJavaHome").orNull?.takeIf { it.isNotBlank() }?.let { customJdk ->
            javaHome = customJdk
        }

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb)
            packageName = "Dandelion Reader"
            packageVersion = "3.14.2"
            description = "A quiet, native reader for Books (Calibre-Web OPDS, Local PDFs/EPUBs, Shelfmark) and Manga (Local Mihon Extensions & Suwayomi-Server)."
            vendor = "Dandelion Reader"
            copyright = "Copyright (c) Dandelion Reader contributors"

            modules(
                "java.sql",
                "java.desktop",
                "java.naming",
                "java.logging",
                "jdk.unsupported",
            )

            windows {
                menu = true
                shortcut = true
                dirChooser = true
                perUserInstall = true
                menuGroup = "Dandelion Reader"
                upgradeUuid = "8d3e4f9a-7b1c-4e2a-9c5d-3a6b7c8d9e0f"
                val ico = file("src/main/resources/dandelion-reader.ico")
                if (ico.isFile) {
                    iconFile.set(ico)
                }
            }

            linux {
                packageName = "dandelion-reader"
                debMaintainer = "dandelionagentbot@gmail.com"
                menuGroup = "Office;Education;Viewer;"
                appCategory = "Office"
                shortcut = true
                val png = file("src/main/resources/dandelion-reader.png")
                if (png.isFile) {
                    iconFile.set(png)
                }
            }

            fileAssociation(mimeType = "application/epub+zip", extension = "epub", description = "EPUB Book")
            fileAssociation(
                mimeType = "application/pdf",
                extension = "pdf",
                description = "PDF Document",
            )
            fileAssociation(mimeType = "application/vnd.comicbook+zip", extension = "cbz", description = "CBZ Comic Archive")
            fileAssociation(mimeType = "application/vnd.comicbook-rar", extension = "cbr", description = "CBR Comic Archive")
        }
    }
}

tasks.register<JavaExec>("renderScreenshots") {
    group = "verification"
    description = "Renders high-resolution headless desktop UI screenshots using Compose Skiko."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.dandelion.reader.desktop.ScreenshotRendererKt")
    val outDir = providers.gradleProperty("screenshotOutDir")
        .orElse(rootProject.layout.projectDirectory.dir("docs/screenshots/desktop").asFile.absolutePath)
    args(outDir.get())
}
