-dontobfuscate
-dontoptimize

# The QR pairing stack uses provider/service loading and JNI-backed TLS.
-keep class org.bouncycastle.** { *; }
-keep class org.conscrypt.** { *; }
-keep class com.flyfish233.crypto.spake2.** { *; }
