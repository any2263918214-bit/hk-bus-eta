package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** v2.12 出門教練判斷：同網頁 commute_check.py 用同一批案例，確保兩邊同一套規則。 */
class CommuteLogicTest {
    private fun decide(
        deadline: String = "09:00",
        days: List<Int> = listOf(5),
        bufferMin: Int = 0,
        wd: Int = 5,
        nowMin: Int = 420,
        etasIn: List<Int> = listOf(10, 30),
        walkMin: Int? = 5,
        rideMin: Int? = 20,
        postWalkMin: Int? = null,
        hasDest: Boolean = false,
        hasReturn: Boolean = false,
        offWork: String = "",
        retEtasIn: List<Int>? = null,
        retWalkMin: Int? = null,
        firstReturnAbs: Int? = null,
        retFailed: Boolean = false
    ) = CommuteLogic.decide(deadline, days, bufferMin, wd, nowMin, etasIn, walkMin, rideMin,
        postWalkMin, hasDest, hasReturn, offWork, retEtasIn, retWalkMin, firstReturnAbs, retFailed)

    @Test fun deadlineParsing() {
        assertEquals(540, CommuteLogic.deadlineMin("09:00"))
        assertEquals(0, CommuteLogic.deadlineMin("00:00"))
        assertEquals(1439, CommuteLogic.deadlineMin("23:59"))
        assertNull(CommuteLogic.deadlineMin("24:00"))
        assertNull(CommuteLogic.deadlineMin("9:00"))
        assertNull(CommuteLogic.deadlineMin(""))
    }

    @Test fun clockWrapsAroundMidnight() {
        assertEquals("07:05", CommuteLogic.clock(425))
        assertEquals("00:10", CommuteLogic.clock(1450))
        assertEquals("23:59", CommuteLogic.clock(-1))
    }

    @Test fun hongKongNowAndWeekday() {
        val ms = ZonedDateTime.of(2026, 12, 18, 7, 2, 30, 0, ZoneId.of("Asia/Hong_Kong"))
            .toInstant().toEpochMilli()
        val (wd, nowMin) = CommuteLogic.hkNow(ms)
        assertEquals(5, wd)          // 2026-12-18 = Friday; 0 = Sunday
        assertEquals(422, nowMin)    // 07:02
        val midnight = ZonedDateTime.of(2026, 12, 20, 0, 0, 5, 0, ZoneId.of("Asia/Hong_Kong"))
            .toInstant().toEpochMilli()
        assertEquals(0 to 0, CommuteLogic.hkNow(midnight))   // Sunday 00:00
    }

    @Test fun etaMinutesMatchesWebMinsLeft() {
        val now = 1_800_000_000_000L
        val list = listOf(
            now + 10 * 60_000L + 30_000L,   // floor → 10
            now + 10_000L,                  // floor → 0
            now - 30_000L,                  // 已過少於 1 分鐘 → 0
            now - 61_000L                   // 過站超過 1 分鐘 → 丟棄
        )
        assertEquals(listOf(10, 0, 0), CommuteLogic.etaMinutes(list, now))
    }

    @Test fun goWhenJustEnoughMargin() {
        val r = decide(etasIn = listOf(7))   // 7 - 5 = 2 → 而家走
        assertEquals("go", r.state)
        assertEquals(0, r.waitMin)
        assertEquals(2, r.margin)
        assertEquals(7, r.chosenEtaMin)
        assertEquals(420 + 7 + 20, r.arriveMin)
    }

    @Test fun waitCountsMinutesToLeave() {
        val r = decide(etasIn = listOf(10))  // 10 - 5 = 5 → 等 3 分鐘
        assertEquals("wait", r.state)
        assertEquals(3, r.waitMin)
        assertEquals(5, r.margin)
        assertEquals(10, r.firstEtaMin)
    }

    @Test fun tightWhenMarginBetweenZeroAndTwo() {
        val r = decide(etasIn = listOf(6))   // 6 - 5 = 1
        assertEquals("tight", r.state)
        assertEquals(0, r.waitMin)
        assertEquals(1, r.margin)
    }

