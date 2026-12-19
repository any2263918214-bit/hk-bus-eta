package com.hkbuseta.widget

import org.json.JSONObject
import java.util.Locale

/**
 * v2.12.19 上車確認＋自動補救：純 JVM 狀態判斷，唔依賴 Android Framework。
 *
 * 數據誠信原則：
 *  - 觸發「上到車未？」同「同線下一班」只讀官方實時 ETA（EtaClient）傳入嘅絕對時間；
 *  - 附近站搜尋只会由 NearbySearch 產生「已取得官方實時 ETA」嘅候選；
 *  - 本檔唔會自行製造任何班次時間。
 */
internal object BoardingLogic {
    const val PHASE_PROMPT = "PROMPT"
    const val PHASE_SEARCHING = "SEARCHING"
    const val PHASE_SAME_NEXT = "SAME_NEXT"
    const val PHASE_ALT_FOUND = "ALT_FOUND"
    const val PHASE_NO_ALT = "NO_ALT"
    const val PHASE_TRACKING = "TRACKING"
    const val PHASE_BOARDED_CONFIRMED = "BOARDED_CONFIRMED"
    const val PHASE_BOARDED_PRESUMED = "BOARDED_PRESUMED"
    const val PHASE_DISMISSED = "DISMISSED"

    const val PROMPT_WINDOW_MS = 60_000L
    private const val ARRIVAL_EARLY_MS = 30_000L
    private const val ARRIVAL_LATE_MS = 75_000L

    const val KIND_SAME = "SAME"
    const val KIND_ALT = "ALT"

    data class TripEval(
        val etaMin: Int,
        val arrivalAt: Long,
        val slackMin: Int,
        val catchable: Boolean,
        val onTime: Boolean
    )

    /** 目的地／返工最遲時間（當日 0:00 起分鐘，處理 18:00 後跨午夜 deadline）。 */
    fun deadlineAbs(deadline: String, nowMin: Int): Int? {
        val dead0 = CommuteLogic.deadlineMin(deadline) ?: return null
        var d = dead0
        if (nowMin >= 18 * 60 && dead0 < 6 * 60) d += 1440
        return d
    }

    /** 將「當日 0:00 起分鐘」deadline 轉做精確 UTC 毫秒（香港 UTC+8、無夏令時；支援跨午夜 >1440）。 */
    fun deadlineAtMs(deadlineAbs: Int, nowMs: Long): Long {
        val hk = nowMs + 8 * 3_600_000L
        val dayStartHk = hk - Math.floorMod(hk, 86_400_000L)
        return dayStartHk + deadlineAbs * 60_000L - 8 * 3_600_000L
    }

    /**
     * 揀一班剛到站（或 10 秒內到站）而且仲趕得切 deadline 嘅官方班次嚟問「上到車未？」。
     * 回傳該班官方絕對到站時間；冇就 null。
     */
    fun pickPromptTrip(
        etasAt: List<Long>,
        nowMs: Long,
        rideMin: Int?,
        postWalkMin: Int?,
        deadlineAbs: Int,
        nowMin: Int,
        deadlineAtMs: Long? = null
    ): Long? {
        val ride = rideMin ?: return null
        if (ride <= 0) return null
        val post = postWalkMin ?: return null
        if (post < 0) return null
        val sorted = etasAt.filter { it > 0L }.sorted()
        for (t in sorted) {
            if (t < nowMs - ARRIVAL_LATE_MS) continue
            if (t > nowMs + ARRIVAL_EARLY_MS) break
            // 就算而家即刻上車，都要趕得切先值得問；趕唔切就唔阻礙用戶
            if (deadlineAtMs != null) {
                val arrival = t + (ride + post) * 60_000L
                if (arrival <= deadlineAtMs) return t
            } else if (nowMin + ride + post <= deadlineAbs) {
                return t
            }
            return null
        }
        return null
    }

    /** 官方 ETA 清單入面，嚴格遲過已錯過班次嘅下一班。 */
    fun nextAfter(etasAt: List<Long>, missedAt: Long): Long? {
        return etasAt.filter { it > missedAt + 30_000L }.sorted().firstOrNull()
    }

