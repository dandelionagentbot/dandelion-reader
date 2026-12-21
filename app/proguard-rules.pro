-keepattributes Signature,InnerClasses,EnclosingMethod
# PDFBox optional JPEG2000 codec and BouncyCastle encryption handlers
# (rendering uses Android's platform PdfRenderer).
-dontwarn com.gemalto.jp2.JP2Decoder
-dontwarn com.gemalto.jp2.JP2Encoder
-dontwarn org.bouncycastle.**
