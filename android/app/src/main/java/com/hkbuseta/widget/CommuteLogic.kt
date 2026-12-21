package com.hkbuseta.widget

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * 出門教練純計算邏輯（v2.12 由網頁 commuteDecide 一比一移植）。
 * 不依賴 Android Framework，JVM 單元測試可直接驗。
 * 所有時間以「香港時間當日 0:00 起嘅分鐘」計，同網頁一致。
 */
internal object CommuteLogic {
    data class Result(
        val state: String = "unset",
        val waitMin: Int? = null,
        val etaMin: Int? = null,
        val margin: Int? = null,
        val arriveMin: Int? = null,
        val firstEtaMin: Int? = null,
        val chosenEtaMin: Int? = null,
        val earlierEtaMin: Int? = null,
        val deadlineAbs: Int? = null,
        val deadlineMin: Int? = null,
        val offWorkAbs: Int? = null,
        val offWorkMin: Int? = null,
        val walkMin: Int? = null,
        val rideMin: Int? = null,
        val postWalkMin: Int? = null,
        val passed: Boolean = false,
        val etas: List<Int> = emptyList(),
        val reason: String = "unset",
        val retEtas: List<Int> = emptyList(),
        val retFirstAbs: Int? = null,
        val retWaitMin: Int? = null,
        val retEtaMin: Int? = null,
        val retWalkMin: Int? = null
    )

    private val DEADLINE_RE = Regex("^([01]\\d|2[0-3]):([0-5]\\d)$")

    /** "HH:MM" → 當日 0:00 起分鐘；格式唔啱回 null。 */
    fun deadlineMin(s: String): Int? {
        val m = DEADLINE_RE.matchEntire(s.trim()) ?: return null
        return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
    }

    /** 香港時區日曆日（yyyy-MM-dd），用嚟分開每日第一班返程車狀態。 */
    fun hkDateKey(nowMs: Long): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Hong_Kong"), Locale.US)
        cal.timeInMillis = nowMs
        return String.format(Locale.US, "%04d-%02d-%02d",
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
    }

    /** 分鐘 → "HH:MM"（跨日自動繞回 0–1439）。 */
    fun clock(min: Int): String {
        val v = ((min % 1440) + 1440) % 1440
        return String.format(Locale.US, "%02d:%02d", v / 60, v % 60)
    }

    /** 香港時區嘅 (wd：0=日…6=六, 當日 0:00 起分鐘)。 */
    fun hkNow(nowMs: Long): Pair<Int, Int> {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Hong_Kong"), Locale.US)
        cal.timeInMillis = nowMs
        val wd = cal.get(Calendar.DAY_OF_WEEK) - 1
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return wd to nowMin
    }

    /** 絕對到站時間（epoch 毫秒）→ 剩餘分鐘（同網頁 minsLeft：已過站超過 1 分鐘就丟棄、負數夾到 0）。 */
    fun etaMinutes(etasAt: List<Long>, nowMs: Long): List<Int> {
        val out = ArrayList<Int>()
        for (t in etasAt) {
            val m = Math.floorDiv(t - nowMs, 60_000L)
            if (m < -1L) continue
            out.add(if (m < 0L) 0 else m.toInt())
        }
        return out
    }

    /**
     * v2.12.40：小工具頂欄「實時／未能更新」要追蹤邊個 ETA 來源（同 bindCommute 實際顯示一致）。
     *  - morning：出門時段右欄顯示朝早 ETA（或 boarding 卡用同一份官方 ETA）
     *  - return：放工後「下班返程」右欄倒數（用返程 ETA）
     *  - retfailed：放工後返程 ETA 抓取失敗（唔可以扮「今日冇車」）
     *  - none：上班中／休息中／讀取下班班次等，右欄冇顯示任何 ETA，唔應該影響頂欄誠實狀態
     */
    const val ETA_NONE = "none"
    const val ETA_MORNING = "morning"
    const val ETA_RETURN = "return"
    const val ETA_RET_FAILED = "retfailed"

    fun etaSourceForState(state: String): String = when (state) {
        "off", "working", "rest", "retloading" -> ETA_NONE
        "return", "return_next" -> ETA_RETURN
        "retfailed" -> ETA_RET_FAILED
        else -> ETA_MORNING
    }

    /** v2.12.41：Worker 背景抓通勤 ETA 位元旗（同 decide() 同一套日子／跨午夜／放工規則）。 */
    const val NEED_OUTBOUND = 1
    const val NEED_RETURN = 2
    const val RETURN_WINDOW_MIN = 240

