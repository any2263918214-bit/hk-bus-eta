package com.hkbuseta.widget

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.util.Locale

/** v2.12.19：補救結果同步推送通知（未授權通知就靜靜跳過，小工具卡片照樣顯示）。 */
internal object BoardingNotifier {
    private const val CHANNEL = "boarding_alert"
    private const val NOTIF_ID = 9419

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL) != null) return
            val ch = NotificationChannel(CHANNEL, "趕車補救提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "錯過班次後，同線下一班或附近站最快班次通知"
            }
            nm.createNotificationChannel(ch)
        }
    }

    fun formatClock(ms: Long): String {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Hong_Kong"), Locale.US)
        cal.timeInMillis = ms
        return String.format(Locale.US, "%02d:%02d", cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE))
    }

    fun notifyResult(ctx: Context, event: BoardingEvent, trip: BoardingTrip) {
        ensureChannel(ctx)
        val isAlt = trip.kind == BoardingLogic.KIND_ALT
        val title = if (isAlt) "下一班 · 附近站替代" else "下一班 · 同線下一班"
        val routeLabel = "${trip.co.takeIf { it.isNotBlank() && it != "MTR" }?.let { "$it " } ?: ""}${trip.routeNo}"
        val etaMin = Math.floorDiv(trip.etaAt - System.currentTimeMillis(), 60_000L).toInt().coerceAtLeast(0)
        val etaText = (if (trip.scheduled) "預定班次 · " else "") +
            (if (etaMin <= 1) "即將到站" else "${etaMin} 分鐘後到站")
        val slackText = if (trip.slackMin >= 1) "仲有 ${trip.slackMin} 分走盞" else "啱啱趕得切"
        val body = if (isAlt) {
            "$routeLabel 往${trip.routeDest} · ${trip.boardStopName} · 步行約 ${trip.walkMin} 分 · $etaText（${formatClock(trip.etaAt)}）· 預計 ${formatClock(trip.arrivalAt)} 到 · $slackText"
        } else {
            "$routeLabel 往${trip.routeDest} · ${trip.boardStopName} · $etaText（${formatClock(trip.etaAt)}）· 預計 ${formatClock(trip.arrivalAt)} 到 · $slackText"
        }
        val open = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(ctx, 9419, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_bus)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(NOTIF_ID, notif)
        } catch (e: SecurityException) {
            // 未授權 POST_NOTIFICATIONS：保留小工具卡片，唔阻流程
        } catch (e: Exception) {
            // ignore
        }
    }

    fun cancel(ctx: Context) {
        try { NotificationManagerCompat.from(ctx).cancel(NOTIF_ID) } catch (e: Exception) { }
    }
}
