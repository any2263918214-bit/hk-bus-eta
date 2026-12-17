package com.hkbuseta.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object WidgetRefreshScheduler {
    private const val PERIODIC_WORK = "bus_widget_periodic"
    private const val NOW_WORK = "bus_widget_now"
    private const val TICK_REQUEST_CODE = 9002

    private fun networkConstraints(): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

    fun ensurePeriodic(context: Context) {
        try {
            val req = PeriodicWorkRequestBuilder<WidgetUpdateWorker>(15, TimeUnit.MINUTES)
                .setConstraints(networkConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
        } catch (e: Exception) {
            // WorkManager 未初始化或系統限制時忽略，使用者仍可點小組件手動刷新
        }
    }

    fun cancelAll(context: Context) {
        try {
            WorkManager.getInstance(context.applicationContext).apply {
                cancelUniqueWork(PERIODIC_WORK)
                cancelUniqueWork(NOW_WORK)
            }
        } catch (e: Exception) {
            // ignore
        }
        cancelTick(context)
    }

    /**
     * 每分鐘一次本地重畫：只讀 SharedPreferences 入面嘅絕對到站時間，
     * 唔會發網絡請求；真正抓官方 ETA 仍然由 15 分鐘 WorkManager 負責。
     * 冇 declaration SCHEDULE_EXACT_ALARM，所以用 inexact alarm（系統有機會稍延遲，
     * 但正常使用下會喺每分鐘邊界附近觸發；Doze 時可能被順延）。
     */
    fun scheduleTick(context: Context) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = tickIntent(context)
            val now = System.currentTimeMillis()
            val next = now - (now % 60_000L) + 60_000L + 400L
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
            }
        } catch (e: Exception) {
            // 系統限制或 OEM 阻擋時忽略，手動刷新仍然可用
        }
    }

    fun cancelTick(context: Context) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(tickIntent(context))
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun tickIntent(context: Context): PendingIntent {
        val intent = Intent(context.applicationContext, BusWidgetProvider::class.java).apply {
            action = BusWidgetProvider.ACTION_TICK
        }
        return PendingIntent.getBroadcast(
            context.applicationContext,
            TICK_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    @Volatile
    private var lastImmediateAt = 0L

    fun scheduleImmediate(context: Context, force: Boolean = true) {
        val now = System.currentTimeMillis()
        if (!force && now - lastImmediateAt < 45_000L) return
        lastImmediateAt = now
        try {
            val req = OneTimeWorkRequestBuilder<WidgetUpdateWorker>()
                .setConstraints(networkConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(NOW_WORK, ExistingWorkPolicy.REPLACE, req)
        } catch (e: Exception) {
            // ignore
        }
    }
}