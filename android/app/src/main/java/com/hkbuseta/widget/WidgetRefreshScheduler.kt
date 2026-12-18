package com.hkbuseta.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * 小工具刷新調度：
 * - 亮屏：每分鐘一個 alarm tick，tick 時先刷新官方 ETA（一分鐘內不重複）；
 * - 滅屏：取消每分鐘 ETA 刷新，只保留每 60 秒一次本地螢幕狀態探測（唔上網、唔重畫）；
 * - 再次亮屏：動態 SCREEN_ON 接收器立即觸發一次實時 ETA 請求，並重新排每分鐘 tick。
 *
 * 不申請精確鬧鐘權限：Android 12+ 冇權限時系統可能將 alarm 稍為延後；
 * 唔用常駐前台服務，避免長期通知同額外耗電。
 */
object WidgetRefreshScheduler {
    private const val TAG = "NextBusWidget"
    private const val PERIODIC_WORK = "bus_widget_periodic"
    private const val NOW_WORK = "bus_widget_now"
    private const val TICK_REQUEST_CODE = 9002
    private const val SCREEN_EVENT_DEDUPE_MS = WidgetRefreshPolicy.DUPLICATE_SCREEN_EVENT_MS
    private const val IMMEDIATE_MIN_GAP_MS = 45_000L

    @Volatile
    private var screenReceiver: BroadcastReceiver? = null

    @Volatile
    private var lastImmediateAt = 0L

    @Volatile
    private var lastScreenOnHandledAt = 0L

    @Volatile
    private var lastScreenOffHandledAt = 0L

    private fun networkConstraints(): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

    fun isInteractive(context: Context): Boolean {
        return try {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isInteractive ?: true
        } catch (e: Exception) {
            true
        }
    }

