package com.hkbuseta.widget

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 監聽系統亮屏／滅屏廣播。
 * ACTION_SCREEN_ON/OFF 喺 Android 8+ 主要靠動態註冊（NextBusApplication），
 * manifest 宣告只係額外保險；真正權威狀態仍然用 PowerManager.isInteractive() 覆核。
 */
class WidgetScreenReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            Intent.ACTION_SCREEN_ON -> {
                if (WidgetRefreshScheduler.isInteractive(context)) {
                    WidgetRefreshScheduler.onScreenOn(context)
                }
            }
            Intent.ACTION_SCREEN_OFF -> {
                WidgetRefreshScheduler.onScreenOff(context)
            }
        }
    }
}

/**
 * 進程一啟動就註冊動態亮滅屏接收器；就算系統殺死進程，
 * 滅屏期間的本地探測 alarm 亦會重新拉起進程並恢復接收器。
 */
class NextBusApplication : Application() {
    private val screenReceiver = WidgetScreenReceiver()

    override fun onCreate() {
        super.onCreate()
        WidgetRefreshScheduler.registerScreenReceiver(this, screenReceiver)
        WidgetRefreshScheduler.onProcessStart(this)
    }
}
