package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        firstReturnAbs: Int? = null
    ) = CommuteLogic.decide(deadline, days, bufferMin, wd, nowMin, etasIn, walkMin, rideMin,
        postWalkMin, hasDest, hasReturn, offWork, retEtasIn, retWalkMin, firstReturnAbs)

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

    @Test fun restOnColdStartLateProtectsFirstBus() {
        val r = decide(nowMin = 1200, offWork = "18:00", hasReturn = true,
            retEtasIn = listOf(5), retWalkMin = 4)
        assertEquals("rest", r.state)
        assertEquals("ret_late", r.reason)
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
}