    @Test fun bufferTightensDecision() {
        val r = decide(bufferMin = 4, etasIn = listOf(10))  // need 9 → margin 1
        assertEquals("tight", r.state)
    }

    @Test fun tooSoonWhenBusArrivesBeforeWeCanWalkThere() {
        val r = decide(etasIn = listOf(3))   // 3 < 5 → 趕唔切
        assertEquals("miss", r.state)
        assertEquals("too_soon", r.reason)
        assertEquals(3, r.etaMin)
    }

    @Test fun arriveLateWhenEvenFirstBusMissesDeadline() {
        val r = decide(etasIn = listOf(110)) // 420 + 110 + 20 = 550 > 540
        assertEquals("miss", r.state)
        assertEquals("arrive_late", r.reason)
        assertEquals(110, r.firstEtaMin)
    }

    @Test fun workingAtAndAfterDeadline() {
        val at = decide(nowMin = 540)
        assertEquals("working", at.state)
        assertEquals("working", at.reason)
        val mid = decide(nowMin = 600)
        assertEquals("working", mid.state)
        assertEquals(540, mid.deadlineAbs)
    }

    @Test fun returnLoadingUntilEtaFetched() {
        val r = decide(nowMin = 1080, offWork = "18:00", hasReturn = true,
            retEtasIn = null, retWalkMin = 4)
        assertEquals("retloading", r.state)
        assertEquals("retloading", r.reason)
    }

    @Test fun returnWindowClosedDoesNotStayLoading() {
        // v2.12.64：22:00（下班後 4 小時）Worker 已唔再抓返程 ETA；冇快照時要收成「已過今日下班趕車時間」，
        // 唔可以永久卡喺「讀取下班班次…」。
        val beforeCutoff = decide(nowMin = 21 * 60 + 59, offWork = "18:00", hasReturn = true,
            retEtasIn = null, retWalkMin = 4)
        assertEquals("retloading", beforeCutoff.state)
        val atCutoff = decide(nowMin = 22 * 60, offWork = "18:00", hasReturn = true,
            retEtasIn = null, retWalkMin = 4)
        assertEquals("rest", atCutoff.state)
        assertEquals("ret_late", atCutoff.reason)
        val afterCutoff = decide(nowMin = 22 * 60 + 12, offWork = "18:00", hasReturn = true,
            retEtasIn = null, retWalkMin = 4)
        assertEquals("rest", afterCutoff.state)
        assertEquals("ret_late", afterCutoff.reason)
    }

    @Test fun returnWindowClosedDoesNotPromiseAutoRetry() {
        // 過窗後 Worker 已經唔會再試，唔可以繼續顯示「返程未能更新，稍後會自動再試」。
        val failedBefore = decide(nowMin = 21 * 60 + 59, offWork = "18:00", hasReturn = true,
            retEtasIn = emptyList(), retWalkMin = 4, retFailed = true)
        assertEquals("retfailed", failedBefore.state)
        val failedAfter = decide(nowMin = 22 * 60 + 12, offWork = "18:00", hasReturn = true,
            retEtasIn = emptyList(), retWalkMin = 4, retFailed = true)
        assertEquals("rest", failedAfter.state)
        assertEquals("ret_late", failedAfter.reason)
    }

    @Test fun returnWindowOpenMatchesWorkerCutoff() {
        val days = listOf(5)
        assertTrue(CommuteLogic.returnWindowOpen("09:00", days, "18:00", true, 5, 18 * 60))
        assertTrue(CommuteLogic.returnWindowOpen("09:00", days, "18:00", true, 5, 21 * 60 + 59))
        assertFalse(CommuteLogic.returnWindowOpen("09:00", days, "18:00", true, 5, 22 * 60))
        assertFalse(CommuteLogic.returnWindowOpen("09:00", days, "18:00", false, 5, 19 * 60))
        assertFalse(CommuteLogic.returnWindowOpen("09:00", days, "18:00", true, 6, 19 * 60))
        assertFalse(CommuteLogic.returnWindowOpen("09:00", days, "08:00", true, 5, 19 * 60))
    }

