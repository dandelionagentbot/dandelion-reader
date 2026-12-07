-keepattributes Signature,InnerClasses,EnclosingMethod
# PDFBox optional JPEG2000 decoder and BouncyCastle encryption handlers (unprotected PDFs only;
# rendering uses Android's platform PdfRenderer).
-dontwarn com.gemalto.jp2.JP2Decoder
-dontwarn org.bouncycastle.**
