-dontobfuscate
-dontoptimize

# The QR pairing stack uses provider/service loading and JNI-backed TLS.
-keep class org.bouncycastle.** { *; }
-keep class org.conscrypt.** { *; }
-keep class com.flyfish233.crypto.spake2.** { *; }

# Bouncy Castle bundles optional JNDI/LDAP certificate-discovery integrations.
# Android does not provide javax.naming; these integrations are not used by ADB TLS.
-dontwarn javax.naming.**
