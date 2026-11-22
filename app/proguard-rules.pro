# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.panpan.tsukimi.**$$serializer { *; }
-keepclassmembers class com.panpan.tsukimi.** {
    *** Companion;
}
-keepclasseswithmembers class com.panpan.tsukimi.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# WebView JS 桥
-keepclassmembers class com.panpan.tsukimi.data.resolve.** {
    @android.webkit.JavascriptInterface <methods>;
}

# JsoupXpath 依赖 antlr 反射
-keep class org.seimicrawler.xpath.** { *; }
-keep class org.antlr.v4.runtime.** { *; }
-dontwarn org.seimicrawler.xpath.**
-dontwarn org.antlr.v4.**
-dontwarn org.slf4j.**
-dontwarn org.apache.commons.**

# OkHttp / NanoHTTPD
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn fi.iki.elonen.**
