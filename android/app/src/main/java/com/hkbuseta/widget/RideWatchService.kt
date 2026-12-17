package com.hkbuseta.widget

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground service used only while at least one ride reminder is active.
 * It reads the active ride snapshot synced by the WebView, tracks the device
 * location in the background and posts native arrival / next-stop alerts.
 * The service stops itself as soon as no ride remains.
 */
class RideWatchService : Service() {

    private lateinit var lm: LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private var lastLocation: Location? = null
    private val fired = ConcurrentHashMap<String, Int>()
    private val startedAt = ConcurrentHashMap<String, Long>()
    private var listening = false
    private var lastOngoingText = ""

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            lastLocation = location
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        createChannels()
        // Must call startForeground within 5 seconds of startForegroundService().
        val notif = buildOngoing("下車提醒進行中", "正在背景監測位置")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ONGOING_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(ONGOING_ID, notif)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val rides = readRides()
        if (rides.isEmpty()) {
            stopEverything()
            return START_NOT_STICKY
        }
        if (!hasLocationPermission()) {
            Log.w(TAG, "location permission missing; stopping ride watch")
            notifyText("未能啟動下車提醒", "請允許定位權限後再設定提醒")
            stopEverything()
            return START_NOT_STICKY
        }
        startLocationUpdates()
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(tickRunnable)
        stopLocationUpdates()
        super.onDestroy()
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun startLocationUpdates() {
        if (listening) return
        try {
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            for (p in providers) {
                if (!lm.isProviderEnabled(p)) continue
                try {
                    lm.requestLocationUpdates(p, 2000L, 5f, locationListener, Looper.getMainLooper())
                } catch (e: Exception) {
                    Log.w(TAG, "requestLocationUpdates failed for $p", e)
                }
            }
            listening = true
        } catch (e: Exception) {
            Log.w(TAG, "startLocationUpdates failed", e)
        }
    }