    fun hasWidgets(context: Context): Boolean {
        return try {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app) ?: return false
            val ids = manager.getAppWidgetIds(ComponentName(app, BusWidgetProvider::class.java))
            ids != null && ids.isNotEmpty()
        } catch (e: Exception) {
            false
        }
    }

    /** 動態註冊亮滅屏接收器；Application 進程存活期間有效。 */
    fun registerScreenReceiver(context: Context, receiver: BroadcastReceiver) {
        if (screenReceiver != null) return
        synchronized(this) {
            if (screenReceiver != null) return
            try {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                }
                ContextCompat.registerReceiver(
                    context.applicationContext,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
                screenReceiver = receiver
            } catch (e: Exception) {
                Log.w(TAG, "register screen receiver failed", e)
            }
        }
    }

    /** 進程由任何元件拉起時，按目前螢幕狀態恢復正確的調度，唔會額外發 ETA 請求。 */
    fun onProcessStart(context: Context) {
        val ctx = context.applicationContext
        if (!hasWidgets(ctx)) return
        if (isInteractive(ctx)) {
            scheduleTick(ctx)
        } else {
            scheduleWakeProbe(ctx)
        }
    }

    /**
     * 亮屏：立即重算畫面上既有絕對時間，然後觸發一次真正網絡刷新；
     * 同時編排下一分鐘的 tick。
     */
    fun onScreenOn(context: Context) {
        val ctx = context.applicationContext
        if (!hasWidgets(ctx)) {
            cancelAll(ctx)
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastScreenOnHandledAt < SCREEN_EVENT_DEDUPE_MS) return
        lastScreenOnHandledAt = now
        lastScreenOffHandledAt = 0L
        lastImmediateAt = 0L
        WidgetRenderer.renderAll(ctx)
        scheduleTick(ctx)
        scheduleImmediate(ctx, force = true)
    }

    /** 滅屏：停止 ETA 請求，改排本地螢幕狀態探測。 */
    fun onScreenOff(context: Context) {
        val ctx = context.applicationContext
        if (!hasWidgets(ctx)) {
            cancelAll(ctx)
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastScreenOffHandledAt < 1_000L) return
        lastScreenOffHandledAt = now
        lastScreenOnHandledAt = 0L
        lastImmediateAt = 0L
        cancelNetworkNow(ctx)
        scheduleWakeProbe(ctx)
    }

    /** Alarm tick 入口：亮屏先刷新 ETA；滅屏只做狀態探測，唔上網。 */
    fun onAlarmTick(context: Context) {
        val ctx = context.applicationContext
        if (!hasWidgets(ctx)) {
            cancelAll(ctx)
            return
        }
        if (!isInteractive(ctx)) {
            cancelNetworkNow(ctx)
            scheduleWakeProbe(ctx)
            return
        }
        // 先用現有快照重畫一次：更新本地倒數，同時清走手動刷新遇到斷網時殘留嘅「更新中…」。
        WidgetRenderer.renderAll(ctx)
        scheduleTick(ctx)
        // 分鐘 tick 係刻意刷新：即使螢幕亮起時啱啱抓過一次，只要相隔超過 15 秒都照抓，
        // 確保亮屏期間每個牆鐘分鐘都有更新。
        scheduleImmediate(ctx, force = false, minGapMs = 15_000L)
    }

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
        val app = context.applicationContext
        try {
            WorkManager.getInstance(app).apply {
                cancelUniqueWork(PERIODIC_WORK)
                cancelUniqueWork(NOW_WORK)
            }
        } catch (e: Exception) {
            // ignore
        }
        cancelTick(app)
        lastImmediateAt = 0L
        lastScreenOnHandledAt = 0L
        lastScreenOffHandledAt = 0L
    }

    /**
     * 排下一個每分鐘 tick；若目前滅屏就改成排本地探測。
     */
    fun scheduleTick(context: Context) {
        val app = context.applicationContext
        if (!hasWidgets(app)) {
            cancelTick(app)
            return
        }
        if (!isInteractive(app)) {
            scheduleWakeProbe(app)
            return
        }
        setAlarm(app, WidgetRefreshPolicy.nextMinuteTick(System.currentTimeMillis()), preferExact = true)
    }

    private fun scheduleWakeProbe(context: Context) {
        val app = context.applicationContext
        if (!hasWidgets(app)) {
            cancelTick(app)
            return
        }
        // 探測唔上網，用 inexact allow-while-idle，交畀系統合併喚醒，減少黑屏耗電。
        setAlarm(app, WidgetRefreshPolicy.wakeProbeAt(System.currentTimeMillis()), preferExact = false)
    }

    private fun setAlarm(context: Context, triggerAtMs: Long, preferExact: Boolean) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = tickIntent(context)
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (preferExact && canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            } else {
                // 冇精確鬧鐘權限時系統可能稍為延遲；探測 alarm 亦刻意用 inexact 慳電
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
        } catch (e: Exception) {
            Log.w(TAG, "schedule alarm failed", e)
        }
    }

    fun cancelTick(context: Context) {
        try {
            val am = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(tickIntent(context.applicationContext))
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun cancelNetworkNow(context: Context) {
        try {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(NOW_WORK)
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

    /**
     * 觸發一次網絡刷新（WorkManager）。滅屏時直接拒絕，避免背景白耗電同 API 請求。
     * @return 有冇成功排入 Worker。
     */
    fun scheduleImmediate(
        context: Context,
        force: Boolean = true,
        minGapMs: Long = IMMEDIATE_MIN_GAP_MS
    ): Boolean {
        val app = context.applicationContext
        if (!hasWidgets(app)) return false
        if (!isInteractive(app)) {
            cancelNetworkNow(app)
            return false
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastImmediateAt < minGapMs) return false
        lastImmediateAt = now
        return try {
            val req = OneTimeWorkRequestBuilder<WidgetUpdateWorker>()
                .setConstraints(networkConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()
            // 亮屏／手動刷新用 REPLACE 確保即時；分鐘 tick 用 KEEP，避免把正在跑的請求取消又重發。
            val policy = if (force) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(app)
                .enqueueUniqueWork(NOW_WORK, policy, req)
            true
        } catch (e: Exception) {
            lastImmediateAt = 0L
            Log.w(TAG, "enqueue immediate refresh failed", e)
            false
        }
    }
}