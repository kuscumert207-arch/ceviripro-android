-keep class com.ceviripro.android.ui.BrowserFragment$CeviriJsBridge { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