    /**
     * 評估一個官方絕對到站時間：
     *  - catchable：仲有足夠時間行去車站（eta >= walk+buffer）；
     *  - onTime：到達目的地唔遲過 deadline。
     */
    fun evaluateTrip(
        etaAt: Long,
        nowMs: Long,
        walkMin: Int,
        bufferMin: Int,
        rideMin: Int,
        postWalkMin: Int,
        deadlineAt: Long
    ): TripEval {
        val etaMin = Math.floorDiv(etaAt - nowMs, 60_000L).toInt().coerceAtLeast(0)
        val arrivalAt = etaAt + rideMin * 60_000L + postWalkMin * 60_000L
        val slackMin = Math.floorDiv(deadlineAt - arrivalAt, 60_000L).toInt()
        return TripEval(
            etaMin = etaMin,
            arrivalAt = arrivalAt,
            slackMin = slackMin,
            catchable = etaMin >= maxOf(0, walkMin) + maxOf(0, bufferMin),
            onTime = arrivalAt <= deadlineAt
        )
    }

    /**
     * 係咪應該開一個新嘅 60 秒上車確認：
     *  - 同一日、同一設定簽名下，已確認／推定趕上就唔會再問；
     *  - 進行中／已有補救結果／追蹤中唔會打斷；
     *  - 用戶 dismiss 咗嘅舊班次唔會再問，但下一班可以再問。
     */
    fun shouldPrompt(
        event: BoardingEvent?,
        dayKey: String,
        sig: String,
        etasAt: List<Long>,
        nowMs: Long,
        deadlineAbs: Int,
        nowMin: Int,
        rideMin: Int?,
        postWalkMin: Int?,
        deadlineAtMs: Long? = null
    ): Long? {
        val active = event != null && event.sig == sig && event.dayKey == dayKey
        if (active && event != null) {
            when (event.phase) {
                PHASE_PROMPT, PHASE_SEARCHING, PHASE_SAME_NEXT,
                PHASE_ALT_FOUND, PHASE_NO_ALT, PHASE_TRACKING,
                PHASE_BOARDED_CONFIRMED, PHASE_BOARDED_PRESUMED -> return null
                PHASE_DISMISSED -> {
                    val trip = pickPromptTrip(etasAt, nowMs, rideMin, postWalkMin, deadlineAbs, nowMin, deadlineAtMs)
                        ?: return null
                    return if (trip > event.tripAt + 30_000L) trip else null
                }
            }
        }
        return pickPromptTrip(etasAt, nowMs, rideMin, postWalkMin, deadlineAbs, nowMin, deadlineAtMs)
    }

    fun isBoardedDone(event: BoardingEvent?): Boolean =
        event != null && (event.phase == PHASE_BOARDED_CONFIRMED || event.phase == PHASE_BOARDED_PRESUMED)

    fun isEntryPhase(phase: String): Boolean = when (phase) {
        PHASE_PROMPT, PHASE_SEARCHING, PHASE_SAME_NEXT, PHASE_ALT_FOUND, PHASE_NO_ALT, PHASE_TRACKING,
        PHASE_BOARDED_CONFIRMED, PHASE_BOARDED_PRESUMED -> true
        else -> false
    }

    /** 小工具事件模式固定高度預算（dp，fontScale=1）：標題列＋卡片留白＋上車／補救內容區。 */
    fun eventFixedHeightDp(fontScale: Float = 1f): Float {
        val s = fontScale.coerceIn(0.85f, 1.6f)
        return 18f + maxOf(20f, 17.6f * s) + 144f * s
    }

    fun compactRowHeightDp(fontScale: Float = 1f): Float {
        val s = fontScale.coerceIn(0.85f, 1.6f)
        return 6f + maxOf(44f, 40f * s)
    }

    /** 事件模式（上車確認／補救結果）下顯示幾多行收藏；4×3（296dp）可保留 2 行。 */
    fun rowsForEventHeight(heightDp: Int, maxRows: Int?, fontScale: Float = 1f): Int {
        if (heightDp <= 0) return 0
        val limit = if (maxRows != null && maxRows in 1..WidgetLogic.MAX_ROWS) maxRows else WidgetLogic.MAX_ROWS
        val usable = heightDp - eventFixedHeightDp(fontScale) - 4f
        val row = compactRowHeightDp(fontScale)
        if (usable < row) return 0
        return (usable / row).toInt().coerceIn(0, limit)
    }

