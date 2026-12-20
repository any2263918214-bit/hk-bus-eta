package com.hkbuseta.widget

import android.app.Activity
import android.os.Bundle
import android.util.Log

/**
 * 透明中轉 Activity：只負責接收小工具「刷新」點擊，觸發即時 ETA 抓取後立即 finish。
 *
 * 為什麼不用廣播：Android 15/16 上 App 被強制停止（stopped state）後，
 * 小工具 PendingIntent 廣播到已停止的套件即使加 FLAG_INCLUDE_STOPPED_PACKAGES 亦可能被丟棄，
 * 結果跌返去 widget_root 的「開啟 App」點擊。使用者點小工具屬明確互動，
 * 用 PendingIntent.getActivity 開啟透明 Activity 可以可靠喚醒，又唔會打開主畫面。
 */
class WidgetRefreshActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val ctx = applicationContext
            WidgetRefreshScheduler.ensurePeriodic(ctx)
            WidgetRefreshScheduler.scheduleTick(ctx)
            if (WidgetRefreshScheduler.isInteractive(ctx)) {
                WidgetRenderer.renderAll(ctx, refreshing = true)
                WidgetRefreshScheduler.scheduleImmediate(ctx, force = true)
            }
        } catch (e: Exception) {
            Log.w("NextBusWidget", "widget refresh trampoline failed", e)
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
