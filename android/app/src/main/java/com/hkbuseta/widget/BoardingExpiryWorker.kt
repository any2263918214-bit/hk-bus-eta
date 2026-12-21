package com.hkbuseta.widget

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/**
 * v2.12.59：60 秒詢問到期嘅 WorkManager 兜底。
 *
 * 正常情況由進程內 Handler / OnAlarmListener 同精確 PendingIntent alarm 準時處理；
 * 只有 OEM 攔截 alarm 或進程被殺時，WorkManager 會喺稍後嘗試補做一次到期流轉。
 */
class BoardingExpiryWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {
    override fun doWork(): Result {
        val ctx = applicationContext
        val ev = WidgetStore.getBoardingEvent(ctx) ?: return Result.success()
        val id = inputData.getLong(BoardingManager.EXTRA_EVENT_ID, 0L)
        if (id != 0L && ev.id != id) return Result.success()
        if (ev.phase != BoardingLogic.PHASE_PROMPT && ev.phase != BoardingLogic.PHASE_MISS_PROMPT) {
            return Result.success()
        }
        val now = System.currentTimeMillis()
        if (now >= ev.expiresAt) {
            BoardingManager.expireIfDue(ctx, now)
        }
        return Result.success()
    }
}