    fun fillEventRowExtraPaddingDp(
        heightDp: Int,
        rowCount: Int,
        fontScale: Float = 1f,
        fixedDp: Float = eventFixedHeightDp(fontScale)
    ): Int {
        if (heightDp <= 0 || rowCount <= 0) return 0
        val row = compactRowHeightDp(fontScale)
        val spare = heightDp - fixedDp - row * rowCount - 4f
        if (spare <= 0f) return 0
        return (spare / rowCount).toInt().coerceAtLeast(0).coerceAtMost(40)
    }

    /** 各事件狀態實際內容高度（dp，fontScale=1），用嚟將多出高度平均分到收藏行、避免底部空白。 */
    fun eventContentHeightDp(phase: String, fontScale: Float = 1f): Float {
        val s = fontScale.coerceIn(0.85f, 1.6f)
        val base = when (phase) {
            PHASE_PROMPT -> 186f
            PHASE_SEARCHING -> 170f
            PHASE_SAME_NEXT -> 174f
            PHASE_ALT_FOUND, PHASE_TRACKING -> 187f
            PHASE_NO_ALT -> 170f
            PHASE_BOARDED_CONFIRMED, PHASE_BOARDED_PRESUMED -> 110f
            else -> 186f
        }
        return 1f + (base - 1f) * s
    }
}

/** 官方實時 ETA 支撐嘅單一班次結果（同線下一班 或 附近站替代）。 */
data class BoardingTrip(
    val kind: String = BoardingLogic.KIND_SAME,
    val co: String = "",
    val routeNo: String = "",
    val bound: String = "O",
    val routeDest: String = "",
    val boardStopName: String = "",
    val boardStopId: String = "",
    val boardLat: Double = Double.NaN,
    val boardLon: Double = Double.NaN,
    val gmbRouteId: String = "",
    val gmbRouteSeq: Int = 0,
    val destEn: String = "",
    val href: String = "",
    val walkMin: Int = 0,
    val etaAt: Long = 0L,
    val rideMin: Int = 0,
    val postWalkMin: Int = 0,
    val arrivalAt: Long = 0L,
    val slackMin: Int = 0
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
            .put("kind", kind).put("co", co).put("routeNo", routeNo).put("bound", bound)
            .put("routeDest", routeDest).put("boardStopName", boardStopName)
            .put("boardStopId", boardStopId).put("gmbRouteId", gmbRouteId)
            .put("gmbRouteSeq", gmbRouteSeq).put("destEn", destEn).put("href", href)
            .put("walkMin", walkMin).put("etaAt", etaAt).put("rideMin", rideMin)
            .put("postWalkMin", postWalkMin).put("arrivalAt", arrivalAt).put("slackMin", slackMin)
        if (!boardLat.isNaN()) o.put("boardLat", boardLat)
        if (!boardLon.isNaN()) o.put("boardLon", boardLon)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject?): BoardingTrip? {
            if (o == null) return null
            if (o.optString("routeNo").isBlank() || o.optLong("etaAt", 0L) <= 0L) return null
            return BoardingTrip(
                kind = o.optString("kind", BoardingLogic.KIND_SAME),
                co = o.optString("co"),
                routeNo = o.optString("routeNo"),
                bound = o.optString("bound", "O"),
                routeDest = o.optString("routeDest"),
                boardStopName = o.optString("boardStopName"),
                boardStopId = o.optString("boardStopId"),
                boardLat = o.optDouble("boardLat", Double.NaN),
                boardLon = o.optDouble("boardLon", Double.NaN),
                gmbRouteId = o.optString("gmbRouteId"),
                gmbRouteSeq = o.optInt("gmbRouteSeq", 0),
                destEn = o.optString("destEn"),
                href = o.optString("href"),
                walkMin = o.optInt("walkMin", 0),
                etaAt = o.optLong("etaAt", 0L),
                rideMin = o.optInt("rideMin", 0),
                postWalkMin = o.optInt("postWalkMin", 0),
                arrivalAt = o.optLong("arrivalAt", 0L),
                slackMin = o.optInt("slackMin", 0)
            )
        }
    }
}

