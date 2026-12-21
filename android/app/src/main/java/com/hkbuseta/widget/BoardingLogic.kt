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
    const val PHASE_MISS_PROMPT = "MISS_PROMPT"
    const val PHASE_MISS_SEARCHING = "MISS_SEARCHING"
    const val PHASE_MISS_RESULT = "MISS_RESULT"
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

    /**
     * Whether an ETA lookup should call the heavy-rail MTR next-train API.
     *
     * MTR Bus is also branded "MTR" (co == "MTR") but its first commute leg is
     * kind "bus" and it must go through the bus/MTR-Bus schedule endpoint.
     * Only the original same-line trip of an MTR heavy-rail commute uses rail.
     */
    fun usesRailEta(firstKind: String, tripKind: String? = null): Boolean =
        firstKind == "mtr" && (tripKind == null || tripKind == KIND_SAME)

    const val FLOW_ARRIVAL = "arrival"
    const val FLOW_MISS = "miss"

    data class TripEval(
        val etaMin: Int,
        val arrivalAt: Long,
        val slackMin: Int,
        val catchable: Boolean,
        val onTime: Boolean
    )

    data class MissInfo(val anchorAt: Long, val reason: String)

    data class SameLinePick(val etaAt: Long, val eval: TripEval, val viable: Boolean, val scheduled: Boolean = false)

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

    /**
     * 判斷出門教練而家係咪「趕不上」，同埋邊一班係被追唔到嘅 anchor：
     *  - arrive_late：所有官方班次都嚟唔切 deadline → anchor = 最早一班官方 ETA；
     *  - too_soon：有趕得切 deadline 嘅班次，但全部未行到站（walk+buffer 唔夠）→ anchor = 最早一班；
     *  - 其他（wait/go/tight）回 null。
     * 規則對齊 CommuteLogic.decide，只讀官方 ETA，唔會自製班次。
     */
    fun detectMiss(
        etasAt: List<Long>,
        nowMs: Long,
        walkMin: Int,
        bufferMin: Int,
        rideMin: Int,
        postWalkMin: Int,
        deadlineAt: Long
    ): MissInfo? {
        if (walkMin < 0 || bufferMin < 0 || rideMin <= 0 || postWalkMin < 0) return null
        val upcoming = etasAt.filter { it >= nowMs - 60_000L }.sorted()
        if (upcoming.isEmpty()) return null
        // 同 CommuteLogic.etaMinutes 一樣以「分鐘」去重，但保留官方絕對時間
        val seen = HashSet<Long>()
        val uniq = ArrayList<Long>()
        for (t in upcoming) {
            val m = Math.floorDiv(t - nowMs, 60_000L).coerceAtLeast(0L)
            if (seen.add(m)) uniq.add(t)
        }
        val travelMs = (rideMin + postWalkMin) * 60_000L
        val onTime = uniq.filter { it + travelMs <= deadlineAt }
        if (onTime.isEmpty()) return MissInfo(uniq.first(), "arrive_late")
        val needMs = (walkMin + bufferMin) * 60_000L
        val catchable = onTime.filter { it - nowMs >= needMs }
        if (catchable.isEmpty()) return MissInfo(onTime.first(), "too_soon")
        return null
    }

    /**
     * 新「趕不上」補救：同線下一班官方 ETA。
     *  - 嚴格遲過被追唔到嗰班（anchorAt + 30 秒），亦唔接受已經過咗 15 秒以上嘅 ETA；
     *  - 由最早一班開始睇，第一班 catchable＋onTime 就係可行候選；
     *  - 如果全部都唔可行，回傳最早一班官方「下一班」做參考（viable=false），介面會標「趕唔切」。
     */
    fun pickSameLineNext(
        etasAt: List<Long>,
        nowMs: Long,
        anchorAt: Long,
        walkMin: Int,
        bufferMin: Int,
        rideMin: Int,
        postWalkMin: Int,
        deadlineAt: Long
    ): SameLinePick? {
        val sorted = etasAt.filter { it >= nowMs - 15_000L && it > anchorAt + 30_000L }.sorted()
        var reference: SameLinePick? = null
        for (t in sorted) {
            val evl = evaluateTrip(t, nowMs, walkMin, bufferMin, rideMin, postWalkMin, deadlineAt)
            val pick = SameLinePick(t, evl, evl.catchable && evl.onTime)
            if (reference == null) reference = pick
            if (pick.viable) return pick
        }
        return reference
    }

    /** 同時搜尋結果：最早到達做主卡；另一班做同屏比較；附近最快主卡時保留同線下一班（即使趕唔切）。 */
    fun chooseMissCandidates(
        sameViable: BoardingTrip?,
        alt: BoardingTrip?,
        sameReference: BoardingTrip?
    ): Pair<BoardingTrip?, BoardingTrip?> {
        return when {
            sameViable != null && alt != null ->
                if (alt.arrivalAt < sameViable.arrivalAt) alt to sameViable else sameViable to alt
            alt != null -> alt to sameReference
            sameViable != null -> sameViable to null
            else -> null to null
        }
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
                PHASE_MISS_PROMPT, PHASE_MISS_SEARCHING, PHASE_MISS_RESULT,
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

    /**
     * 係咪應該開「趕不上」60 秒詢問：
     *  - 同一日、同一設定下，miss 流程一經開始（包括用戶取消、搜尋/追蹤完結）就唔會再重複彈；
     *    真機實測見過 15:57 結束追蹤後 15:58 再彈一次，造成同一程車重複打擾；
     *  - 到達流程（FLOW_ARRIVAL）保留舊行為：dismiss 舊班之後，下一班追唔到（anchor 更新）可以再問；
     *  - 不同日／不同設定立即重新判斷。
     */
    fun shouldPromptMiss(event: BoardingEvent?, dayKey: String, sig: String, anchorAt: Long): Boolean {
        if (event == null || event.sig != sig || event.dayKey != dayKey) return true
        if (event.flow == FLOW_MISS) return false
        return when (event.phase) {
            PHASE_PROMPT, PHASE_SEARCHING, PHASE_SAME_NEXT, PHASE_ALT_FOUND, PHASE_NO_ALT, PHASE_TRACKING,
            PHASE_BOARDED_CONFIRMED, PHASE_BOARDED_PRESUMED,
            PHASE_MISS_PROMPT, PHASE_MISS_SEARCHING, PHASE_MISS_RESULT -> false
            PHASE_DISMISSED -> anchorAt > event.tripAt + 30_000L
            else -> true
        }
    }

    /**
     * 60 秒詢問到期時應該流轉嘅狀態：
     *  - PROMPT（趕上車未？）→ BOARDED_PRESUMED（已確認趕上）；
     *  - MISS_PROMPT（需唔需要幫你尋找下一班嗎？）→ 同樣 BOARDED_PRESUMED（視為趕得上）；
     *    只有用戶明確按「需要」先會轉 MISS_SEARCHING 自動搜尋，
     *    按「唔使住」就收返去原本「趕唔上」教練卡。
     */
    fun phaseAfterExpiry(phase: String): String = when (phase) {
        PHASE_PROMPT, PHASE_MISS_PROMPT -> PHASE_BOARDED_PRESUMED
        else -> phase
    }

    /**
     * v2.12.59：询问卡改用「已等」正向计时，base 一定 <= 当前 elapsedRealtime，
     * launcher 的 Chronometer 永远只会计时递增，不会再出现 -00:17 这类负数。
     */
    fun countUpBase(nowElapsedMs: Long, nowWallMs: Long, promptedAtMs: Long): Long {
        val elapsed = (nowWallMs - promptedAtMs).coerceIn(0L, PROMPT_WINDOW_MS)
        return nowElapsedMs - elapsed
    }

    /** 进度条按剩余时间线性收缩，并夹在 0..100，避免时钟跳变导致溢出。 */
    fun remainProgress(expiresAtMs: Long, nowMs: Long): Int {
        val remain = (expiresAtMs - nowMs).coerceIn(0L, PROMPT_WINDOW_MS)
        return ((remain * 100L) / PROMPT_WINDOW_MS).toInt().coerceIn(0, 100)
    }

    /** 到期触发延时（毫秒，非负）；相容墙钟/单调时钟对齐。 */
    fun expiryDelayMs(expiresAtMs: Long, nowMs: Long): Long =
        (expiresAtMs - nowMs).coerceAtLeast(0L)

    fun isBoardedDonePhase(phase: String?): Boolean =
        phase == PHASE_BOARDED_CONFIRMED || phase == PHASE_BOARDED_PRESUMED

    fun isBoardedDone(event: BoardingEvent?): Boolean =
        event != null && isBoardedDonePhase(event.phase)

    fun isEntryPhase(phase: String): Boolean = when (phase) {
        PHASE_PROMPT, PHASE_MISS_PROMPT, PHASE_MISS_SEARCHING, PHASE_MISS_RESULT,
        PHASE_SEARCHING, PHASE_SAME_NEXT, PHASE_ALT_FOUND, PHASE_NO_ALT, PHASE_TRACKING,
        PHASE_BOARDED_CONFIRMED, PHASE_BOARDED_PRESUMED -> true
        else -> false
    }

    /** 收藏行之間同底部預留安全距離；4×3 小工具實測 launcher 回報高度大過真正渲染高度，唔可以食到貼邊。 */
    const val EVENT_ROW_SAFETY_DP = 8f

    /**
     * 小工具事件模式最壞情況固定高度預算（dp）：
     * 卡片上下留白 12＋標題列（22 或字體高度）＋上車站資訊 35/字體高度
     * ＋結果卡（主卡 56＋次卡 5+27＋按鈕 6+34＋上邊距 5 = 133）。
     * 真機 4×3（launcher 回報約 296dp、實際渲染約 245dp）曾因為只預算 182dp 而錯放 2 行收藏，
     * 第二行被裁半；改用最壞情況 205dp 左右＋8dp 安全距離後，296dp 只放 1 行，320dp 先放 2 行。
     */
    fun eventFixedHeightDp(fontScale: Float = 1f): Float {
        val s = fontScale.coerceIn(0.85f, 1.6f)
        val title = maxOf(22f, 17.6f * s)
        val context = maxOf(35f, 29.5f * s + 1f)
        return 12f + title + context + 133f
    }

    /** v2.12.45：事件模式收藏行同其他狀態一樣用寬鬆比例（路線牌 50dp、ETA 40sp＋次班 16.5sp）。 */
    fun eventRowHeightDp(fontScale: Float = 1f): Float {
        return WidgetLogic.favoriteRowHeightDp(fontScale)
    }

    /**
     * 事件模式（上車確認／補救結果）下顯示幾多行收藏；按寬鬆行高 70.7dp 計。
     * v2.12.53：傳入 phase 時，「已上車／已確認趕上」改用實際內容高度 142dp 計，
     * 4×3（296dp）可完整顯示 2 行收藏（142 + 2×70.7 + 8 ≤ 296），唔再因最壞情況預算而只放 1 行；
     * 其餘事件狀態維持最壞情況 205dp 預算，避免 launcher 高報高度時裁切第二行。
     */
    fun rowsForEventHeight(
        heightDp: Int,
        maxRows: Int?,
        fontScale: Float = 1f,
        phase: String? = null
    ): Int {
        if (heightDp <= 0) return 0
        val limit = if (maxRows != null && maxRows in 1..WidgetLogic.MAX_ROWS) maxRows else WidgetLogic.MAX_ROWS
        val fixed = if (isBoardedDonePhase(phase)) eventContentHeightDp(phase!!, fontScale)
        else eventFixedHeightDp(fontScale)
        val usable = heightDp - fixed - EVENT_ROW_SAFETY_DP
        val row = eventRowHeightDp(fontScale)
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
        val row = eventRowHeightDp(fontScale)
        val spare = heightDp - fixedDp - row * rowCount - EVENT_ROW_SAFETY_DP
        if (spare <= 0f) return 0
        return (spare / rowCount).toInt().coerceAtLeast(0).coerceAtMost(40)
    }

    /** 各事件狀態實際內容高度（dp，fontScale=1），用嚟將多出高度平均分到收藏行、避免底部空白或裁切。 */
    fun eventContentHeightDp(phase: String, fontScale: Float = 1f): Float {
        val s = fontScale.coerceIn(0.85f, 1.6f)
        val base = when (phase) {
            PHASE_PROMPT, PHASE_MISS_PROMPT -> 186f
            PHASE_MISS_SEARCHING, PHASE_SEARCHING -> 174f
            PHASE_MISS_RESULT, PHASE_SAME_NEXT, PHASE_ALT_FOUND, PHASE_TRACKING -> 204f
            PHASE_NO_ALT -> 184f
            PHASE_BOARDED_CONFIRMED, PHASE_BOARDED_PRESUMED -> 142f
            else -> 204f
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
    val boardSeq: Int = 0,
    val alightStopName: String = "",
    val alightStopId: String = "",
    val alightLat: Double = Double.NaN,
    val alightLon: Double = Double.NaN,
    val alightSeq: Int = 0,
    val gmbRouteId: String = "",
    val gmbRouteSeq: Int = 0,
    val destEn: String = "",
    val href: String = "",
    val walkMin: Int = 0,
    val etaAt: Long = 0L,
    val rideMin: Int = 0,
    val postWalkMin: Int = 0,
    val arrivalAt: Long = 0L,
    val slackMin: Int = 0,
    val viable: Boolean = true,
    val scheduled: Boolean = false
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("kind", kind); o.put("co", co); o.put("routeNo", routeNo); o.put("bound", bound)
        o.put("routeDest", routeDest); o.put("boardStopName", boardStopName)
        o.put("boardStopId", boardStopId); o.put("gmbRouteId", gmbRouteId)
        o.put("boardSeq", boardSeq); o.put("alightStopName", alightStopName)
        o.put("alightStopId", alightStopId); o.put("alightSeq", alightSeq)
        o.put("gmbRouteSeq", gmbRouteSeq); o.put("destEn", destEn); o.put("href", href)
        o.put("walkMin", walkMin); o.put("etaAt", etaAt); o.put("rideMin", rideMin)
        o.put("postWalkMin", postWalkMin); o.put("arrivalAt", arrivalAt)
        o.put("slackMin", slackMin); o.put("viable", viable); o.put("scheduled", scheduled)
        if (!boardLat.isNaN()) o.put("boardLat", boardLat)
        if (!boardLon.isNaN()) o.put("boardLon", boardLon)
        if (!alightLat.isNaN()) o.put("alightLat", alightLat)
        if (!alightLon.isNaN()) o.put("alightLon", alightLon)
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
                boardSeq = o.optInt("boardSeq", 0),
                alightStopName = o.optString("alightStopName"),
                alightStopId = o.optString("alightStopId"),
                alightLat = o.optDouble("alightLat", Double.NaN),
                alightLon = o.optDouble("alightLon", Double.NaN),
                alightSeq = o.optInt("alightSeq", 0),
                gmbRouteId = o.optString("gmbRouteId"),
                gmbRouteSeq = o.optInt("gmbRouteSeq", 0),
                destEn = o.optString("destEn"),
                href = o.optString("href"),
                walkMin = o.optInt("walkMin", 0),
                etaAt = o.optLong("etaAt", 0L),
                rideMin = o.optInt("rideMin", 0),
                postWalkMin = o.optInt("postWalkMin", 0),
                arrivalAt = o.optLong("arrivalAt", 0L),
                slackMin = o.optInt("slackMin", 0),
                viable = o.optBoolean("viable", true),
                scheduled = o.optBoolean("scheduled", false)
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
    val alightStopName: String = "",
    val alightStopId: String = "",
    val alightLat: Double = Double.NaN,
    val alightLon: Double = Double.NaN,
    val alightSeq: Int = 0,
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
    val flow: String = BoardingLogic.FLOW_ARRIVAL,
    val result: BoardingTrip? = null,
    val secondary: BoardingTrip? = null,
    val reason: String = "",
    val scheduled: Boolean = false
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id); o.put("sig", sig); o.put("dayKey", dayKey); o.put("phase", phase)
        o.put("tripAt", tripAt); o.put("promptedAt", promptedAt); o.put("expiresAt", expiresAt)
        o.put("deadlineAbs", deadlineAbs); o.put("deadlineAt", deadlineAt)
        o.put("co", co); o.put("routeNo", routeNo); o.put("bound", bound)
        o.put("routeDest", routeDest); o.put("boardStopName", boardStopName)
        o.put("boardStopId", boardStopId); o.put("alightStopName", alightStopName)
        o.put("alightStopId", alightStopId); o.put("alightSeq", alightSeq)
        o.put("firstKind", firstKind)
        o.put("firstLine", firstLine); o.put("firstStation", firstStation)
        val dests = org.json.JSONArray(); firstDests.forEach { dests.put(it) }; o.put("firstDests", dests)
        o.put("routeId", routeId); o.put("routeSeq", routeSeq); o.put("destEn", destEn)
        o.put("destName", destName); o.put("walkMin", walkMin); o.put("bufferMin", bufferMin)
        o.put("rideMin", rideMin); o.put("postWalkMin", postWalkMin); o.put("flow", flow)
        o.put("reason", reason); o.put("scheduled", scheduled)
        if (!originLat.isNaN()) o.put("originLat", originLat)
        if (!originLon.isNaN()) o.put("originLon", originLon)
        if (!destLat.isNaN()) o.put("destLat", destLat)
        if (!destLon.isNaN()) o.put("destLon", destLon)
        if (!alightLat.isNaN()) o.put("alightLat", alightLat)
        if (!alightLon.isNaN()) o.put("alightLon", alightLon)
        result?.let { o.put("result", it.toJson()) }
        secondary?.let { o.put("secondary", it.toJson()) }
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
                alightStopName = o.optString("alightStopName"),
                alightStopId = o.optString("alightStopId"),
                alightLat = o.optDouble("alightLat", Double.NaN),
                alightLon = o.optDouble("alightLon", Double.NaN),
                alightSeq = o.optInt("alightSeq", 0),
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
                flow = o.optString("flow", BoardingLogic.FLOW_ARRIVAL).ifBlank { BoardingLogic.FLOW_ARRIVAL },
                result = BoardingTrip.fromJson(o.optJSONObject("result")),
                secondary = BoardingTrip.fromJson(o.optJSONObject("secondary")),
                reason = o.optString("reason"),
                scheduled = o.optBoolean("scheduled", false)
            )
        }
    }
}