    /**
     * v2.12.64：而家係咪仍然喺「放工後抓返程 ETA」視窗內（放工起最多 4 小時）。
     * Worker 用嚟決定要唔要抓返程 ETA；小工具判斷狀態時亦要用同一條件，
     * 否則視窗收咗之後 retEta 永遠係 null，狀態機會一直卡住「讀取下班班次…」。
     * 日子／跨午夜規則同 commuteEtaNeeds()、decide() 完全一致。
     */
    fun returnWindowOpen(
        deadline: String,
        days: List<Int>,
        offWork: String,
        returnConfigured: Boolean,
        wd: Int,
        nowMin: Int
    ): Boolean {
        if (!returnConfigured) return false
        val dead0 = deadlineMin(deadline) ?: return false
        if (days.isEmpty() || (wd in 0..6 && days.indexOf(wd) == -1)) return false
        var deadlineAbs = dead0
        if (nowMin >= 12 * 60 && dead0 < 6 * 60) deadlineAbs += 1440
        val off0 = deadlineMin(offWork) ?: return false
        if (off0 <= dead0) return false
        var offAbs = off0
        if (offAbs <= deadlineAbs) offAbs += 1440
        return nowMin >= offAbs && nowMin < offAbs + RETURN_WINDOW_MIN
    }

    /**
     * 呢一刻 Worker 應該抓邊啲通勤 ETA：
     *  - 非通勤日（days 空或今日唔喺 days）→ 0（教練卡只顯示「今日唔係通勤日」，唔使抓 ETA）
     *  - 出門時段（未到 deadlineAbs）→ NEED_OUTBOUND（去程）
     *  - 放工後（offWork 有效、offWork > deadline 且 nowMin >= offAbs）→ NEED_RETURN（有設定返程先）
     *  - 上班中（deadlineAbs <= nowMin < offAbs）→ 0
     * 時間計算（包括 deadline 跨午夜、offWork 遲過 deadline 先觸發）同 decide() 完全一致。
     */
    fun commuteEtaNeeds(
        deadline: String,
        days: List<Int>,
        offWork: String,
        returnConfigured: Boolean,
        wd: Int,
        nowMin: Int
    ): Int {
        val dead0 = deadlineMin(deadline) ?: return 0
        if (days.isEmpty() || (wd in 0..6 && days.indexOf(wd) == -1)) return 0
        var deadlineAbs = dead0
        if (nowMin >= 12 * 60 && dead0 < 6 * 60) deadlineAbs += 1440
        var need = 0
        if (nowMin < deadlineAbs) need = need or NEED_OUTBOUND
        // 下班後只抓返程 ETA 最多 4 小時；過咗就當休息，避免成晚到午夜白耗電同 API 請求。
        if (returnWindowOpen(deadline, days, offWork, returnConfigured, wd, nowMin)) {
            need = need or NEED_RETURN
        }
        return need
    }

