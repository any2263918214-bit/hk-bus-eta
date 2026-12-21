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
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Foreground service used only while at least one ride reminder is active.
 * It reads the active ride snapshot synced by the WebView, tracks the device
 * location in the background and posts native arrival / next-stop alerts.
 * Progress (idx / fired level) is written back into the same snapshot so the
 * WebView can merge it when the app returns to the foreground.
 */
class RideWatchService : Service() {

    private data class EtaState(val etaAt: Long, val fetchedAt: Long, val source: String)

    private lateinit var lm: LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private var lastLocation: Location? = null
    private val fired = ConcurrentHashMap<String, Int>()
    private val startedAt = ConcurrentHashMap<String, Long>()
    private val destSeen = ConcurrentHashMap<String, Int>()
    private val etaCache = ConcurrentHashMap<String, EtaState>()
    private val etaStart = ConcurrentHashMap<String, Long>()
    private val etaFetching = ConcurrentHashMap.newKeySet<String>()
    private val etaLastTry = ConcurrentHashMap<String, Long>()
    private val etaAlerted = ConcurrentHashMap.newKeySet<String>()
    private val etaExecutor = Executors.newSingleThreadExecutor()
    private var listening = false
    private var lastOngoingText = ""
    private var lastOngoingDeep: String? = null
    private var foregroundStarted = false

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
        Lang.init(this)
        running = true
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        ensureChannels(this)
        loadWatchState()
        // Must call startForeground within 5 seconds of startForegroundService().
        val notif = buildOngoing("下車提醒進行中", "正在背景監測位置", null)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(ONGOING_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(ONGOING_ID, notif)
            }
            foregroundStarted = true
        } catch (e: Exception) {
            // Permission revoked / foreground service restriction: fail gracefully instead of crashing.
            Log.w(TAG, "startForeground failed", e)
            foregroundStarted = false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foregroundStarted) {
            stopEverything()
            return START_NOT_STICKY
        }
        val rides = readRides()
        if (rides.isEmpty()) {
            stopEverything()
            return START_NOT_STICKY
        }
        if (!hasLocationPermission()) {
            Log.w(TAG, "location permission missing; stopping ride watch")
            alert(
                "下車提醒",
                "未能啟動下車提醒",
                "請允許定位權限後再設定提醒",
                "noperm-" + System.currentTimeMillis(),
                strong = false,
                deep = null
            )
            stopEverything()
            return START_NOT_STICKY
        }
        if (!startLocationUpdates()) {
            Log.w(TAG, "no location provider available yet; will retry")
        }
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(tickRunnable)
        stopLocationUpdates()
        try { etaExecutor.shutdownNow() } catch (e: Exception) { }
        super.onDestroy()
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun startLocationUpdates(): Boolean {
        if (listening) return true
        var requested = 0
        try {
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            for (p in providers) {
                if (!lm.isProviderEnabled(p)) continue
                try {
                    lm.requestLocationUpdates(p, 2000L, 5f, locationListener, Looper.getMainLooper())
                    requested++
                } catch (e: Exception) {
                    Log.w(TAG, "requestLocationUpdates failed for $p", e)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "startLocationUpdates failed", e)
        }
        listening = requested > 0
        return listening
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

    private fun rideDeep(o: JSONObject): String? {
        val rKey = o.optString("rKey").trim()
        if (rKey.isBlank()) return null
        val bound = o.optString("bound", "O").trim().ifBlank { "O" }
        return try {
            "#/route/" + URLEncoder.encode(rKey, "UTF-8") + "?b=" + URLEncoder.encode(bound, "UTF-8")
        } catch (e: Exception) {
            "#/route/" + rKey + "?b=" + bound
        }
    }

    private fun tick() {
        val rides = readRides()
        if (rides.isEmpty()) {
            stopEverything()
            return
        }
        // App 在前台時由 WebView 的頁面內提醒負責；背景時由本服務更新同一份 rides 快照。
        if (MainActivity.visible) return
        if (!listening) startLocationUpdates()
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
        var ongoingDeep: String? = null
        for (o in rides) {
            val key = o.optString("k")
            val route = o.optString("route")
            val co = o.optString("co", "KMB").uppercase()
            val bound = o.optString("bound", "O")
            val busId = o.optString("busId", "")
            val destName = o.optString("destName")
            val destIdx = o.optInt("destIdx", -1)
            val stopsArr = o.optJSONArray("stops") ?: continue
            val stops = ArrayList<RideLogic.Stop>()
            /* 跳過無效座標時要同步調整 boardIdx / destIdx，否則站序會位移，提醒可能提早或永遠不響。 */
            var compactDestIdx = -1
            var compactBoardIdx = -1
            var destCoordOk = false
            var destStopId = o.optString("destStopId", "").trim()
            val rawBoard = o.optInt("boardIdx", 0).coerceIn(0, maxOf(0, stopsArr.length() - 1))
            for (i in 0 until stopsArr.length()) {
                val a = stopsArr.optJSONArray(i) ?: continue
                val lat = a.optDouble(2, Double.NaN)
                val lon = a.optDouble(3, Double.NaN)
                val valid = lat.isFinite() && lon.isFinite() && lat in 22.0..22.6 && lon in 113.7..114.5
                if (i == destIdx) {
                    destCoordOk = valid
                    if (valid) compactDestIdx = stops.size
                    // v2.12.60：優先用明確 destStopId；兼容 stops[4]=官方站 ID；最後退回站 key。
                    if (destStopId.isBlank()) destStopId = a.optString(4, "").trim()
                    if (destStopId.isBlank()) destStopId = a.optString(0, "").trim()
                }
                if (i == rawBoard && valid) compactBoardIdx = stops.size
                if (!valid) continue
                stops.add(RideLogic.Stop(a.optString(1), lat, lon))
            }
            if (compactBoardIdx < 0) compactBoardIdx = 0
            if (!destCoordOk || stops.size < 3 || compactDestIdx <= 0 || compactDestIdx >= stops.size ||
                compactBoardIdx >= compactDestIdx) {
                Log.w(TAG, "invalid ride $key")
                continue
            }
            /* v2.12.66：運輸署 CSDI 官方道路走線（[lat,lon] 點列）；無走線時退回放寬直線弦。 */
            val path = ArrayList<RideLogic.Point>()
            val pathArr = o.optJSONArray("path")
            if (pathArr != null) {
                val lim = minOf(pathArr.length(), 6000)
                for (pi in 0 until lim) {
                    val pa = pathArr.optJSONArray(pi) ?: continue
                    val plat = pa.optDouble(0, Double.NaN)
                    val plon = pa.optDouble(1, Double.NaN)
                    if (plat.isFinite() && plon.isFinite() && plat in 22.0..22.6 && plon in 113.7..114.5) {
                        path.add(RideLogic.Point(plat, plon))
                    }
                }
            }
            val safeDestIdx = compactDestIdx
            val safeBoardIdx = compactBoardIdx
            val deep = rideDeep(o)
            val rideStart = RideWatchLogic.reconcileRide(
                key, o.optLong("startsAt", 0L), safeDestIdx, now, fired, startedAt, destSeen
            )
            if (RideLogic.isExpired(rideStart, now)) {
                Log.i(TAG, "ride expired: $key")
                continue
            }
            // 前台網頁可能已經響過「準備下車／下一站下車」；把 nFired 合併入原生標記，避免切背景後重複響。
            val incomingFired = o.optInt("nFired", 0).coerceIn(0, RideLogic.LEVEL_TWO)
            if (incomingFired > (fired[key] ?: 0)) fired[key] = incomingFired
            val prevEtaStart = etaStart[key]
            if (prevEtaStart != null && prevEtaStart != rideStart) {
                etaCache.remove(key)
                etaAlerted.remove(key)
                etaLastTry.remove(key)
                etaStart.remove(key)
            }
            // v2.12.61：等待班車階段；候選班次到達上車站（或定位接近上車站）時自動轉入行程中。
            if (o.optString("phase", "riding") == "waiting") {
                val boardStop = stops.getOrNull(safeBoardIdx)
                val distToBoard = if (loc != null && boardStop != null) {
                    RideLogic.distanceM(loc.latitude, loc.longitude, boardStop.lat, boardStop.lon)
                } else null
                val candAt = o.optLong("candEta", 0L)
                if (RideLogic.shouldAutoBoard(candAt, now, distToBoard)) {
                    o.put("phase", "riding")
                    o.put("boardedAt", now)
                    o.put("idx", safeBoardIdx)
                    o.put("lastFix", 0L)
                    o.put("nFired", 0)
                    fired[key] = 0
                    Log.i(TAG, "auto boarded: $key")
                } else {
                    o.put("phase", "waiting")
                    o.put("idx", safeBoardIdx)
                    o.put("nFired", fired[key] ?: 0)
                    remaining.add(o)
                    val clock = o.optString("candClock", "").trim()
                    val mins = if (candAt > 0L) {
                        ((candAt - now + 59_999L) / 60_000L).coerceAtLeast(0L)
                    } else 0L
                    val line = if (candAt > 0L) {
                        "$route 往 $destName · 等候上車" + (if (clock.isNotBlank()) " $clock" else "") + " · 約 $mins 分鐘"
                    } else {
                        "$route 往 $destName · 等候上車"
                    }
                    if (ongoingLine.isEmpty()) ongoingLine = line
                    if (ongoingDeep == null) ongoingDeep = deep
                    continue
                }
                // 自動上車後，同一輪繼續用目前定位評估站序進度。
            }
            // 已到達的行程保留 nFired=3 快照，等 WebView 回前台時回讀並清理，避免重複提醒。
            if ((fired[key] ?: 0) >= RideLogic.LEVEL_ARRIVED) {
                o.put("nFired", RideLogic.LEVEL_ARRIVED)
                if (o.optLong("arrivedAt", 0L) <= 0L) o.put("arrivedAt", now)
                remaining.add(o)
                continue
            }
            scheduleEtaFetch(key, o, co, route, bound, busId, destStopId, now)
            if (loc == null) {
                remaining.add(o)
                o.put("nFired", fired[key] ?: 0)
                val etaLine = etaFallbackLine(key, route, destName, now, deep)
                if (ongoingLine.isEmpty()) ongoingLine = etaLine ?: "$route 往 $destName · 等待定位"
                if (ongoingDeep == null) ongoingDeep = deep
                continue
            }
            val storedIdx = o.optInt("idx", -1)
            val prevIdx = maxOf(storedIdx, safeBoardIdx)
            val dec = RideLogic.evaluate(
                stops, safeDestIdx, prevIdx,
                loc.latitude, loc.longitude, loc.accuracy.toDouble(), now, loc.time,
                o.optLong("lastFix", 0L), safeBoardIdx, loc.speed.toDouble(),
                path = path, chordLoose = path.size < 2
            )
            if (!dec.ok) {
                remaining.add(o)
                o.put("nFired", fired[key] ?: 0)
                val hint = when (dec.why) {
                    "acc" -> "定位精度不足，提醒暫停"
                    "offroute" -> "定位未對上官方走線，提醒暫停"
                    "stale" -> "定位中斷，等待新定位"
                    else -> "正在取得定位…"
                }
                val etaLine = etaFallbackLine(key, route, destName, now, deep)
                if (ongoingLine.isEmpty()) ongoingLine = etaLine ?: "$route 往 $destName · $hint"
                if (ongoingDeep == null) ongoingDeep = deep
                continue
            }
            etaAlerted.remove(key)
            // Persist monotonic progress so JS / a service restart cannot jump backwards.
            o.put("idx", dec.idx)
            if (dec.idx > prevIdx) o.put("lastFix", loc.time)
            val prevLevel = fired[key] ?: 0
            when {
                dec.level == RideLogic.LEVEL_ARRIVED -> {
                    fired[key] = RideLogic.LEVEL_ARRIVED
                    o.put("nFired", RideLogic.LEVEL_ARRIVED)
                    if (o.optLong("arrivedAt", 0L) <= 0L) o.put("arrivedAt", now)
                    remaining.add(o)
                    if (prevLevel < RideLogic.LEVEL_ARRIVED && !MainActivity.visible) {
                        alert(
                            "下車提醒",
                            "已到達 $destName",
                            "「$route」下車提醒完成，請帶好隨身物品",
                            key + "|arr",
                            strong = true,
                            deep = deep
                        )
                    }
                }
                dec.level == RideLogic.LEVEL_HERE -> {
                    if (prevLevel < RideLogic.LEVEL_HERE) {
                        fired[key] = RideLogic.LEVEL_HERE
                        if (!MainActivity.visible) {
                            alert(
                                "下車提醒",
                                "下一站下車：$destName",
                                "「$route」沿線還有約 ${dec.left.coerceAtLeast(0.0).toInt()} 米，請準備按鈴",
                                key + "|here",
                                strong = true,
                                deep = deep
                            )
                        }
                    }
                    o.put("nFired", fired[key] ?: prevLevel)
                    remaining.add(o)
                    ongoingLine = "$route 往 $destName · 下一站下車"
                    ongoingDeep = deep
                }
                dec.level == RideLogic.LEVEL_TWO -> {
                    if (prevLevel < RideLogic.LEVEL_TWO) {
                        fired[key] = RideLogic.LEVEL_TWO
                        if (!MainActivity.visible) {
                            alert(
                                "下車提醒",
                                "準備下車：$destName",
                                "「$route」還有約 ${dec.left.coerceAtLeast(0.0).toInt()} 米（${(safeDestIdx - dec.idx).coerceAtLeast(0)} 個站）",
                                key + "|two",
                                strong = false,
                                deep = deep
                            )
                        }
                    }
                    o.put("nFired", fired[key] ?: prevLevel)
                    remaining.add(o)
                    if (ongoingLine.isEmpty()) ongoingLine = "$route 往 $destName · 還有 ${(safeDestIdx - dec.idx).coerceAtLeast(0)} 站"
                    if (ongoingDeep == null) ongoingDeep = deep
                }
                else -> {
                    o.put("nFired", fired[key] ?: prevLevel)
                    remaining.add(o)
                    if (ongoingLine.isEmpty()) {
                        ongoingLine = "$route 往 $destName · 還有 ${(safeDestIdx - dec.idx).coerceAtLeast(0)} 站"
                    }
                    if (ongoingDeep == null) ongoingDeep = deep
                }
            }
        }
        // Clean markers for rides that are gone.
        val activeKeys = rides.mapNotNull { it.optString("k").takeIf { k -> k.isNotEmpty() } }.toSet()
        RideWatchLogic.pruneFired(fired, activeKeys)
        RideWatchLogic.pruneStartedAt(startedAt, activeKeys)
        RideWatchLogic.pruneDestSeen(destSeen, activeKeys)
        etaAlerted.removeAll { it !in activeKeys }
        etaCache.keys.removeAll { it !in activeKeys }
        etaStart.keys.removeAll { it !in activeKeys }
        etaLastTry.keys.removeAll { it !in activeKeys }
        saveWatchState()

        if (remaining.isEmpty()) {
            saveRides(JSONArray())
            if (activeKeys.isNotEmpty()) {
                // 全部行程已到期／失效；提示通知保留在通知列。
                stopEverything()
                return
            }
        } else {
            saveRides(JSONArray(remaining))
            val allArrived = remaining.all { (it.optInt("nFired", 0)) >= RideLogic.LEVEL_ARRIVED }
            if (allArrived) {
                // 全部已到站：保留 nFired=3 快照供 WebView 回读，前台服务可以停止。
                stopEverything()
                return
            }
        }
        if (ongoingLine.isNotEmpty() && (ongoingLine != lastOngoingText || ongoingDeep != lastOngoingDeep)) {
            lastOngoingText = ongoingLine
            lastOngoingDeep = ongoingDeep
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ongoingTitle = if (ongoingLine.contains("等候上車")) "等候上車 · 下車提醒" else "下車提醒進行中"
            nm.notify(ONGOING_ID, buildOngoing(ongoingTitle, ongoingLine, ongoingDeep))
        }
    }

    /** Fetch destination stop ETA occasionally (30s) for the GPS-outage fallback channel. */
    private fun scheduleEtaFetch(
        key: String,
        o: JSONObject,
        co: String,
        route: String,
        bound: String,
        busId: String,
        destStopId: String,
        now: Long
    ) {
        if (destStopId.isBlank() || route.isBlank()) return
        if (co !in setOf("KMB", "LWB", "CTB", "NLB", "MTR")) return
        val last = etaLastTry[key] ?: 0L
        if (now - last < 30_000L) return
        if (!etaFetching.add(key)) return
        etaLastTry[key] = now
        val reqStart = o.optLong("startsAt", 0L)
        etaStart[key] = reqStart
        val useVehicle = co == "MTR" && busId.isNotBlank()
        try {
            etaExecutor.execute {
                try {
                    val fetchNow = System.currentTimeMillis()
                    val etaAt: Long? = if (useVehicle) {
                        EtaClient.fetchMtrBusVehicleEta(route, destStopId, busId, fetchNow)
                            ?.takeIf { !it.scheduled }?.at
                    } else {
                        RideEtaLogic.pickEta(
                            EtaClient.fetchStopEtas(co, destStopId, fetchNow),
                            route, bound, co, fetchNow
                        ).etaAt
                    }
                    if (etaAt != null && etaStart[key] == reqStart) {
                        etaCache[key] = EtaState(etaAt, System.currentTimeMillis(), if (useVehicle) "mtrbus" else "eta")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "eta fetch failed: $key", e)
                } finally {
                    etaFetching.remove(key)
                }
            }
        } catch (e: Exception) {
            etaFetching.remove(key)
            Log.w(TAG, "eta executor rejected", e)
        }
    }

    /**
     * GPS outage fallback: only use a fresh real-time destination ETA, alert once, and say clearly
     * that this is ETA-based. Never fabricate an arrival if the vehicle is gone.
     */
    private fun etaFallbackLine(key: String, route: String, destName: String, now: Long, deep: String?): String? {
        val e = etaCache[key] ?: return null
        if (now - e.fetchedAt > 120_000L) return null
        val remain = e.etaAt - now
        if (remain < -15_000L || remain > 150_000L) return null
        val prevLevel = fired[key] ?: 0
        if (prevLevel < RideLogic.LEVEL_HERE && etaAlerted.add(key)) {
            val secs = (remain.coerceAtLeast(0L) / 1000L).toInt()
            alert(
                "下車提醒",
                "即將到站：$destName",
                "定位中斷，按所選班次預計約 $secs 秒到站，請留意報站及按鈴",
                key + "|etahere",
                strong = true,
                deep = deep
            )
        }
        val mins = maxOf(1, Math.ceil(remain.coerceAtLeast(0L) / 60_000.0).toInt())
        return "$route 往 $destName · 定位中斷 · 按班次約 $mins 分鐘到站"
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

    private fun loadWatchState() {
        try {
            val sp = getSharedPreferences(PREFS, MODE_PRIVATE)
            JSONObject(sp.getString(KEY_FIRED_JSON, "{}") ?: "{}").let { o ->
                for (k in o.keys()) fired[k] = o.optInt(k, 0)
            }
            JSONObject(sp.getString(KEY_STARTED_JSON, "{}") ?: "{}").let { o ->
                for (k in o.keys()) startedAt[k] = o.optLong(k, 0L)
            }
            JSONObject(sp.getString(KEY_DEST_JSON, "{}") ?: "{}").let { o ->
                for (k in o.keys()) destSeen[k] = o.optInt(k, -1)
            }
        } catch (e: Exception) {
            Log.w(TAG, "bad watch state", e)
        }
    }

    private fun saveWatchState() {
        try {
            val f = JSONObject(); fired.forEach { (k, v) -> f.put(k, v) }
            val st = JSONObject(); startedAt.forEach { (k, v) -> st.put(k, v) }
            val d = JSONObject(); destSeen.forEach { (k, v) -> d.put(k, v) }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_FIRED_JSON, f.toString())
                .putString(KEY_STARTED_JSON, st.toString())
                .putString(KEY_DEST_JSON, d.toString())
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "save watch state failed", e)
        }
    }

    private fun contentIntent(deep: String?): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!deep.isNullOrBlank()) putExtra(MainActivity.EXTRA_DEEP_LINK, deep)
        }
        val req = 4102 + ((deep ?: "").hashCode() and 0x0FFF)
        return PendingIntent.getActivity(
            this, req, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildOngoing(title: String, text: String, deep: String?) =
        NotificationCompat.Builder(this, CH_ONGOING)
            .setSmallIcon(R.drawable.ic_stat_bus)
            .setContentTitle(Lang.t(title) ?: title)
            .setContentText(Lang.t(text) ?: text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(contentIntent(deep))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    private fun alert(title: String, bigTitle: String, body: String, tag: String, strong: Boolean, deep: String? = null) {
        val builder = NotificationCompat.Builder(this, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_bus)
            .setContentTitle(Lang.t(title) ?: title)
            .setContentText(Lang.t(bigTitle) ?: bigTitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(Lang.t("$bigTitle\n$body") ?: "$bigTitle\n$body"))
            .setContentIntent(contentIntent(deep))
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
            nm.notify(ONGOING_ID, buildOngoing(title, text, null))
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun stopEverything() {
        running = false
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
        private const val KEY_FIRED_JSON = "fired_json"
        private const val KEY_STARTED_JSON = "started_json"
        private const val KEY_DEST_JSON = "dest_json"
        private const val CH_ONGOING = "ride_ongoing"
        private const val CH_ALERTS = "ride_alerts"
        private const val ONGOING_ID = 4101
        private const val TEST_ID = 4198
        private const val ALERT_TAG_BASE = 4200
        private const val TICK_MS = 5000L

        @Volatile
        var running = false
            private set

        /** 建立下車提醒通知渠道；前景服務與設定頁「測試通知」共用。 */
        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            Lang.init(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val ongoingName = Lang.t(context, "下車提醒進行中")?.toString() ?: "下車提醒進行中"
            val ongoingDesc = Lang.t(context, "進行下車提醒時顯示的常駐通知")?.toString() ?: "進行下車提醒時顯示的常駐通知"
            val alertName = Lang.t(context, "下車到站提醒")?.toString() ?: "下車到站提醒"
            val alertDesc = Lang.t(context, "下一站或到達下車站時的通知")?.toString() ?: "下一站或到達下車站時的通知"
            val ongoing = NotificationChannel(CH_ONGOING, ongoingName, NotificationManager.IMPORTANCE_LOW).apply {
                description = ongoingDesc
                setShowBadge(false)
            }
            val alerts = NotificationChannel(CH_ALERTS, alertName, NotificationManager.IMPORTANCE_HIGH).apply {
                description = alertDesc
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 240, 90, 240)
            }
            nm.createNotificationChannel(ongoing)
            nm.createNotificationChannel(alerts)
        }

        /** 原生測試通知：Android WebView 不支援頁面 Notification 時，用來驗證通知、響聲及震動。 */
        fun testAlert(context: Context): Boolean {
            val ctx = context.applicationContext ?: context
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return false
            return try {
                ensureChannels(ctx)
                Lang.init(ctx)
                val intent = Intent(ctx, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val pi = PendingIntent.getActivity(
                    ctx, TEST_ID, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val title = "測試提醒"
                val big = "下車提醒 · 通知、響聲及震動正常"
                val body = "看到這則通知，代表 Android 背景提醒功能正常"
                val builder = NotificationCompat.Builder(ctx, CH_ALERTS)
                    .setSmallIcon(R.drawable.ic_stat_bus)
                    .setContentTitle(Lang.t(ctx, title) ?: title)
                    .setContentText(Lang.t(ctx, big) ?: big)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(Lang.t(ctx, "$big\n$body") ?: "$big\n$body"))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(false)
                    .setVibrate(longArrayOf(0, 240, 90, 240))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build()
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify("ride-test", ALERT_TAG_BASE + 7, builder)
                true
            } catch (e: Exception) {
                Log.w(TAG, "testAlert failed", e)
                false
            }
        }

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