    @Test fun returnWindowClosedStillShowsKnownUpcomingBus() {
        // 窗關之前抓到、而家仲未到嘅班次照樣顯示，唔會因為過窗而無中生有變成休息。
        val r = decide(nowMin = 22 * 60 + 5, offWork = "18:00", hasReturn = true,
            retEtasIn = listOf(10), retWalkMin = 4)
        assertEquals("return_next", r.state)
        assertEquals(10, r.retWaitMin)
        val pinned = decide(nowMin = 22 * 60 + 5, offWork = "18:00", hasReturn = true,
            retEtasIn = null, retWalkMin = 4, firstReturnAbs = 22 * 60 + 15)
        assertEquals("return", pinned.state)
        assertEquals(10, pinned.retWaitMin)
        val passed = decide(nowMin = 22 * 60 + 20, offWork = "18:00", hasReturn = true,
            retEtasIn = null, retWalkMin = 4, firstReturnAbs = 22 * 60 + 15)
        assertEquals("rest", passed.state)
        assertEquals("ret_passed", passed.reason)
    }

    @Test fun returnFirstBusCountsWalkFromOffWork() {
        val r = decide(nowMin = 1080, offWork = "18:00", hasReturn = true,
            retEtasIn = listOf(10, 30), retWalkMin = 4)
        assertEquals("return", r.state)
        assertEquals(1090, r.retFirstAbs)
        assertEquals(10, r.retWaitMin)
        assertEquals(10, r.retEtaMin)
    }

    @Test fun returnSkipsBusLeavingBeforeWalkDone() {
        val r = decide(nowMin = 1080, offWork = "18:00", hasReturn = true,
            retEtasIn = listOf(2, 10), retWalkMin = 4)
        assertEquals("return", r.state)
        assertEquals(1090, r.retFirstAbs)
    }

    @Test fun returnSameMinuteIsReady() {
        val r = decide(nowMin = 1090, offWork = "18:00", hasReturn = true,
            retEtasIn = listOf(10, 30), retWalkMin = 4, firstReturnAbs = 1090)
        assertEquals("return", r.state)
        assertEquals(0, r.retWaitMin)
    }

    @Test fun restAfterFirstReturnBusPassed() {
        val r = decide(nowMin = 1091, offWork = "18:00", hasReturn = true,
            retEtasIn = listOf(10, 30), retWalkMin = 4, firstReturnAbs = 1090)
        assertEquals("rest", r.state)
        assertEquals("ret_passed", r.reason)
    }

    @Test fun restWhenNoReturnBuses() {
        val r = decide(nowMin = 1085, offWork = "18:00", hasReturn = true,
            retEtasIn = emptyList(), retWalkMin = 4)
        assertEquals("rest", r.state)
        assertEquals("ret_none", r.reason)
    }

    @Test fun coldStartLateShowsNextReturnBusInsteadOfHidingIt() {
        val r = decide(nowMin = 1200, offWork = "18:00", hasReturn = true,
            retEtasIn = listOf(5), retWalkMin = 4)
        assertEquals("return_next", r.state)
        assertEquals(5, r.retWaitMin)
        assertEquals(1205, r.retFirstAbs)
        // 完全冇班次時仍然如實休息（唔會無中生有）
        val none = decide(nowMin = 1200, offWork = "18:00", hasReturn = true,
            retEtasIn = emptyList(), retWalkMin = 4)
        assertEquals("rest", none.state)
        assertEquals("ret_late", none.reason)
    }

    @Test fun restWithoutReturnConfig() {
        val r = decide(nowMin = 1080, offWork = "18:00", hasReturn = false,
            retEtasIn = null, retWalkMin = 0)
        assertEquals("rest", r.state)
        assertEquals("ret_nocfg", r.reason)
    }

