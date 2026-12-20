package com.hkbuseta.widget

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Pure geometry/progress logic for the background ride reminder. Unit-tested on the JVM. */
object RideLogic {
    const val ACC_MAX = 60.0
    const val PERP_MIN = 45.0
    const val PERP_MAX = 120.0
    const val STALE_MS = 90_000L
    const val LEAD_M = 450.0
    const val PRE_M = 250.0
    const val TTL_MS = 3 * 60 * 60 * 1000L

    const val LEVEL_NONE = 0
    const val LEVEL_TWO = 1
    const val LEVEL_HERE = 2
    const val LEVEL_ARRIVED = 3

    data class Stop(val name: String, val lat: Double, val lon: Double)
    data class Projection(val idx: Int, val along: Double, val perp: Double, val cum: DoubleArray, val wide: Boolean = false)

    data class Decision(
        val ok: Boolean,
        val why: String,
        val idx: Int,
        val left: Double,
        val level: Int
    )

    private fun distM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = (lat2 - lat1) * 110540.0
        val cosRef = cos(Math.toRadians((lat1 + lat2) / 2.0))
        val dLon = (lon2 - lon1) * 111320.0 * cosRef
        return sqrt(dLat * dLat + dLon * dLon)
    }

    fun cumulative(stops: List<Stop>): DoubleArray {
        val cum = DoubleArray(stops.size)
        for (i in 1 until stops.size) {
            cum[i] = cum[i - 1] + distM(stops[i - 1].lat, stops[i - 1].lon, stops[i].lat, stops[i].lon)
        }
        return cum
    }

    fun locate(stops: List<Stop>, lat: Double, lon: Double, prevIdx: Int, wide: Boolean): Projection? {
        if (stops.size < 2 || !lat.isFinite() || !lon.isFinite()) return null
        val refLat = stops[0].lat.takeIf { it.isFinite() } ?: 22.3
        val cosRef = cos(Math.toRadians(refLat))
        fun px(v: Double) = v * 111320.0 * cosRef
        fun py(v: Double) = v * 110540.0
        val cum = cumulative(stops)
        val pX = px(lon)
        val pY = py(lat)
        val from = if (!wide && prevIdx >= 0) max(0, prevIdx - 1) else 0
        val to = if (!wide && prevIdx >= 0) min(stops.size - 2, prevIdx + 3) else stops.size - 2
        var bestD = Double.MAX_VALUE
        var bestAlong = 0.0
        for (i in from..to) {
            val a = stops[i]
            val b = stops[i + 1]
            val ax = px(a.lon); val ay = py(a.lat)
            val bx = px(b.lon); val by = py(b.lat)
            val dx = bx - ax; val dy = by - ay
            val l2 = dx * dx + dy * dy
            var t = if (l2 > 0.0) ((pX - ax) * dx + (pY - ay) * dy) / l2 else 0.0
            if (t < 0.0) t = 0.0 else if (t > 1.0) t = 1.0
            val cx = ax + t * dx; val cy = ay + t * dy
            val d = sqrt((pX - cx) * (pX - cx) + (pY - cy) * (pY - cy))
            if (d < bestD) {
                bestD = d
                bestAlong = cum[i] + t * sqrt(l2)
            }
        }
        var idx = -1
        for (i in stops.indices) {
            if (bestAlong >= cum[i] + 12.0) idx = i
        }
        return Projection(idx, bestAlong, bestD, cum, wide)
    }

    /**
     * Evaluate a location fix for a ride.
     * [now] is wall-clock millis; [fixAt] is the location timestamp.
     */
    fun evaluate(
        stops: List<Stop>,
        destIdx: Int,
        prevIdx: Int,
        lat: Double,
        lon: Double,
        acc: Double,
        now: Long,
        fixAt: Long,
        lastFixAt: Long = 0L
    ): Decision {
        if (stops.size < 3 || destIdx <= 0 || destIdx >= stops.size) {
            return Decision(false, "invalid", prevIdx, 0.0, LEVEL_NONE)
        }
        if (!acc.isFinite() || acc > ACC_MAX) return Decision(false, "acc", prevIdx, 0.0, LEVEL_NONE)
        // Reject both stale fixes and impossible future timestamps (device clock / fake GPS).
        if (fixAt <= 0L || now - fixAt > STALE_MS || fixAt > now + 30_000L) {
            return Decision(false, "stale", prevIdx, 0.0, LEVEL_NONE)
        }
        val gate = max(PERP_MIN, min(PERP_MAX, acc * 1.8))
        var res: Projection? = locate(stops, lat, lon, prevIdx, false)?.takeIf { it.perp <= gate }
        if (res == null && (lastFixAt <= 0L || now - lastFixAt > 45_000L)) {
            // Same rule as the Web page: only re-acquire along the whole line after 45s without
            // a valid fix (e.g. phone was locked while the bus passed several stops).
            val wide = locate(stops, lat, lon, prevIdx, true)
            if (wide != null && wide.perp <= gate) res = wide
        }
        if (res == null) return Decision(false, "offroute", prevIdx, 0.0, LEVEL_NONE)
        if (res.perp > gate) return Decision(false, "offroute", prevIdx, 0.0, LEVEL_NONE)
        if (res.idx < 0) {
            // before the first stop: still fresh/on-route, keep prev index
            val left = res.cum[destIdx] - res.along
            return Decision(true, "before", prevIdx, left, LEVEL_NONE)
        }
        // Wide re-acquisition may jump up to 8 stops in one step; narrow fixes remain monotonic +1.
        val cap = if (prevIdx < 0) res.idx else if (res.wide) prevIdx + 8 else prevIdx + 1
        var next = min(res.idx, cap)
        if (next < prevIdx) next = prevIdx
        val left = res.cum[destIdx] - res.along
        val level = when {
            left <= 20.0 || next >= destIdx -> LEVEL_ARRIVED
            next >= destIdx - 1 && left <= LEAD_M -> LEVEL_HERE
            next >= destIdx - 2 && left >= PRE_M -> LEVEL_TWO
            else -> LEVEL_NONE
        }
        return Decision(true, "", next, left, level)
    }

    /** Approximate accuracy independent of the current fix; used only for UI hint. */
    fun isExpired(startsAt: Long, now: Long): Boolean = now - startsAt > TTL_MS

    fun keyMatches(a: String, b: String): Boolean = abs(a.length - b.length) == 0 && a == b
}