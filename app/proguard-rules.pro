# Project-specific ProGuard / R8 rules
-keepattributes *Annotation*
-keepattributes Signature, InnerClasses, EnclosingMethod

# kotlinx.serialization
-keep,allowobfuscation,allowshrinking interface kotlinx.serialization.KSerializer
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.basilyok.looprec.model.**$$serializer { *; }
-keep,includedescriptorclasses class com.basilyok.looprec.data.**$$serializer { *; }
-keep,includedescriptorclasses class com.basilyok.looprec.update.**$$serializer { *; }
-keepclassmembers class com.basilyok.looprec.model.** {
    *** Companion;
}
-keepclassmembers class com.basilyok.looprec.data.** {
    *** Companion;
}
-keepclassmembers class com.basilyok.looprec.update.** {
    *** Companion;
}
-keepclasseswithmembers class com.basilyok.looprec.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.basilyok.looprec.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.basilyok.looprec.update.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.basilyok.looprec.** { *; }

# ONNX Runtime native bindings
-keep class ai.onnxruntime.** { *; }

# Google Play Services Auth / Identity
-keep class com.google.android.gms.auth.** { *; }
-keep class com.google.android.gms.common.** { *; }

# OkHttp / Okio optional platform warnings
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
