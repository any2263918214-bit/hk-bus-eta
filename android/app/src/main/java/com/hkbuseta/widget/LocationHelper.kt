package com.hkbuseta.widget

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.util.Log
import androidx.core.content.ContextCompat

/** v2.12.19：只為「附近站替代」取得最近位置；唔會將位置當作 ETA 資料。 */
internal object LocationHelper {
    private const val TAG = "NextBusWidget"
    private const val MAX_AGE_MS = 30 * 60_000L

    /**
     * 優先次序：
     *  1. 30 分鐘內最新嘅位置（網頁同步或原生 last-known；邊個新用邊個）；
     *  2. 原本上車站座標（用戶啱啱錯過班次，通常仍然喺站頭附近）。
     * 全部失效就回 null，交由 UI 明確講「未取得位置」，唔會亂估。
     */
    fun bestOrigin(context: Context, fallbackLat: Double, fallbackLon: Double, nowMs: Long): Pair<Double, Double>? {
        var best: WidgetStore.StoredLocation? = null
        val stored = WidgetStore.getLocation(context)
        if (stored != null && nowMs - stored.at in 0..MAX_AGE_MS) best = stored
        val native = nativeLastKnown(context)
        if (native != null) {
            if (native.at > 0 && nowMs - native.at in 0..MAX_AGE_MS) {
                if (best == null || native.at > best.at) best = native
                WidgetStore.saveLocation(context, native.lat, native.lon, native.at, "native")
            }
        }
        if (best != null) return best.lat to best.lon
        if (!fallbackLat.isNaN() && !fallbackLon.isNaN() && fallbackLat in 22.0..22.6 && fallbackLon in 113.7..114.5) {
            return fallbackLat to fallbackLon
        }
        return null
    }

    private fun nativeLastKnown(context: Context): WidgetStore.StoredLocation? {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            var out: WidgetStore.StoredLocation? = null
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                val loc = try { lm.getLastKnownLocation(p) } catch (e: Exception) { null } ?: continue
                if (out == null || loc.time > out.at) {
                    out = WidgetStore.StoredLocation(loc.latitude, loc.longitude, loc.time, p)
                }
            }
            out
        } catch (e: SecurityException) {
            null
        } catch (e: Exception) {
            Log.w(TAG, "native last location unavailable", e)
            null
        }
    }
}
