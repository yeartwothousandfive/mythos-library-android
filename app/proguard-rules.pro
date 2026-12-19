# Keep Kotlinx Serialization generated serializers & DTOs
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.mythos.library.core.network.**$$serializer { *; }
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

# Keep WebView @JavascriptInterface bridge methods for offline EPUB/MOBI reader
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# OkHttp / Okio optional platform classes
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