    /**
     * 同網頁 commuteDecide 完全同一套規則：
     *  用 walk+buffer 做「仲趕唔趕得切」；valid 要 now+eta+ride+postWalk <= deadline；
     *  catchable 要 eta >= walk+buffer；margin >= 2 先算「趕得上」，其中 margin-2 分鐘可以遲啲出門。
     */
    fun decide(
        deadline: String,
        days: List<Int>,
        bufferMin: Int,
        wd: Int,
        nowMin: Int,
        etasIn: List<Int>,
        walkMin: Int?,
        rideMin: Int?,
        postWalkMin: Int?,
        hasDest: Boolean,
        hasReturn: Boolean = false,
        offWork: String = "",
        retEtasIn: List<Int>? = null,
        retWalkMin: Int? = null,
        firstReturnAbs: Int? = null,
        retFailed: Boolean = false
    ): Result {
        val base = Result()
        val dead0 = deadlineMin(deadline) ?: return base
        var deadlineAbs = dead0
        if (nowMin >= 12 * 60 && dead0 < 6 * 60) deadlineAbs += 1440
        val passed = nowMin >= deadlineAbs
        val off0 = deadlineMin(offWork)
        var offAbs: Int? = null
        if (off0 != null && off0 > dead0) {
            var oa = off0
            if (oa <= deadlineAbs) oa += 1440
            offAbs = oa
        }
        val b0 = base.copy(deadlineAbs = deadlineAbs, deadlineMin = dead0, passed = passed,
            offWorkMin = off0, offWorkAbs = offAbs)
        if (days.isEmpty() || (wd in 0..6 && days.indexOf(wd) == -1)) {
            return b0.copy(state = "off", reason = "off")
        }
        /* v2.12.6：下班／放學後只顯示準時放工仍趕得上嘅第一班返程車；過後／冇車 → 休息中 */
        if (offAbs != null && nowMin >= offAbs) {
            if (!hasReturn) return b0.copy(state = "rest", reason = "ret_nocfg")
            val rw = if (retWalkMin != null && retWalkMin >= 0) retWalkMin else 0
            val readyAt = offAbs + rw
            val rawRet = retEtasIn?.filter { it >= 0 }?.sorted() ?: emptyList()
            val uniqRet = ArrayList<Int>()
            for (m in rawRet) if (uniqRet.isEmpty() || uniqRet[uniqRet.size - 1] != m) uniqRet.add(m)
            var rt = b0.copy(retWalkMin = rw)
            if (retEtasIn != null) rt = rt.copy(retEtas = uniqRet.take(6))
            var firstAbs: Int? = if (firstReturnAbs != null && firstReturnAbs >= readyAt) firstReturnAbs else null
            if (firstAbs == null) {
                /* v2.12.64：同 Worker 嘅 commuteEtaNeeds() 同一個「下班後 4 小時」抓取窗對齊。
                   過咗窗 Worker 唔會再抓返程 ETA；若之前因滅屏／清快取而冇返程快照，
                   唔可以再報 retloading／retfailed（畫面會永久卡喺「讀取下班班次…／稍後會自動再試」），
                   應如實當今日下班返程時段已過。 */
                val retWindowClosed = !returnWindowOpen(deadline, days, offWork, hasReturn, wd, nowMin)
                if (!retWindowClosed) {
                    /* v2.12.40：返程 ETA 抓取失敗 ≠ 今日冇可趕班次；未確認到第一班之前如實報失敗，唔好扮「休息中」 */
                    if (retFailed) return rt.copy(state = "retfailed", reason = "ret_failed")
                    if (retEtasIn == null) return rt.copy(state = "retloading", reason = "retloading")
                }
                if (!retFailed) {
                    for (m in uniqRet) {
                        val abs = nowMin + m
                        if (abs >= readyAt) { firstAbs = abs; break }
                    }
                }
                if (firstAbs == null) {
                    if (retWindowClosed) return rt.copy(state = "rest", reason = "ret_late")
                    return rt.copy(state = "rest", reason = if (nowMin > readyAt + 60) "ret_late" else "ret_none")
                }
                // 冷啟動／好遲先開 App：如果仲有實時返程班次，唔好因為未釘住「下班返程」就永遠扮休息中；
                // 改為如實顯示「下班下一班」，避免隱藏咗真係嚟緊嘅車。
                if (nowMin > readyAt + 60) {
                    val wait = maxOf(0, firstAbs - nowMin)
                    return rt.copy(state = "return_next", reason = "return_next",
                        retFirstAbs = firstAbs, retWaitMin = wait, retEtaMin = wait)
                }
            }
            if (nowMin > firstAbs) return rt.copy(state = "rest", reason = "ret_passed")
            val wait = maxOf(0, firstAbs - nowMin)
            return rt.copy(state = "return", reason = "return", retFirstAbs = firstAbs,
                retWaitMin = wait, retEtaMin = wait)
        }
        /* v2.12.6：到達返工／返學時間 → 上班中 */
        if (nowMin >= deadlineAbs) return b0.copy(state = "working", reason = "working")
        val sorted = etasIn.filter { it >= -1 }.map { if (it < 0) 0 else it }.sorted()
        val etas = ArrayList<Int>()
        for (m in sorted) if (etas.isEmpty() || etas[etas.size - 1] != m) etas.add(m)
        val capped = etas.take(6)
        if (etas.isEmpty()) return b0.copy(state = "noeta", etas = capped, reason = "noeta")
        val first = etas[0]
        val b1 = b0.copy(etas = capped, firstEtaMin = first, etaMin = first)
        val walk = if (walkMin == null || walkMin < 0) null else walkMin
        val b2 = b1.copy(walkMin = walk)
        if (walk == null) return b2.copy(state = "nowalk", reason = "nowalk")
        val buffer = maxOf(0, bufferMin)
        val need = walk + buffer
        val ride = if (rideMin == null || rideMin <= 0) null else rideMin
        val b3 = b2.copy(rideMin = ride)
        if (ride == null) {
            return b3.copy(state = "notime", margin = first - need, etaMin = first, reason = "notime")
        }
        var postWalk = 0
        if (hasDest) {
            val pw = if (postWalkMin == null || postWalkMin < 0) null else postWalkMin
            if (pw == null) {
                return b3.copy(state = "nodestwalk", margin = first - need, etaMin = first, reason = "nodestwalk")
            }
            postWalk = pw
        }
        val b4 = b3.copy(postWalkMin = if (hasDest) postWalk else null)
        val valid = etas.filter { nowMin + it + ride + postWalk <= deadlineAbs }
        if (valid.isEmpty()) {
            return b4.copy(state = "miss", margin = first - need, etaMin = first, reason = "arrive_late")
        }
        val catchable = valid.filter { it - need >= 0 }
        if (catchable.isEmpty()) {
            val v0 = valid[0]
            return b4.copy(
                state = "miss", margin = v0 - need, etaMin = v0,
                arriveMin = nowMin + v0 + ride + postWalk, reason = "too_soon"
            )
        }
        val chosen = catchable[0]
        val margin = chosen - need
        val earlier = valid.filter { it < chosen && it - need < 0 }
        val out = b4.copy(
            etaMin = chosen, chosenEtaMin = chosen, margin = margin,
            arriveMin = nowMin + chosen + ride + postWalk,
            earlierEtaMin = if (earlier.isNotEmpty()) earlier[0] else null
        )
        if (margin >= 2) {
            val wait = margin - 2
            if (wait >= 1) return out.copy(state = "wait", waitMin = wait, reason = "wait")
            return out.copy(state = "go", waitMin = 0, reason = "go")
        }
        return out.copy(state = "tight", waitMin = 0, reason = "tight")
    }
}