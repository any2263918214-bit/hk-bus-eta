package com.hkbuseta.widget

import android.content.Context
import android.webkit.JavascriptInterface

/**
 * 網頁 window.HKWidgetBridge 嘅原生接口。
 * 現階段 Pro 與免費功能合併：isPro() 固定回傳 true，未接入付款。
 */
class WidgetBridge(context: Context, private val activity: MainActivity? = null) {
    private val appContext = context.applicationContext

    /** v2.12.48：WebView 唔係停喺白名單頁面（或正載入外部內容）時，一律拒絕寫入類 JS Bridge 呼叫。 */
    private fun untrustedPage(): Boolean = activity != null && !activity.isTrustedPage()

    @JavascriptInterface
    fun sync(json: String?): Boolean {
        if (untrustedPage()) return false
        if (json.isNullOrBlank()) return false
        if (json.length > 2_000_000) return false
        val before = WidgetStore.getFavorites(appContext)
        val beforeCommute = commuteKey(WidgetStore.getCommute(appContext))
        val count = WidgetStore.saveSync(appContext, json)
        if (count < 0) return false
        val after = WidgetStore.getFavorites(appContext)
        val favoritesChanged = before.map { it.etaIdentity() } != after.map { it.etaIdentity() }
        val commuteChanged = beforeCommute != commuteKey(WidgetStore.getCommute(appContext))
        // v2.12.43：通勤設定一改，舊出門教練事件同通知即刻收起，避免殘留上一個設定嘅提示
        if (commuteChanged) {
            try {
                BoardingManager.cancelStale(appContext, WidgetStore.getCommute(appContext), System.currentTimeMillis())
            } catch (e: Exception) { }
        }
        WidgetRenderer.renderAll(appContext)
        WidgetRefreshScheduler.ensurePeriodic(appContext)
        WidgetRefreshScheduler.scheduleTick(appContext)
        // 收藏內容一變（或出門教練設定改咗）就即時刷新；只係步行分鐘或位置變就最多 45 秒一次，避免過密請求官方 ETA
        WidgetRefreshScheduler.scheduleImmediate(appContext, force = favoritesChanged || commuteChanged)
        return true
    }

    /** 出門教練設定摘要：用嚟判斷今次同步係咪改咗路線／站／截止時間等，需要即時抓新 ETA。 */
    private fun commuteKey(s: com.hkbuseta.widget.CommuteSnapshot?): String {
        if (s == null) return ""
        // v2.12.41（P3-3）：補齊 MTR／轉乘／返程設定欄位，換線或改站即時刷新唔會被 45 秒節流拖住
        return listOf(
            s.routeKey, s.co, s.routeNo, s.bound, s.routeId, s.routeSeq.toString(),
            s.routeDest, s.destEn, s.boardStop, s.boardStopId, s.boardName,
            s.deadline, s.offWork, s.mode, s.firstKind, s.firstLine, s.firstStation,
            s.firstDests.joinToString(","),
            s.retRouteKey, s.retCo, s.retRouteNo, s.retBound, s.retRouteId, s.retRouteSeq.toString(),
            s.retRouteDest, s.retDestEn, s.retBoardStop, s.retBoardStopId, s.retBoardName,
            s.retWalkMin.toString(), s.retMode, s.retFirstKind, s.retMtrLine,
            s.retMtrStation, s.retMtrDests.joinToString(","),
            s.days.joinToString(","), s.bufferMin.toString(), s.savedAt.toString(),
            s.hasDest.toString(), s.destName
        ).joinToString("|")
    }

    @JavascriptInterface
    fun requestWidgetRefresh(): Boolean {
        if (untrustedPage()) return false
        WidgetRenderer.renderAll(appContext, refreshing = true)
        WidgetRefreshScheduler.scheduleImmediate(appContext)
        return true
    }

    @JavascriptInterface
    fun getLanguage(): String = Lang.get(appContext)

