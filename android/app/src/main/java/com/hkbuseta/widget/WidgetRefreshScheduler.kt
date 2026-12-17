package com.hkbuseta.widget

import android.content.Context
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