    private fun stopLocationUpdates() {
        if (!listening) return
        try {
            lm.removeUpdates(locationListener)
        } catch (e: Exception) {
            // ignore
        }
        listening = false
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            try {
                tick()
            } catch (e: Exception) {
                Log.w(TAG, "tick failed", e)
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    private fun tick() {
        val rides = readRides()
        if (rides.isEmpty()) {
            stopEverything()
            return
        }
        // App 在前台時由 WebView 的頁面內提醒負責，避免同一事件彈兩次通知。
        if (MainActivity.visible) return
        val now = System.currentTimeMillis()
        // Prefer the freshest last-known fix as initial value; live listener updates lastLocation.
        if (lastLocation == null) {
            val gps = try { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (e: Exception) { null }
            val net = try { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) } catch (e: Exception) { null }
            lastLocation = listOfNotNull(gps, net).maxByOrNull { it.time }
        }
        val loc = lastLocation
        val remaining = ArrayList<JSONObject>()
        var ongoingLine = ""
        for (o in rides) {
            val key = o.optString("k")
            val route = o.optString("route")
            val destName = o.optString("destName")
            val destIdx = o.optInt("destIdx", -1)
            val stopsArr = o.optJSONArray("stops") ?: continue
            val stops = ArrayList<RideLogic.Stop>()
            for (i in 0 until stopsArr.length()) {
                val a = stopsArr.optJSONArray(i) ?: continue
                val lat = a.optDouble(2, Double.NaN)
                val lon = a.optDouble(3, Double.NaN)
                if (!lat.isFinite() || !lon.isFinite()) continue
                stops.add(RideLogic.Stop(a.optString(1), lat, lon))
            }
            if (stops.size < 3 || destIdx <= 0 || destIdx >= stops.size) {
                Log.w(TAG, "invalid ride $key")
                continue
            }
            if (RideLogic.isExpired(startedAt.getOrPut(key) { now }, now)) {
                Log.i(TAG, "ride expired: $key")
                continue
            }
            if (loc == null) {
                remaining.add(o)
                if (ongoingLine.isEmpty()) ongoingLine = "$route 往 $destName · 等待定位"
                continue
            }
            val prevIdx = o.optInt("idx", -1)
            val dec = RideLogic.evaluate(
                stops, destIdx, prevIdx,
                loc.latitude, loc.longitude, loc.accuracy.toDouble(), now, loc.time
            )
            if (!dec.ok) {
                remaining.add(o)
                val hint = when (dec.why) {
                    "acc" -> "定位精度不足，提醒暫停"
                    "offroute" -> "未在路線附近，提醒暫停"
                    "stale" -> "定位中斷，等待新定位"
                    else -> "正在取得定位…"
                }
                if (ongoingLine.isEmpty()) ongoingLine = "$route 往 $destName · $hint"
                continue
            }
            // Persist monotonic progress so JS / a service restart cannot jump backwards.
            o.put("idx", dec.idx)
            if (dec.idx > prevIdx) o.put("lastFix", loc.time)
            val prevLevel = fired[key] ?: 0
            when {
                dec.level == RideLogic.LEVEL_ARRIVED -> {
                    if (prevLevel < RideLogic.LEVEL_ARRIVED) {
                        fired[key] = RideLogic.LEVEL_ARRIVED
                        if (!MainActivity.visible) {
                            alert(
                                "下車提醒",
                                "已到達 $destName",
                                "「$route」下車提醒完成，請帶齊隨身物品",
                                key + "|arr",
                                strong = true
                            )
                        }
                    }
                    // Arrival ends this ride in the native watcher; JS will show completion in-app.
                    continue
                }
                dec.level == RideLogic.LEVEL_HERE -> {
                    if (prevLevel < RideLogic.LEVEL_HERE) {
                        fired[key] = RideLogic.LEVEL_HERE
                        if (!MainActivity.visible) {
                            alert(
                                "下車提醒",
                                "下一站下車：$destName",
                                "「$route」沿線還有約 ${dec.left.coerceAtLeast(0.0).toInt()} 米，請準備按鐘",
                                key + "|here",
                                strong = true
                            )
                        }
                    }
                    remaining.add(o)
                    ongoingLine = "$route 往 $destName · 下一站下車"
                }
                dec.level == RideLogic.LEVEL_TWO -> {
                    if (prevLevel < RideLogic.LEVEL_TWO) {
                        fired[key] = RideLogic.LEVEL_TWO
                        if (!MainActivity.visible) {
                            alert(
                                "下車提醒",
                                "準備下車：$destName",
                                "「$route」還有約 ${dec.left.coerceAtLeast(0.0).toInt()} 米（${(destIdx - dec.idx).coerceAtLeast(0)} 個站）",
                                key + "|two",
                                strong = false
                            )
                        }
                    }
                    remaining.add(o)
                    if (ongoingLine.isEmpty()) ongoingLine = "$route 往 $destName · 還有 ${(destIdx - dec.idx).coerceAtLeast(0)} 站"
                }
                else -> {
                    remaining.add(o)
                    if (ongoingLine.isEmpty()) {
                        ongoingLine = "$route 往 $destName · " + if (dec.idx < 0) "等待上車站" else "還有 ${(destIdx - dec.idx).coerceAtLeast(0)} 站"
                    }
                }
            }
        }
        // Clean fired markers for rides that are gone.
        val activeKeys = rides.mapNotNull { it.optString("k").takeIf { k -> k.isNotEmpty() } }.toSet()
        fired.keys.removeAll { it.substringBefore('|') !in activeKeys }
        startedAt.keys.removeAll { it !in activeKeys }

        if (remaining.isEmpty()) {
            saveRides(JSONArray())
            if (activeKeys.isNotEmpty()) {
                // All active rides reached their destination; alert notifications remain in the shade.
                stopEverything()
                return
            }
        } else {
            saveRides(JSONArray(remaining))
        }
        if (ongoingLine.isNotEmpty() && ongoingLine != lastOngoingText) {
            lastOngoingText = ongoingLine
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(ONGOING_ID, buildOngoing("下車提醒進行中", ongoingLine))
        }
    }

    private fun readRides(): List<JSONObject> {
        val raw = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_RIDES, "[]") ?: "[]"
        val out = ArrayList<JSONObject>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { out.add(it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "bad ride json", e)
        }
        return out
    }

    private fun saveRides(arr: JSONArray) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_RIDES, arr.toString()).apply()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ongoing = NotificationChannel(CH_ONGOING, "下車提醒進行中", NotificationManager.IMPORTANCE_LOW).apply {
            description = "進行下車提醒時顯示的常駐通知"
            setShowBadge(false)
        }
        val alerts = NotificationChannel(CH_ALERTS, "下車到站提醒", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "下一站或到達下車站時的通知"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 240, 90, 240)
        }
        nm.createNotificationChannel(ongoing)
        nm.createNotificationChannel(alerts)
    }

    private fun contentIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this, 4102, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildOngoing(title: String, text: String) =
        NotificationCompat.Builder(this, CH_ONGOING)
            .setSmallIcon(R.drawable.ic_stat_bus)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(contentIntent())
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    private fun alert(title: String, bigTitle: String, body: String, tag: String, strong: Boolean) {
        val builder = NotificationCompat.Builder(this, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_bus)
            .setContentTitle(title)
            .setContentText(bigTitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$bigTitle\n$body"))
            .setContentIntent(contentIntent())
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setVibrate(if (strong) longArrayOf(0, 240, 90, 240) else longArrayOf(0, 180))
            .setPriority(if (strong) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                Log.w(TAG, "POST_NOTIFICATIONS not granted; alert skipped")
                return
            }
            nm.notify(tag, ALERT_TAG_BASE + tag.hashCode(), builder.build())
        } catch (e: Exception) {
            Log.w(TAG, "notify failed", e)
        }
    }

    private fun notifyText(title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(ONGOING_ID + 1, buildOngoing(title, text))
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun stopEverything() {
        stopLocationUpdates()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    companion object {
        private const val TAG = "NextBusRide"
        private const val PREFS = "nextbus_ride_watch"
        private const val KEY_RIDES = "rides"
        private const val CH_ONGOING = "ride_ongoing"
        private const val CH_ALERTS = "ride_alerts"
        private const val ONGOING_ID = 4101
        private const val ALERT_TAG_BASE = 4200
        private const val TICK_MS = 5000L

        @Volatile
        var running = false
            private set

        fun start(context: Context): Boolean {
            return try {
                val intent = Intent(context, RideWatchService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (e: Exception) {
                Log.w(TAG, "start failed", e)
                false
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, RideWatchService::class.java))
            } catch (e: Exception) {
                // ignore
            }
        }

        fun cancelNotifications(context: Context) {
            try {
                val nm = NotificationManagerCompat.from(context)
                nm.cancelAll()
            } catch (e: Exception) {
                // ignore
            }
        }
    }
}