    /** 網頁切換簡體／繁體：寫入偏好、同步通知頻道並重繪所有小工具，網頁介面由 NextBusLang 即時轉換。 */
    @JavascriptInterface
    fun setLanguage(lang: String?): Boolean {
        if (untrustedPage()) return false
        Lang.set(appContext, lang)
        try { Lang.refreshChannels(appContext) } catch (e: Exception) { }
        try { WidgetRenderer.renderAll(appContext) } catch (e: Exception) { }
        return true
    }

    @JavascriptInterface
    fun appVersion(): String = BuildConfig.VERSION_NAME

    /** 由網頁在設定／測試下車提醒時呼叫，才要求 Android 13+ 通知權限。 */
    @JavascriptInterface
    fun ensureNotificationPermission(): Boolean {
        if (untrustedPage()) return false
        val act = activity ?: return false
        act.runOnUiThread { act.requestNotificationPermissionIfNeeded() }
        return true
    }

    /**
     * 網頁同步目前所有進行中的下車提醒（JSON 陣列）。空陣列會停止前景服務；
     * 有提醒時寫入本機並啟動 RideWatchService（只有服務未運行時才 start）。
     */
    @JavascriptInterface
    fun syncRides(json: String?): Boolean {
        if (untrustedPage()) return false
        val raw = json ?: "[]"
        if (raw.length > 300_000) return false
        return try {
            val arr = org.json.JSONArray(raw)
            val empty = arr.length() == 0
            appContext.getSharedPreferences("nextbus_ride_watch", Context.MODE_PRIVATE)
                .edit().putString("rides", if (empty) "[]" else arr.toString()).apply()
            if (empty) {
                RideWatchService.stop(appContext)
                true
            } else if (!RideWatchService.running) {
                RideWatchService.start(appContext)
            } else {
                true
            }
        } catch (e: Exception) {
            android.util.Log.w("NextBusRide", "syncRides invalid json", e)
            false
        }
    }

    /** v2.12.60：WebView 回到前台時回讀原生服務更新的行程進度（idx / lastFix / nFired）。 */
    @JavascriptInterface
    fun getRides(): String {
        if (untrustedPage()) return "[]"
        return try {
            appContext.getSharedPreferences("nextbus_ride_watch", Context.MODE_PRIVATE)
                .getString("rides", "[]") ?: "[]"
        } catch (e: Exception) {
            "[]"
        }
    }

    /** v2.12.60：讓網頁判斷 App 是否真的在前台，避免背景時網頁與原生服務同時發提醒。 */
    @JavascriptInterface
    fun isAppVisible(): Boolean = MainActivity.visible