    @Test fun invalidOffWorkEarlierThanDeadlineIgnored() {
        val r = decide(nowMin = 540, offWork = "08:00", hasReturn = true,
            retEtasIn = emptyList(), retWalkMin = 0)
        assertEquals("working", r.state)
        assertNull(r.offWorkAbs)
    }

    @Test fun hkDateKeyUsesHongKongCalendarDay() {
        val ms = ZonedDateTime.of(2026, 12, 18, 23, 5, 0, 0, ZoneId.of("Asia/Hong_Kong"))
            .toInstant().toEpochMilli()
        assertEquals("2026-12-18", CommuteLogic.hkDateKey(ms))
    }

    @Test fun offOnNonCommuteDay() {
        val r = decide(wd = 6)
        assertEquals("off", r.state)
        assertEquals("off", r.reason)
    }

    @Test fun noEtaAndMissingInputsStayHonest() {
        assertEquals("noeta", decide(etasIn = emptyList()).state)
        assertEquals("nowalk", decide(walkMin = null).state)
        assertEquals("notime", decide(rideMin = null).state)
        assertEquals("nodestwalk", decide(hasDest = true, postWalkMin = null).state)
        assertEquals("unset", decide(deadline = "bad").state)
    }

    @Test fun earlierBusThatCannotBeCaughtIsReported() {
        val r = decide(etasIn = listOf(3, 10))   // 3 太趕、10 先啱
        assertEquals("wait", r.state)
        assertEquals(3, r.waitMin)
        assertEquals(10, r.chosenEtaMin)
        assertEquals(3, r.earlierEtaMin)
    }

    @Test fun destinationPostWalkCountsTowardsDeadline() {
        val r = decide(etasIn = listOf(10), postWalkMin = 4, hasDest = true)
        assertEquals("wait", r.state)
        assertEquals(4, r.postWalkMin)
        assertEquals(420 + 10 + 20 + 4, r.arriveMin)
        // 落車後行 40 分鐘：420+10+20+40 = 490 仲趕得切；加 90 分鐘就遲
        assertEquals("arrive_late", decide(etasIn = listOf(10), postWalkMin = 100, hasDest = true).reason)
    }

    @Test fun deadlineAfterMidnightCountsNextDay() {
        // 23:30 設「00:10」截止 → deadlineAbs = 1450；10 分鐘後到站、行 5、車 20 → 1445 到，等 3 分鐘
        val r = decide(deadline = "00:10", nowMin = 1410, etasIn = listOf(10))
        assertEquals("wait", r.state)
        assertEquals(1450, r.deadlineAbs)
        assertEquals(3, r.waitMin)
    }

    @Test fun duplicateEtasAreDedupedAndClamped() {
        val r = decide(etasIn = listOf(-1, 10, 10, 12))
        assertEquals("wait", r.state)
        assertEquals(listOf(0, 10, 12), r.etas)
        assertEquals(10, r.chosenEtaMin)
    }

    @Test fun etaSourceForStateMapsClockReturnAndFailure() {
        // v2.12.40：頂欄「實時／未能更新」追蹤邊個 ETA 來源，要同實際顯示一致
        assertEquals(CommuteLogic.ETA_MORNING, CommuteLogic.etaSourceForState("go"))
        assertEquals(CommuteLogic.ETA_MORNING, CommuteLogic.etaSourceForState("wait"))
        assertEquals(CommuteLogic.ETA_MORNING, CommuteLogic.etaSourceForState("tight"))
        assertEquals(CommuteLogic.ETA_MORNING, CommuteLogic.etaSourceForState("miss"))
        assertEquals(CommuteLogic.ETA_NONE, CommuteLogic.etaSourceForState("off"))
        assertEquals(CommuteLogic.ETA_MORNING, CommuteLogic.etaSourceForState("noeta"))
        assertEquals(CommuteLogic.ETA_MORNING, CommuteLogic.etaSourceForState("unset"))
        assertEquals(CommuteLogic.ETA_NONE, CommuteLogic.etaSourceForState("working"))
        assertEquals(CommuteLogic.ETA_NONE, CommuteLogic.etaSourceForState("rest"))
        assertEquals(CommuteLogic.ETA_NONE, CommuteLogic.etaSourceForState("retloading"))
        assertEquals(CommuteLogic.ETA_RETURN, CommuteLogic.etaSourceForState("return"))
        assertEquals(CommuteLogic.ETA_RETURN, CommuteLogic.etaSourceForState("return_next"))
        assertEquals(CommuteLogic.ETA_MORNING, CommuteLogic.etaSourceForState("expired"))
        assertEquals(CommuteLogic.ETA_RET_FAILED, CommuteLogic.etaSourceForState("retfailed"))
    }

