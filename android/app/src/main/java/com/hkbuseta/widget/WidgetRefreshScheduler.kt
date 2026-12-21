package com.hkbuseta.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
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
 * - 亮屏：每分鐘自動刷新（精確 alarm tick + 動態 ACTION_TIME_TICK 雙保險），
 *   先按絕對到站時間重畫倒數，再向官方 API 重新抓 ETA；
 * - 滅屏：取消每分鐘 ETA 刷新同 alarm，唔再每 60 秒喚醒探測（省電）；
 * - 再次亮屏：動態 SCREEN_ON 接收器立即觸發一次實時 ETA 請求，並重新排每分鐘 tick；
 *   若進程已被系統回收，就由 15 分鐘 WorkManager 週期或下次開 App／手動刷新補上。
 *
 * Android 12+ 每分鐘準時刷新需要 SCHEDULE_EXACT_ALARM（系統「鬧鐘與提醒」權限）；
 * 未授權時會照排 inexact alarm 作後備，但系統可能分批延遲，所以 App / 設定頁會提示開啟。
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

    @Volatile
    private var lastMinuteBucket = -1L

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
                    // ACTION_TIME_TICK 每分鐘由系統派發（只限動態接收器）；螢幕亮著時
                    // 就算 OEM 延遲 alarm，進程仲活著都可以準時更新倒數同抓 ETA。
                    addAction(Intent.ACTION_TIME_TICK)
                    addAction(Intent.ACTION_TIME_CHANGED)
                    addAction(Intent.ACTION_TIMEZONE_CHANGED)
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

    /** 進程由任何元件拉起時，按目前螢幕狀態恢復正確的調度；亮屏時順便重畫並刷新一次。 */
    fun onProcessStart(context: Context) {
        val ctx = context.applicationContext
        if (!hasWidgets(ctx)) return
        val now = System.currentTimeMillis()
        try { BoardingManager.expireIfDue(ctx, now) } catch (e: Exception) { }
        if (isInteractive(ctx)) {
            WidgetRenderer.renderAll(ctx)
            scheduleTick(ctx)
            scheduleImmediate(ctx, force = false, minGapMs = 15_000L)
        } else {
            cancelNetworkNow(ctx)
            cancelTick(ctx)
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
        try { BoardingManager.expireIfDue(ctx, now) } catch (e: Exception) { }
        WidgetRenderer.renderAll(ctx)
        scheduleTick(ctx)
        scheduleImmediate(ctx, force = true)
    }

    /** 滅屏：停止 ETA 請求和 alarm；亮屏由動態 SCREEN_ON 接收器接手，唔再每分鐘喚醒。 */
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
        cancelTick(ctx)
    }

    /** Alarm tick 入口：亮屏先刷新 ETA；滅屏取消 alarm，唔上網。 */
    fun onAlarmTick(context: Context) {
        val ctx = context.applicationContext
        if (!hasWidgets(ctx)) {
            cancelAll(ctx)
            return
        }
        if (!isInteractive(ctx)) {
            cancelNetworkNow(ctx)
            cancelTick(ctx)
            return
        }
        performMinuteRefresh(ctx)
    }

    /** 動態 ACTION_TIME_TICK：系統每分鐘派發一次，螢幕亮著時作為 alarm 以外嘅準時來源。 */
    fun onTimeTick(context: Context) {
        val ctx = context.applicationContext
        if (!hasWidgets(ctx) || !isInteractive(ctx)) return
        performMinuteRefresh(ctx)
    }

    /** 系統時間／時區改變：重新按牆鐘排下一分鐘 tick。 */
    fun onClockChanged(context: Context) {
        val ctx = context.applicationContext
        if (!hasWidgets(ctx)) return
        lastMinuteBucket = -1L
        WidgetRenderer.renderAll(ctx)
        scheduleTick(ctx)
        if (isInteractive(ctx)) {
            scheduleImmediate(ctx, force = false, minGapMs = 15_000L)
        }
    }

    /**
     * 同一分鐘 alarm tick 同 ACTION_TIME_TICK 可能相差幾百毫秒到達，用「牆鐘分鐘」做去重，
     * 唔可以跨分鐘用固定秒數窗口，否則 20:51:59.8 的 alarm 會吞掉 20:52:00.0 的 tick，
     * 令下一分鐘永遠冇再排 alarm。
     */
    private fun performMinuteRefresh(ctx: Context) {
        val now = System.currentTimeMillis()
        val bucket = WidgetRefreshPolicy.minuteBucket(now)
        if (bucket == lastMinuteBucket) return
        lastMinuteBucket = bucket
        // 先用現有快照重畫一次：更新本地倒數，同時清走手動刷新遇到斷網時殘留嘅「更新中…」。
        // 若 60 秒詢問已到期（例如 alarm 被系統延遲），先真正流轉狀態再畫，避免只係短暫顯示下一狀態。
        try { BoardingManager.expireIfDue(ctx, now) } catch (e: Exception) { }
        WidgetRenderer.renderAll(ctx)
        scheduleTick(ctx)
        // 分鐘 tick 係刻意刷新：即使螢幕亮起時啱啱抓過一次，只要相隔超過 15 秒都照抓，
        // 確保亮屏期間每個牆鐘分鐘都有更新。
        scheduleImmediate(ctx, force = false, minGapMs = 15_000L)
    }

    /** App 回到前台時重新校準 alarm 並刷新一次小工具。 */
    fun onAppForeground(context: Context) {
        val ctx = context.applicationContext
        if (!hasWidgets(ctx)) return
        val now = System.currentTimeMillis()
        try { BoardingManager.expireIfDue(ctx, now) } catch (e: Exception) { }
        WidgetRenderer.renderAll(ctx)
        scheduleTick(ctx)
        if (isInteractive(ctx)) {
            scheduleImmediate(ctx, force = false, minGapMs = 15_000L)
        }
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
        lastMinuteBucket = -1L
    }

    /** Android 12+ 需要「鬧鐘與提醒」權限先可以排每分鐘精確 alarm；12 以下一律可以。 */
    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return try {
            val am = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            am?.canScheduleExactAlarms() ?: false
        } catch (e: Exception) {
            false
        }
    }

    /** 開啟系統「鬧鐘與提醒」授權頁；失敗時回退到應用程式詳情頁。 */
    fun openExactAlarmSettings(context: Context) {
        val ctx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val intent = Intent(
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:${ctx.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(intent)
                return
            } catch (e: Exception) {
                Log.w(TAG, "open exact alarm settings failed", e)
            }
        }
        try {
            val fallback = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${ctx.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(fallback)
        } catch (e: Exception) {
            Log.w(TAG, "open app details settings failed", e)
        }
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
            cancelTick(app)
            return
        }
        setAlarm(app, WidgetRefreshPolicy.nextMinuteTick(System.currentTimeMillis()), preferExact = true)
    }

    private fun setAlarm(context: Context, triggerAtMs: Long, preferExact: Boolean) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = tickIntent(context)
            val canExact = canScheduleExactAlarms(context)
            if (preferExact && canExact) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
                } catch (e: SecurityException) {
                    // 權限啱啱被收回：即刻退回 inexact，唔好連後備 alarm 都冇
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
                }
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
        val intent = Intent(context.applicationContext, WidgetActionReceiver::class.java).apply {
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
            // 即時／每分鐘刷新唔加 NetworkType.CONNECTED 約束：
            // 離線時 Worker 都要即時跑一次，將快照標成 error（「未能更新」），
            // 唔可以因為 WorkManager 排隊等網絡而繼續顯示舊資料扮「實時」。
            val req = OneTimeWorkRequestBuilder<WidgetUpdateWorker>()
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