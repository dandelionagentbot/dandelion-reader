-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations,Exceptions
# PDFBox optional JPEG2000 codec and BouncyCastle encryption handlers
# (rendering uses Android's platform PdfRenderer).
-dontwarn com.gemalto.jp2.JP2Decoder
-dontwarn com.gemalto.jp2.JP2Encoder
-dontwarn org.bouncycastle.**

# Chicory WASI runtime compile-time annotations and desktop-only System.Logger
# (Android uses LocalPythonRunner's custom Logger and Chicory's isAndroid() guard).
-dontwarn com.dylibso.chicory.annotations.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn java.lang.System$Logger
-dontwarn java.lang.System$Logger$Level

# Mihon / Tachiyomi extension host ABI (dynamically loaded extension APKs link against these at runtime)
-keep class eu.kanade.tachiyomi.source.** { *; }
-keep class eu.kanade.tachiyomi.network.** { *; }
-keep class eu.kanade.tachiyomi.util.** { *; }
-keep class eu.kanade.tachiyomi.AppInfo { *; }
-keep class tachiyomi.core.common.** { *; }
-keep class mihon.core.common.** { *; }
-keep class uy.kohesive.injekt.** { *; }
-keep class * extends uy.kohesive.injekt.api.FullTypeReference { *; }
-keep class * implements uy.kohesive.injekt.api.TypeReference { *; }
-keep class rx.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-keep class org.jsoup.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class kotlinx.serialization.** { *; }
-keep class androidx.preference.** { *; }
# Extensions are compiled Kotlin and link against the host's Kotlin stdlib and coroutines at runtime,
# so these must keep their original names and public signatures (matches Mihon's own keep rules).
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class kotlin.Metadata { *; }
-dontwarn kotlin.**
-dontwarn kotlinx.coroutines.**
-dontwarn rx.**
-dontwarn org.mozilla.javascript.**
-dontwarn uy.kohesive.injekt.**
-dontwarn okio.**
-dontwarn okhttp3.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn com.github.luben.zstd.**

# ONNX Runtime Android JNI bindings for on-device Supertonic 3 Read Aloud
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

