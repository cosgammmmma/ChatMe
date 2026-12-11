# Keep RaTeX JNI bridge, exception, and kotlinx.serialization DTOs intact under R8
-keep class io.ratex.** { *; }

# PDFBox-Android relies on reflection for certain PDFBox/BouncyCastle classes and references optional desktop classes
-dontwarn org.bouncycastle.**
-dontwarn com.tom_roush.pdfbox.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-keep class com.tom_roush.pdfbox.pdmodel.encryption.** { *; }

# Keep AndroidX Security / Tink keyset classes intact
-dontwarn com.google.crypto.tink.**
