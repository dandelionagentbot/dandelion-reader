-keepattributes Signature,InnerClasses,EnclosingMethod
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

