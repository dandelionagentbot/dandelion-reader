import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

val releaseSigningProperties: Properties? = run {
    val candidates = listOfNotNull(
        System.getenv("DANDELION_SIGNING_PROPERTIES")?.takeIf { it.isNotBlank() }?.let(::file),
        rootProject.file("signing.properties"),
        file("${System.getProperty("user.home")}/.config/dandelion-reader/signing.properties"),
    )
    val propsFile = candidates.firstOrNull { it.isFile }
    if (propsFile != null) {
        Properties().apply { FileInputStream(propsFile).use(::load) }
    } else {
        val storePath = System.getenv("DANDELION_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
        val storePass = System.getenv("DANDELION_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
        val alias = System.getenv("DANDELION_KEY_ALIAS")?.takeIf { it.isNotBlank() }
        val keyPass = System.getenv("DANDELION_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
        if (storePath != null && storePass != null && alias != null && keyPass != null) {
            Properties().apply {
                setProperty("storeFile", storePath)
                setProperty("storePassword", storePass)
                setProperty("keyAlias", alias)
                setProperty("keyPassword", keyPass)
            }
        } else null
    }
}

android {
    namespace = "app.dandelion.reader"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "app.dandelion.reader"
        minSdk = 28
        targetSdk = 36
        versionCode = 53
        versionName = "3.14.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    val hasReleaseKey = releaseSigningProperties?.getProperty("storeFile")?.let { file(it).isFile } == true
    if (hasReleaseKey) {
        signingConfigs {
            create("release") {
                val props = releaseSigningProperties!!
                storeFile = file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            freeCompilerArgs.add("-Xcontext-parameters")
        }
    }
    buildFeatures { compose = true; buildConfig = true; aidl = false }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "2g"
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            // Preserve the build host's proxy and CA settings in Robolectric's SDK downloader.
            listOf("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort", "http.nonProxyHosts", "javax.net.ssl.trustStore").forEach { key ->
                System.getProperty(key)?.let { value -> it.systemProperty(key, value) }
            }
        }
    }
    packaging { resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/INDEX.LIST", "/META-INF/DEPENDENCIES") }
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation("org.jsoup:jsoup:1.21.2")
    implementation(platform("androidx.compose:compose-bom:2025.11.01"))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.room:room-runtime:2.8.3")
    implementation("androidx.room:room-ktx:2.8.3")
    ksp("androidx.room:room-compiler:2.8.3")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.work:work-runtime-ktx:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json-okio:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("com.squareup.okhttp3:okhttp-brotli:5.3.2")
    implementation("com.squareup.okhttp3:okhttp-zstd:5.3.2")
    implementation("io.reactivex:rxjava:1.3.8")
    implementation("uy.kohesive.injekt:injekt-core:1.16.1")
    implementation("org.mozilla:rhino:1.8.0")
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") {
        // Unprotected PDFs only; excluding BouncyCastle saves ~4 MB and avoids unused TLS lint warnings.
        exclude(group = "org.bouncycastle")
    }
    implementation("com.dylibso.chicory:runtime:1.7.5")
    implementation("com.dylibso.chicory:wasi:1.7.5")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")
    implementation("io.github.realburst:unrar5j:v3.0.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:5.3.2")
    testImplementation("com.squareup.okhttp3:okhttp-tls:5.3.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test:core-ktx:1.7.0")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:5.3.2")
}
