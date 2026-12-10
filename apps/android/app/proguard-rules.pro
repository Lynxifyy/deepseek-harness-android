# The WebView bridge is called from page JavaScript by name.
-keepclassmembers class ai.deepseek.dsh.android.AndroidBridge {
    @android.webkit.JavascriptInterface <methods>;
}