/** 一個上車確認事件：由到站提示到補救結果／已上車，全部沿用同一簽名。 */
data class BoardingEvent(
    val id: Long = 0L,
    val sig: String = "",
    val dayKey: String = "",
    val phase: String = BoardingLogic.PHASE_DISMISSED,
    val tripAt: Long = 0L,
    val promptedAt: Long = 0L,
    val expiresAt: Long = 0L,
    val deadlineAbs: Int = 0,
    val deadlineAt: Long = 0L,
    val co: String = "",
    val routeNo: String = "",
    val bound: String = "O",
    val routeDest: String = "",
    val boardStopName: String = "",
    val boardStopId: String = "",
    val firstKind: String = "bus",
    val firstLine: String = "",
    val firstStation: String = "",
    val firstDests: List<String> = emptyList(),
    val routeId: String = "",
    val routeSeq: Int = 0,
    val destEn: String = "",
    val destName: String = "",
    val walkMin: Int = 0,
    val bufferMin: Int = 0,
    val rideMin: Int = 0,
    val postWalkMin: Int = 0,
    val originLat: Double = Double.NaN,
    val originLon: Double = Double.NaN,
    val destLat: Double = Double.NaN,
    val destLon: Double = Double.NaN,
    val result: BoardingTrip? = null,
    val reason: String = ""
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
            .put("id", id).put("sig", sig).put("dayKey", dayKey).put("phase", phase)
            .put("tripAt", tripAt).put("promptedAt", promptedAt).put("expiresAt", expiresAt)
            .put("deadlineAbs", deadlineAbs).put("deadlineAt", deadlineAt)
            .put("co", co).put("routeNo", routeNo).put("bound", bound)
            .put("routeDest", routeDest).put("boardStopName", boardStopName)
            .put("boardStopId", boardStopId).put("firstKind", firstKind)
            .put("firstLine", firstLine).put("firstStation", firstStation)
            .put("firstDests", org.json.JSONArray().also { a -> firstDests.forEach { a.put(it) } })
            .put("routeId", routeId).put("routeSeq", routeSeq).put("destEn", destEn)
            .put("destName", destName).put("walkMin", walkMin).put("bufferMin", bufferMin)
            .put("rideMin", rideMin).put("postWalkMin", postWalkMin).put("reason", reason)
        if (!originLat.isNaN()) o.put("originLat", originLat)
        if (!originLon.isNaN()) o.put("originLon", originLon)
        if (!destLat.isNaN()) o.put("destLat", destLat)
        if (!destLon.isNaN()) o.put("destLon", destLon)
        result?.let { o.put("result", it.toJson()) }
        return o
    }

    companion object {
        fun fromJson(o: JSONObject?): BoardingEvent? {
            if (o == null) return null
            val phase = o.optString("phase", "")
            if (phase.isBlank()) return null
            val dests = ArrayList<String>()
            o.optJSONArray("firstDests")?.let { a ->
                for (i in 0 until a.length()) {
                    val v = a.optString(i, "").trim()
                    if (v.isNotBlank()) dests.add(v)
                }
            }
            return BoardingEvent(
                id = o.optLong("id", 0L),
                sig = o.optString("sig"),
                dayKey = o.optString("dayKey"),
                phase = phase,
                tripAt = o.optLong("tripAt", 0L),
                promptedAt = o.optLong("promptedAt", 0L),
                expiresAt = o.optLong("expiresAt", 0L),
                deadlineAbs = o.optInt("deadlineAbs", 0),
                deadlineAt = o.optLong("deadlineAt", 0L),
                co = o.optString("co"),
                routeNo = o.optString("routeNo"),
                bound = o.optString("bound", "O"),
                routeDest = o.optString("routeDest"),
                boardStopName = o.optString("boardStopName"),
                boardStopId = o.optString("boardStopId"),
                firstKind = o.optString("firstKind", "bus"),
                firstLine = o.optString("firstLine"),
                firstStation = o.optString("firstStation"),
                firstDests = dests,
                routeId = o.optString("routeId"),
                routeSeq = o.optInt("routeSeq", 0),
                destEn = o.optString("destEn"),
                destName = o.optString("destName"),
                walkMin = o.optInt("walkMin", 0),
                bufferMin = o.optInt("bufferMin", 0),
                rideMin = o.optInt("rideMin", 0),
                postWalkMin = o.optInt("postWalkMin", 0),
                originLat = o.optDouble("originLat", Double.NaN),
                originLon = o.optDouble("originLon", Double.NaN),
                destLat = o.optDouble("destLat", Double.NaN),
                destLon = o.optDouble("destLon", Double.NaN),
                result = BoardingTrip.fromJson(o.optJSONObject("result")),
                reason = o.optString("reason")
            )
        }
    }
}
