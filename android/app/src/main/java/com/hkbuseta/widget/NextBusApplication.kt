package com.hkbuseta.widget

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 監聽系統亮屏／滅屏、每分鐘 ACTION_TIME_TICK 同時間變更廣播。
 * 呢啲全部係動態註冊（NextBusApplication）先收到；真正權威狀態仍然用
 * PowerManager.isInteractive() 覆核，避免收到過時廣播誤刷新。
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
            Intent.ACTION_TIME_TICK -> {
                if (WidgetRefreshScheduler.isInteractive(context)) {
                    WidgetRefreshScheduler.onTimeTick(context)
                }
            }
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                WidgetRefreshScheduler.onClockChanged(context)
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
        // v2.12.19：如果進程被殺期間 60 秒上車確認已過期，一開進程即補記「推定趕上」
        try { BoardingManager.expireIfDue(this, System.currentTimeMillis()) } catch (e: Exception) { }
    }
}
