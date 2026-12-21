# v2.12.48 開啟 R8 minify：保留 JS Bridge、AppWidget Provider 同 WorkManager 反射建立嘅 Worker／Receiver。
-keepclassmembers class com.hkbuseta.widget.WidgetBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.hkbuseta.widget.WidgetBridge { *; }
-keep class com.hkbuseta.widget.BusWidgetProvider { *; }
-keep class com.hkbuseta.widget.WidgetUpdateWorker { <init>(...); }
-keep class com.hkbuseta.widget.BoardingSearchWorker { <init>(...); }
-keep class com.hkbuseta.widget.BoardingExpiryWorker { <init>(...); }
-keep class com.hkbuseta.widget.*Receiver { <init>(); }
-keep class com.hkbuseta.widget.NextBusApplication { <init>(); }
