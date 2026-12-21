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
    const val PERP_MAX = 160.0
    const val PERP_CAP_ACC = 120.0
    /* v2.12.66：官方道路走線模式與無線形後備走廊 */
    const val PATH_PERP_MIN = 65.0
    const val PATH_PERP_MAX = 200.0
    const val CHORD_PERP_MIN = 220.0
    const val CHORD_PERP_MAX = 450.0
    const val SPEED_FREE_MPS = 6.0
    const val SPEED_CORRIDOR_M = 5.0
    const val STALE_MS = 90_000L
    const val LEAD_M = 450.0
    const val PRE_M = 250.0
    const val TTL_MS = 3 * 60 * 60 * 1000L
    const val BOARD_EARLY_MS = 15_000L
    const val BOARD_GPS_WINDOW_MS = 45_000L
    const val BOARD_GPS_M = 80.0

    const val LEVEL_NONE = 0
    const val LEVEL_TWO = 1
    const val LEVEL_HERE = 2
    const val LEVEL_ARRIVED = 3

    data class Stop(val name: String, val lat: Double, val lon: Double)
    data class Point(val lat: Double, val lon: Double)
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

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        distM(lat1, lon1, lat2, lon2)

    /** Whether a waiting ride should now be treated as boarded. */
    fun shouldAutoBoard(
        candEtaAt: Long,
        now: Long,
        distToBoardM: Double?,
        boardEarlyMs: Long = BOARD_EARLY_MS,
        gpsWindowMs: Long = BOARD_GPS_WINDOW_MS,
        gpsNearM: Double = BOARD_GPS_M
    ): Boolean {
        if (candEtaAt <= 0L) return true
        if (now >= candEtaAt - boardEarlyMs) return true
        if (distToBoardM != null && distToBoardM.isFinite() && distToBoardM <= gpsNearM &&
            now >= candEtaAt - gpsWindowMs) return true
        return false
    }

    fun cumulative(stops: List<Stop>): DoubleArray {
        val cum = DoubleArray(stops.size)
        for (i in 1 until stops.size) {
            cum[i] = cum[i - 1] + distM(stops[i - 1].lat, stops[i - 1].lon, stops[i].lat, stops[i].lon)
        }
        return cum
    }

    /**
     * Dynamic corridor: normal accuracy-based gate, widened gradually at bus speeds.
     * Long stop spacing / highway sections no longer pause the reminder at 45–120 m.
     */
    fun gateFor(acc: Double, speedMps: Double = 0.0): Double {
        val safeAcc = if (acc.isFinite() && acc > 0.0) acc else 0.0
        val safeSpeed = if (speedMps.isFinite()) speedMps.coerceIn(0.0, 35.0) else 0.0
        val speedBonus = max(0.0, safeSpeed - SPEED_FREE_MPS) * SPEED_CORRIDOR_M
        return max(PERP_MIN, min(PERP_MAX, safeAcc * 1.8 + speedBonus))
    }

    /** v2.12.66：沿運輸署 CSDI 官方道路走線時的走廊。 */
    fun gateForPath(acc: Double, speedMps: Double = 0.0): Double {
        val safeAcc = if (acc.isFinite() && acc > 0.0) acc else 0.0
        val safeSpeed = if (speedMps.isFinite()) speedMps.coerceIn(0.0, 35.0) else 0.0
        val speedBonus = max(0.0, safeSpeed - SPEED_FREE_MPS) * SPEED_CORRIDOR_M
        return max(PATH_PERP_MIN, min(PATH_PERP_MAX, safeAcc * 1.8 + speedBonus))
    }

    /** v2.12.66：沒有官方走線時，站點直線弦在彎路可能偏出過百米，後備走廊要放寬。 */
    fun gateForLooseChord(acc: Double, speedMps: Double = 0.0): Double {
        val safeAcc = if (acc.isFinite() && acc > 0.0) acc else 0.0
        val safeSpeed = if (speedMps.isFinite()) speedMps.coerceIn(0.0, 35.0) else 0.0
        val speedBonus = max(0.0, safeSpeed - SPEED_FREE_MPS) * SPEED_CORRIDOR_M
        return max(CHORD_PERP_MIN, min(CHORD_PERP_MAX, safeAcc * 1.8 + speedBonus))
    }

    fun locate(
        stops: List<Stop>,
        lat: Double,
        lon: Double,
        prevIdx: Int,
        wide: Boolean,
        floorIdx: Int = 0
    ): Projection? {
        if (stops.size < 2 || !lat.isFinite() || !lon.isFinite()) return null
        val refLat = stops[0].lat.takeIf { it.isFinite() } ?: 22.3
        val cosRef = cos(Math.toRadians(refLat))
        fun px(v: Double) = v * 111320.0 * cosRef
        fun py(v: Double) = v * 110540.0
        val cum = cumulative(stops)
        val pX = px(lon)
        val pY = py(lat)
        val floor = floorIdx.coerceIn(0, max(0, stops.size - 2))
        val from = if (!wide && prevIdx >= 0) max(floor, prevIdx - 1) else floor
        val to = if (!wide && prevIdx >= 0) min(stops.size - 2, max(from, prevIdx + 3)) else stops.size - 2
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
        // 由上車站起計時：投影被下限夾到上車站時，不可回報成上車站之前的索引。
        if (floor > 0 && idx < floor) idx = floor
        return Projection(idx, bestAlong, bestD, cum, wide)
    }

    /**
     * v2.12.66：投影到官方道路走線（[path] 為 boardIdx→destIdx 的 [lat,lon] 點列）。
     * 以站點在走線上的投影里程決定已過站數，剩餘距離用走線總長減目前投影里程。
     */
    fun locatePath(
        stops: List<Stop>,
        path: List<Point>,
        destIdx: Int,
        lat: Double,
        lon: Double,
        prevIdx: Int,
        wide: Boolean,
        floorIdx: Int = 0
    ): Projection? {
        if (stops.size < 2 || path.size < 2 || !lat.isFinite() || !lon.isFinite()) return null
        val refLat = stops[0].lat.takeIf { it.isFinite() } ?: 22.3
        val cosRef = cos(Math.toRadians(refLat))
        fun px(v: Double) = v * 111320.0 * cosRef
        fun py(v: Double) = v * 110540.0
        val n = path.size
        val xs = DoubleArray(n) { px(path[it].lon) }
        val ys = DoubleArray(n) { py(path[it].lat) }
        val pathCum = DoubleArray(n)
        for (i in 1 until n) {
            pathCum[i] = pathCum[i - 1] + sqrt((xs[i] - xs[i - 1]) * (xs[i] - xs[i - 1]) + (ys[i] - ys[i - 1]) * (ys[i] - ys[i - 1]))
        }
        val total = pathCum[n - 1]
        if (!(total > 0.0)) return null
        fun proj(x: Double, y: Double): Pair<Double, Double>? {
            var bestD = Double.MAX_VALUE
            var bestAlong = 0.0
            for (i in 0 until n - 1) {
                val dx = xs[i + 1] - xs[i]
                val dy = ys[i + 1] - ys[i]
                val l2 = dx * dx + dy * dy
                var t = if (l2 > 0.0) ((x - xs[i]) * dx + (y - ys[i]) * dy) / l2 else 0.0
                if (t < 0.0) t = 0.0 else if (t > 1.0) t = 1.0
                val cx = xs[i] + t * dx
                val cy = ys[i] + t * dy
                val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy))
                if (d < bestD) {
                    bestD = d
                    bestAlong = pathCum[i] + t * sqrt(l2)
                }
            }
            return if (bestD == Double.MAX_VALUE) null else Pair(bestAlong, bestD)
        }
        val hit = proj(px(lon), py(lat)) ?: return null
        val floor = floorIdx.coerceIn(0, max(0, min(destIdx, stops.size - 1)))
        val dest = destIdx.coerceIn(floor, stops.size - 1)
        val cum = DoubleArray(stops.size)
        var prev = 0.0
        for (i in floor..dest) {
            if (i == dest) {
                cum[i] = total
            } else {
                val q = proj(px(stops[i].lon), py(stops[i].lat))
                var a = q?.first ?: prev
                if (a < prev) a = prev
                if (a > total) a = total
                cum[i] = a
                prev = a
            }
        }
        var idx = -1
        for (i in floor until dest) {
            if (hit.first >= cum[i] + 12.0) idx = i
        }
        if (floor > 0 && idx < floor) idx = floor
        return Projection(idx, hit.first, hit.second, cum, wide)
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
        lastFixAt: Long = 0L,
        boardIdx: Int = 0,
        speedMps: Double = 0.0,
        path: List<Point> = emptyList(),
        chordLoose: Boolean = false
    ): Decision {
        if (stops.size < 3 || destIdx <= 0 || destIdx >= stops.size) {
            return Decision(false, "invalid", prevIdx, 0.0, LEVEL_NONE)
        }
        if (!acc.isFinite() || acc > ACC_MAX) return Decision(false, "acc", prevIdx, 0.0, LEVEL_NONE)
        // Reject both stale fixes and impossible future timestamps (device clock / fake GPS).
        if (fixAt <= 0L || now - fixAt > STALE_MS || fixAt > now + 30_000L) {
            return Decision(false, "stale", prevIdx, 0.0, LEVEL_NONE)
        }
        val board = boardIdx.coerceIn(0, destIdx)
        val onPath = path.size >= 2
        val gate = when {
            onPath -> gateForPath(acc, speedMps)
            chordLoose -> gateForLooseChord(acc, speedMps)
            else -> gateFor(acc, speedMps)
        }
        var res: Projection? = (if (onPath) {
            locatePath(stops, path, destIdx, lat, lon, prevIdx, false, board)
        } else {
            locate(stops, lat, lon, prevIdx, false, board)
        })?.takeIf { it.perp <= gate }
        if (res == null && (lastFixAt <= 0L || now - lastFixAt > 45_000L)) {
            // Only re-acquire forward from the boarding stop after 45s without a valid fix.
            // Starting from boardIdx prevents a loop route from snapping back to an earlier lap.
            val wide = if (onPath) {
                locatePath(stops, path, destIdx, lat, lon, prevIdx, true, board)
            } else {
                locate(stops, lat, lon, prevIdx, true, board)
            }
            if (wide != null && wide.perp <= gate) res = wide
        }
        if (res == null) return Decision(false, "offroute", prevIdx, 0.0, LEVEL_NONE)
        if (res.perp > gate) return Decision(false, "offroute", prevIdx, 0.0, LEVEL_NONE)
        val effectivePrev = if (prevIdx < board) board else prevIdx
        if (res.idx < 0 && board == 0) {
            // before the first stop: still fresh/on-route, keep prev index
            val left = res.cum[destIdx] - res.along
            return Decision(true, "before", prevIdx, left, LEVEL_NONE)
        }
        // Wide re-acquisition may jump up to 8 stops in one step; narrow fixes remain monotonic +1.
        val cap = if (res.wide) effectivePrev + 8 else effectivePrev + 1
        var next = min(max(res.idx, board), cap)
        if (next < effectivePrev) next = effectivePrev
        val left = res.cum[destIdx] - res.along
        val span = destIdx - board
        val level = when {
            left <= 20.0 || next >= destIdx -> LEVEL_ARRIVED
            next >= destIdx - 1 && left <= LEAD_M -> LEVEL_HERE
            // If the boarding stop is already next to the destination, wait for HERE instead of
            // firing a premature "prepare" alert right after boarding.
            span >= 2 && next >= destIdx - 2 && left >= PRE_M -> LEVEL_TWO
            else -> LEVEL_NONE
        }
        return Decision(true, "", next, left, level)
    }

    /** Approximate accuracy independent of the current fix; used only for UI hint. */
    fun isExpired(startsAt: Long, now: Long): Boolean = now - startsAt > TTL_MS

    fun keyMatches(a: String, b: String): Boolean = abs(a.length - b.length) == 0 && a == b
}