package com.hkbuseta.widget

import org.json.JSONObject

/**
 * v2.12.21：手動追蹤班次嘅詳情頁工作階段。
 *
 * 只保存「官方 ETA 支撐嘅 BoardingTrip」＋官方站點／目的地座標，唔會自製任何班次、
 * 路線線形或位置。stage 由用戶喺詳情頁確認（上車／下車／到達）或由小工具「是」更新：
 *  - PRE_BOARD：上車前，地圖用實時 GPS＋最近步行路線帶去上車站；
 *  - ON_BOARD：上車後，沿運輸署 CSDI 官方線形追蹤，去下車站；
 *  - WALK_TO_DEST：下車後，用實時 GPS＋最近步行路線去目的地；
 *  - ARRIVED：已到達。
 */
data class TrackingSession(
    val id: Long = 0L,
    val stage: String = STAGE_PRE_BOARD,
    val trip: BoardingTrip = BoardingTrip(),
    val destName: String = "",
    val destLat: Double = Double.NaN,
    val destLon: Double = Double.NaN,
    val deadlineAt: Long = 0L,
    val startedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val stageAt: Long = 0L,
    val locatedAt: Long = 0L,
    val locatedLat: Double = Double.NaN,
    val locatedLon: Double = Double.NaN,
    val locatedAcc: Double = 0.0
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("version", 1); o.put("id", id); o.put("stage", normalizeStage(stage))
        o.put("trip", trip.toJson()); o.put("destName", destName)
        o.put("deadlineAt", deadlineAt); o.put("startedAt", startedAt)
        o.put("updatedAt", updatedAt); o.put("stageAt", stageAt); o.put("locatedAt", locatedAt)
        if (!destLat.isNaN() && !destLon.isNaN()) { o.put("destLat", destLat); o.put("destLon", destLon) }
        if (!locatedLat.isNaN() && !locatedLon.isNaN()) {
            o.put("locatedLat", locatedLat); o.put("locatedLon", locatedLon); o.put("locatedAcc", locatedAcc)
        }
        return o
    }

    companion object {
        const val STAGE_PRE_BOARD = "PRE_BOARD"
        const val STAGE_ON_BOARD = "ON_BOARD"
        const val STAGE_WALK_TO_DEST = "WALK_TO_DEST"
        const val STAGE_ARRIVED = "ARRIVED"

        fun normalizeStage(s: String?): String = when (s?.trim()?.uppercase()) {
            STAGE_ON_BOARD -> STAGE_ON_BOARD
            STAGE_WALK_TO_DEST -> STAGE_WALK_TO_DEST
            STAGE_ARRIVED -> STAGE_ARRIVED
            else -> STAGE_PRE_BOARD
        }

        fun fromJson(o: JSONObject?): TrackingSession? {
            if (o == null) return null
            val trip = BoardingTrip.fromJson(o.optJSONObject("trip")) ?: return null
            if (trip.routeNo.isBlank()) return null
            return TrackingSession(
                id = o.optLong("id", 0L),
                stage = normalizeStage(o.optString("stage")),
                trip = trip,
                destName = o.optString("destName"),
                destLat = o.optDouble("destLat", Double.NaN),
                destLon = o.optDouble("destLon", Double.NaN),
                deadlineAt = o.optLong("deadlineAt", 0L),
                startedAt = o.optLong("startedAt", 0L),
                updatedAt = o.optLong("updatedAt", 0L),
                stageAt = o.optLong("stageAt", 0L),
                locatedAt = o.optLong("locatedAt", 0L),
                locatedLat = o.optDouble("locatedLat", Double.NaN),
                locatedLon = o.optDouble("locatedLon", Double.NaN),
                locatedAcc = o.optDouble("locatedAcc", 0.0)
            )
        }
    }
}