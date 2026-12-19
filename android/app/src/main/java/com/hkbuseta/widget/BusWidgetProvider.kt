package com.hkbuseta.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle

class BusWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        WidgetRefreshScheduler.ensurePeriodic(context)
        WidgetRefreshScheduler.scheduleTick(context)
        WidgetRenderer.renderAll(context)
        WidgetRefreshScheduler.scheduleImmediate(context)
    }

    override fun onEnabled(context: Context) {
        WidgetRefreshScheduler.ensurePeriodic(context)
        WidgetRefreshScheduler.scheduleTick(context)
        WidgetRenderer.renderAll(context)
        WidgetRefreshScheduler.scheduleImmediate(context)
    }

    override fun onDisabled(context: Context) {
        // 桌面已經冇任何小工具，停止背景更新，避免白耗電
        WidgetRefreshScheduler.cancelAll(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            WidgetStore.deleteConfig(context, id)
        }
    }

    override fun onRestored(
        context: Context,
        oldWidgetIds: IntArray,
        newWidgetIds: IntArray
    ) {
        WidgetStore.restoreConfigs(context, oldWidgetIds, newWidgetIds)
        WidgetRefreshScheduler.scheduleTick(context)
        WidgetRenderer.renderAll(context)
        WidgetRefreshScheduler.scheduleImmediate(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        // 使用者拉大／縮小小工具時，按高度重新決定顯示幾多行
        WidgetRenderer.renderWidget(context, appWidgetId)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_REFRESH -> {
                WidgetRefreshScheduler.ensurePeriodic(context)
                WidgetRefreshScheduler.scheduleTick(context)
                if (WidgetRefreshScheduler.isInteractive(context)) {
                    WidgetRenderer.renderAll(context, refreshing = true)
                    WidgetRefreshScheduler.scheduleImmediate(context, force = true)
                }
            }
            ACTION_TICK -> {
                WidgetRefreshScheduler.onAlarmTick(context)
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.hkbuseta.widget.ACTION_REFRESH"
        const val ACTION_TICK = "com.hkbuseta.widget.ACTION_TICK"
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED") {
            // 用戶喺系統設定開／關「鬧鐘與提醒」後，唔使等返 App 都即刻重排 exact／inexact alarm
            WidgetRefreshScheduler.ensurePeriodic(context)
            WidgetRefreshScheduler.onAppForeground(context)
            return
        }
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED
        ) {
            WidgetRefreshScheduler.ensurePeriodic(context)
            WidgetRefreshScheduler.scheduleTick(context)
            BoardingManager.onBoot(context)
            WidgetRenderer.renderAll(context)
            WidgetRefreshScheduler.scheduleImmediate(context)
        }
    }
}