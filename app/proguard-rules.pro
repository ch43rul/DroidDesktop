# Keep JS bridge methods exposed to CanvaWebView
-keepattributes *Annotation*
-keepclassmembers class com.canvalite.desktop.webview.CanvaJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
