import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    jvmToolchain(21)
}

val syncSharedSources by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/main/java")) {
        include("app/dandelion/reader/network/**")
        include("app/dandelion/reader/ui/Symbols.kt")
        include("app/dandelion/reader/i18n/**")
    }
    into(layout.buildDirectory.dir("generated/shared-src"))
}

sourceSets {
    main {
        kotlin {
            srcDir("src/main/kotlin")
            srcDir(syncSharedSources)
        }
    }
}

val windowsRuntimeOnly by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.compose.foundation:foundation:1.10.0")
    implementation("org.jetbrains.compose.ui:ui:1.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20250517")
    implementation("net.sf.kxml:kxml2:2.3.0")
    implementation("org.xerial:sqlite-jdbc:3.53.4.0")
    implementation("org.apache.pdfbox:pdfbox:3.0.8")
    implementation("net.java.dev.jna:jna:5.19.1")
    implementation("net.java.dev.jna:jna-platform:5.19.1")

    // Windows x64 runtime classpath for cross-platform Windows portable packaging
    windowsRuntimeOnly(compose.desktop.windows_x64)
    windowsRuntimeOnly("org.jetbrains.compose.material3:material3:1.9.0")
    windowsRuntimeOnly("org.jetbrains.compose.foundation:foundation:1.10.0")
    windowsRuntimeOnly("org.jetbrains.compose.ui:ui:1.10.0")
    windowsRuntimeOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    windowsRuntimeOnly("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    windowsRuntimeOnly("com.squareup.okhttp3:okhttp:4.12.0")
    windowsRuntimeOnly("org.json:json:20250517")
    windowsRuntimeOnly("net.sf.kxml:kxml2:2.3.0")
    windowsRuntimeOnly("org.xerial:sqlite-jdbc:3.53.4.0")
    windowsRuntimeOnly("org.apache.pdfbox:pdfbox:3.0.8")
    windowsRuntimeOnly("net.java.dev.jna:jna:5.19.1")
    windowsRuntimeOnly("net.java.dev.jna:jna-platform:5.19.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

tasks.register<Sync>("stageWindowsLibs") {
    dependsOn(tasks.named("jar"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(tasks.named("jar"))
    from(windowsRuntimeOnly)
    into(layout.buildDirectory.dir("windows-stage/lib"))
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

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb)
            packageName = "Dandelion Reader"
            packageVersion = "3.1.0"
            description = "A quiet, native reader for Books (Calibre-Web OPDS, Local PDFs, Shelfmark) and Manga (Suwayomi-Server)."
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

            fileAssociation(
                mimeType = "application/pdf",
                extension = "pdf",
                description = "PDF Document",
            )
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
