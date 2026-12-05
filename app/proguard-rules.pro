# Media3 and OkHttp ship their own consumer rules. Nothing of ours is reflected on.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# The hidden WebView calls these by name (JsEngine.Host): keep them.
-keepclassmembers class app.tubereway.js.JsEngine$Host { @android.webkit.JavascriptInterface <methods>; }
-keep class app.tubereway.js.JsEngine$Host

# Hardening: rename and flatten everything that is not an entry point, and drop
# every log call from the release build (no URL, host or video id is ever written to the log).
-repackageclasses ''
-allowaccessmodification
-overloadaggressively
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int println(...);
}
-renamesourcefileattribute ''
-keepattributes !SourceFile,!LineNumberTable