    /** v2.12.60：定位／通知權限狀態，讓網頁顯示可見的失敗提示而不是靜默失效。 */
    @JavascriptInterface
    fun permissionStatus(): String {
        return try {
            val fine = androidx.core.content.ContextCompat.checkSelfPermission(
                appContext, android.Manifest.permission.ACCESS_FINE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val coarse = androidx.core.content.ContextCompat.checkSelfPermission(
                appContext, android.Manifest.permission.ACCESS_COARSE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val notif = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                androidx.core.content.ContextCompat.checkSelfPermission(
                    appContext, android.Manifest.permission.POST_NOTIFICATIONS
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            } else {
                androidx.core.app.NotificationManagerCompat.from(appContext).areNotificationsEnabled()
            }
            org.json.JSONObject()
                .put("location", fine || coarse)
                .put("fine", fine)
                .put("notifications", notif)
                .toString()
        } catch (e: Exception) {
            "{}"
        }
    }

    /** v2.12.60：開啟本 App 的系統設定頁，讓用戶修正定位／通知權限。 */
    @JavascriptInterface
    fun openAppSettings(): Boolean {
        if (untrustedPage()) return false
        return try {
            val intent = android.content.Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:" + appContext.packageName)
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
            true
        } catch (e: Exception) {
            android.util.Log.w("NextBusRide", "openAppSettings failed", e)
            false
        }
    }

    /** v2.12.60：使用原生通知渠道測試響鈴／震動（Android WebView 不支援頁面 Notification）。 */
    @JavascriptInterface
    fun testRideAlert(): Boolean {
        if (untrustedPage()) return false
        return try {
            RideWatchService.ensureChannels(appContext)
            RideWatchService.testAlert(appContext)
        } catch (e: Exception) {
            android.util.Log.w("NextBusRide", "testRideAlert failed", e)
            false
        }
    }

    @JavascriptInterface
    fun stopAllRideWatch(): Boolean {
        if (untrustedPage()) return false
        RideWatchService.stop(appContext)
        try {
            appContext.getSharedPreferences("nextbus_ride_watch", Context.MODE_PRIVATE)
                .edit().putString("rides", "[]").apply()
        } catch (e: Exception) {
            // ignore
        }
        return true
    }

    /** 隱私頁「清除所有本機資料」：清除同步收藏、小組件快照、下車提醒與通知。 */
    @JavascriptInterface
    fun clearLocalData(): Boolean {
        if (untrustedPage()) return false
        RideWatchService.stop(appContext)
        RideWatchService.cancelNotifications(appContext)
        BoardingManager.cancelAll(appContext)
        WidgetRefreshScheduler.cancelAll(appContext)
        try {
            appContext.getSharedPreferences("nextbus_ride_watch", Context.MODE_PRIVATE).edit().clear().apply()
            appContext.getSharedPreferences("hk_widget_prefs", Context.MODE_PRIVATE).edit().clear().apply()
        } catch (e: Exception) {
            android.util.Log.w("NextBusWidget", "clearLocalData failed", e)
            return false
        }
        try { WidgetRenderer.renderAll(appContext) } catch (e: Exception) { }
        return true
    }

    /** 暫時全部免費，等真正接入 Play Billing 先再按訂閱狀態回傳。 */
    @JavascriptInterface
    fun isPro(): Boolean = true

    /** 設定頁「匯出備份 JSON」：Android WebView 唔支援 blob 下載，改由原生寫入「下載」資料夾。 */
    @JavascriptInterface
    fun saveBackup(fileName: String?, content: String?): Boolean {
        if (untrustedPage()) return false
        if (content.isNullOrEmpty() || content.length > 500_000) return false
        val base = (fileName ?: "").replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
            .ifBlank { "nextbus-backup.json" }
        val name = if (base.endsWith(".json")) base else "$base.json"
        return try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/json")
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                    put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = appContext.contentResolver
                val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
                resolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                values.clear()
                values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } else {
                val dir = appContext.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir
                dir.mkdirs()
                java.io.File(dir, name).writeText(content, Charsets.UTF_8)
            }
            true
        } catch (e: Exception) {
            android.util.Log.w("NextBusWidget", "saveBackup failed", e)
            false
        }
    }

    // ================= v2.12.21 追蹤詳情頁橋接 =================
    /** 俾 Web 詳情頁讀取目前手動追蹤班次（只含官方 ETA／站點／目的地座標，冇資料時回 null）。 */
    @JavascriptInterface
    fun getTracking(): String? = WidgetStore.getTracking(appContext)?.toJson()?.toString()

    /** Web 詳情頁用戶確認「上咗車／落咗車／到達」，更新小工具追蹤卡狀態。 */
    @JavascriptInterface
    fun setTrackingStage(stage: String?): Boolean =
        if (untrustedPage()) false else BoardingManager.setTrackingStage(appContext, stage ?: "")

    /** Web 詳情頁將真實 GPS 定位時間回報，小工具只喺新鮮定位時顯示「地圖已定位」。 */
    @JavascriptInterface
    fun updateTrackingLocation(lat: Double, lon: Double, acc: Double, at: Long): Boolean =
        if (untrustedPage()) false else BoardingManager.updateTrackingLocation(appContext, lat, lon, at, acc)

    /** Web 詳情頁完成／結束追蹤。 */
    @JavascriptInterface
    fun finishTracking(): Boolean = if (untrustedPage()) false else BoardingManager.finishTracking(appContext)
}