    @Test fun commuteEtaNeedsGatesByCommuteDayAndWindow() {
        // v2.12.41（P2-1）：Worker 按通勤日／時段門控抓 ETA，同 decide() 同一套規則
        val days = listOf(5)
        // 出門時段（未到 deadline）：只抓去程
        assertEquals(CommuteLogic.NEED_OUTBOUND, CommuteLogic.commuteEtaNeeds("09:00", days, "18:00", true, 5, 7 * 60))
        assertEquals(CommuteLogic.NEED_OUTBOUND, CommuteLogic.commuteEtaNeeds("09:00", days, "18:00", true, 5, 8 * 60 + 59))
        // 上班中（deadline <= now < offWork）：兩樣都唔抓
        assertEquals(0, CommuteLogic.commuteEtaNeeds("09:00", days, "18:00", true, 5, 9 * 60))
        assertEquals(0, CommuteLogic.commuteEtaNeeds("09:00", days, "18:00", true, 5, 12 * 60))
        assertEquals(0, CommuteLogic.commuteEtaNeeds("09:00", days, "18:00", true, 5, 17 * 60 + 59))
        // 放工後：只抓返程；冇設定返程就 0
        assertEquals(CommuteLogic.NEED_RETURN, CommuteLogic.commuteEtaNeeds("09:00", days, "18:00", true, 5, 18 * 60))
        // v2.12.48：下班後只抓返程 4 小時（18:00→22:00），過咗就休息，唔再成晚抓 ETA
        assertEquals(0, CommuteLogic.commuteEtaNeeds("09:00", days, "18:00", true, 5, 22 * 60))
        assertEquals(CommuteLogic.NEED_RETURN, CommuteLogic.commuteEtaNeeds("09:00", days, "18:00", true, 5, 21 * 60 + 59))
        assertEquals(0, CommuteLogic.commuteEtaNeeds("09:00", days, "18:00", true, 5, 23 * 60 + 59))
        assertEquals(0, CommuteLogic.commuteEtaNeeds("09:00", days, "18:00", false, 5, 18 * 60))
        // 非通勤日／days 空：整日 0
        assertEquals(0, CommuteLogic.commuteEtaNeeds("09:00", days, "18:00", true, 6, 7 * 60))
        assertEquals(0, CommuteLogic.commuteEtaNeeds("09:00", emptyList(), "18:00", true, 5, 7 * 60))
        // deadline 無效：0
        assertEquals(0, CommuteLogic.commuteEtaNeeds("", days, "18:00", true, 5, 7 * 60))
        // offWork 唔大過 deadline 會被 ignore（同 decide 一樣）
        assertEquals(CommuteLogic.NEED_OUTBOUND, CommuteLogic.commuteEtaNeeds("09:00", days, "08:00", true, 5, 8 * 60 + 30))
        assertEquals(0, CommuteLogic.commuteEtaNeeds("09:00", days, "08:00", true, 5, 9 * 60 + 30))
        // 跨午夜 deadline：00:30 喺 23:00 當翌日 00:30（出門時段）；00:40 已過 deadline
        val twoDays = listOf(5, 6)
        assertEquals(CommuteLogic.NEED_OUTBOUND, CommuteLogic.commuteEtaNeeds("00:30", twoDays, "", true, 5, 23 * 60))
        assertEquals(0, CommuteLogic.commuteEtaNeeds("00:30", twoDays, "", true, 6, 40))
        // 跨午夜 deadline + 放工：放工 18:00 喺翌日先觸發
        assertEquals(CommuteLogic.NEED_OUTBOUND, CommuteLogic.commuteEtaNeeds("00:30", twoDays, "18:00", true, 5, 23 * 60))
        assertEquals(CommuteLogic.NEED_OUTBOUND, CommuteLogic.commuteEtaNeeds("00:30", twoDays, "18:00", true, 6, 10))
        assertEquals(0, CommuteLogic.commuteEtaNeeds("00:30", twoDays, "18:00", true, 6, 40))
        // 00:30 屬翌日凌晨：黃昏 18:05 其實仲係「出門時段」（趕翌日 00:30），唔係返程時段
        assertEquals(CommuteLogic.NEED_OUTBOUND, CommuteLogic.commuteEtaNeeds("00:30", twoDays, "18:00", true, 6, 18 * 60 + 5))
        // v2.12.48：中午 12 點後凌晨 deadline 就當翌日，消除 17:59–18:00 一分鐘誤判「上班中」窗口
        assertEquals(CommuteLogic.NEED_OUTBOUND, CommuteLogic.commuteEtaNeeds("00:30", twoDays, "18:00", true, 6, 17 * 60 + 59))
        assertEquals(CommuteLogic.NEED_OUTBOUND, CommuteLogic.commuteEtaNeeds("00:30", twoDays, "18:00", true, 6, 12 * 60))
    }

