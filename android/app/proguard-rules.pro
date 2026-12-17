# 当前版本未开启混淆；如后续开启 minify，保留 JS Bridge 方法即可。
-keepclassmembers class com.hkbuseta.widget.WidgetBridge {
    @android.webkit.JavascriptInterface <methods>;
}