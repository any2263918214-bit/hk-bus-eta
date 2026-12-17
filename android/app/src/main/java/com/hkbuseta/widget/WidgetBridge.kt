package com.hkbuseta.widget

import android.content.Context
import android.webkit.JavascriptInterface

/**
 * 網頁 window.HKWidgetBridge 嘅原生接口。
 * 現階段 Pro 與免費功能合併：isPro() 固定回傳 true，未接入付款。
 */
class WidgetBridge(context: Context) {
    private val appContext = context.applicationContext

    @JavascriptInterface
    fun sync(json: String?): Boolean {
        if (json.isNullOrBlank()) return false
        if (json.length > 2_000_000) return false
        val before = WidgetStore.getFavorites(appContext)
        val count = WidgetStore.saveSync(appContext, json)
        if (count < 0) return false
        val after = WidgetStore.getFavorites(appContext)
        WidgetRenderer.renderAll(appContext)
        WidgetRefreshScheduler.ensurePeriodic(appContext)
        WidgetRefreshScheduler.scheduleTick(appContext)
        // 收藏內容一變就即時刷新；只係步行分鐘或位置變就最多 45 秒一次，避免過密請求官方 ETA
        WidgetRefreshScheduler.scheduleImmediate(appContext, force = before != after)
        return true
    }

    @JavascriptInterface
    fun requestWidgetRefresh(): Boolean {
        WidgetRenderer.renderAll(appContext, refreshing = true)
        WidgetRefreshScheduler.scheduleImmediate(appContext)
        return true
    }

    @JavascriptInterface
    fun appVersion(): String = BuildConfig.VERSION_NAME

    /** 暫時全部免費，等真正接入 Play Billing 先再按訂閱狀態回傳。 */
    @JavascriptInterface
    fun isPro(): Boolean = true
}