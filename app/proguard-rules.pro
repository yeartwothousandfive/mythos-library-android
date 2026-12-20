# Keep source file names, line numbers, and app class names for actionable release logs
-keepattributes SourceFile,LineNumberTable
-keepnames class com.mythos.library.**

# Keep Kotlinx Serialization generated & custom serializers and DTOs
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.mythos.library.core.network.**$$serializer { *; }
-keep class com.mythos.library.core.network.*Serializer { *; }
-keepclassmembers class com.mythos.library.core.network.** {
    *** Companion;
}
-keepclasseswithmembers class com.mythos.library.core.network.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Retrofit service interfaces & generic signatures
-keepattributes Signature, Exceptions
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-keep class com.mythos.library.core.network.MythosApiService { *; }

# Native EPUB/MOBI/AZW3 reader parser (jsoup optional compile-time annotations/regex engine)
-dontwarn com.google.re2j.**
-dontwarn org.jspecify.**

# Sherpa-ONNX offline neural TTS JNI bridge
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Apache Commons Compress optional codec classes
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**

# OkHttp / Okio optional platform classes
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