    @Test fun retFailedReportsFailureInsteadOfRest() {
        // 放工後返程 ETA 抓取失敗，未確認到第一班之前唔可以扮「休息中／冇班次」
        val base = decide(
            deadline = "09:00", days = listOf(5), wd = 5, nowMin = 18 * 60 + 1,
            hasReturn = true, offWork = "18:00", retEtasIn = emptyList(),
            retWalkMin = 0, retFailed = true
        )
        assertEquals("retfailed", base.state)
        assertEquals("ret_failed", base.reason)
        // 對照：同一情況但官方成功而真係冇班次，先係休息中
        val none = decide(
            deadline = "09:00", days = listOf(5), wd = 5, nowMin = 18 * 60 + 1,
            hasReturn = true, offWork = "18:00", retEtasIn = emptyList(), retWalkMin = 0
        )
        assertEquals("rest", none.state)
        assertEquals("ret_none", none.reason)
        // 過咗 readyAt+60 分鐘：以前會變 ret_late（都係休息中），失敗時照報 retfailed
        val lateFailed = decide(
            deadline = "09:00", days = listOf(5), wd = 5, nowMin = 18 * 60 + 61,
            hasReturn = true, offWork = "18:00", retEtasIn = emptyList(),
            retWalkMin = 0, retFailed = true
        )
        assertEquals("retfailed", lateFailed.state)
        // 已經釘住咗第一班（之前成功抓到）就照用，唔會被今次失敗蓋過
        val pinned = decide(
            deadline = "09:00", days = listOf(5), wd = 5, nowMin = 18 * 60 + 1,
            hasReturn = true, offWork = "18:00", retEtasIn = emptyList(),
            retWalkMin = 0, firstReturnAbs = 18 * 60 + 10, retFailed = true
        )
        assertEquals("return", pinned.state)
        assertEquals(9, pinned.retWaitMin)
        // 未設定返程 / 上班中唔受 retFailed 影響
        val nocfg = decide(
            deadline = "09:00", days = listOf(5), wd = 5, nowMin = 18 * 60 + 1,
            hasReturn = false, offWork = "18:00", retFailed = true
        )
        assertEquals("rest", nocfg.state)
        assertEquals("ret_nocfg", nocfg.reason)
        val working = decide(
            deadline = "09:00", days = listOf(5), wd = 5, nowMin = 9 * 60 + 30,
            hasReturn = true, offWork = "18:00", retEtasIn = emptyList(), retFailed = true
        )
        assertEquals("working", working.state)
    }
}