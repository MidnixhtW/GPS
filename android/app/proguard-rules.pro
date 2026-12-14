# Private Nav release rules. R8 runs with proguard-android-optimize.txt plus the consumer rules every
# library ships; these repeat or widen the ones that matter at runtime and can't be checked without a device.

# Ferrostar's Rust core is reached through JNA + uniffi. Ferrostar's own consumer rules say these "need
# validation from a publishing app", so they are repeated here.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.ferrostar.** { *; }
-dontwarn java.awt.**

# MapLibre's native renderer calls back into many Java classes by name (JNI). Its consumer rules list some;
# keep the whole package so a missed one can't crash only in release builds.
-keep class org.maplibre.android.** { *; }
-keep class org.maplibre.geojson.** { *; }

# kotlinx.serialization: keep generated serializers for our @Serializable classes.
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keep,includedescriptorclasses class org.privatenav.**$$serializer { *; }
-keepclassmembers @kotlinx.serialization.Serializable class org.privatenav.** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class org.privatenav.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp's optional TLS providers are not on Android.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Pack signatures (core/pack/SignatureVerifier): BouncyCastle's lightweight Ed25519. Kept whole so R8 can't strip
# a code path only a real signature reaches; `-dontwarn org.bouncycastle.**` above stays for the JCA parts we don't use.
-keep class org.bouncycastle.math.ec.rfc8032.** { *; }
-keep class org.bouncycastle.crypto.signers.Ed25519Signer { *; }
-keep class org.bouncycastle.crypto.params.Ed25519PublicKeyParameters { *; }

# valhalla-mobile calls its HTTP client's get/head from C++ (the AAR keeps the base class's). Our offline client's
# overrides must survive with the same names, or a call would reach the base class, which opens a connection.
-keep class org.privatenav.app.routing.OfflineValhalla$Offline { *; }
