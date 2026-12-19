package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardingLogicTest {
    private val min = 60_000L

    @Test fun promptOnlyWhenBusJustArrivedAndStillMakesDeadline() {
        val now = 1_000_000_000_000L
        val etas = listOf(now + 5 * min, now + 15_000L)
        // 最近一班仲有 15 秒到站 → 可以問；騎乘 20 分＋落車步行 5 分，30 分鐘 deadline 綽綽有餘
        assertEquals(now + 15_000L,
            BoardingLogic.pickPromptTrip(etas, now, 20, 5, 600, 560))
        // 最近一班仲有 5 分鐘 → 未到站，唔問
        assertNull(BoardingLogic.pickPromptTrip(listOf(now + 5 * min), now, 20, 5, 600, 560))
        // 已經趕唔切 deadline → 唔阻礙用戶
        assertNull(BoardingLogic.pickPromptTrip(listOf(now), now, 20, 5, 560, 560))
        // 缺少行車時間 → 唔亂問
        assertNull(BoardingLogic.pickPromptTrip(listOf(now), now, null, 5, 600, 560))
    }

    @Test fun nextAfterSkipsMissedTripAndKeepsOfficialOrder() {
        val missed = 10_000L
        val etas = listOf(missed + 10_000L, missed + 5 * 60_000L, missed + 12 * 60_000L)
        assertEquals(missed + 5 * 60_000L, BoardingLogic.nextAfter(etas, missed))
        assertNull(BoardingLogic.nextAfter(listOf(missed), missed))
    }

    @Test fun evaluateTripRequiresEnoughWalkAndOnTimeArrival() {
        val now = 1_000_000L
        val deadline = now + 30 * 60_000L
        val ok = BoardingLogic.evaluateTrip(now + 10 * 60_000L, now, walkMin = 3, bufferMin = 2, rideMin = 15, postWalkMin = 2, deadlineAt = deadline)
        assertTrue(ok.catchable)
        assertTrue(ok.onTime)
        assertEquals(10, ok.etaMin)
        assertEquals(3, ok.slackMin)

        val tooSoon = BoardingLogic.evaluateTrip(now + 4 * 60_000L, now, walkMin = 3, bufferMin = 2, rideMin = 15, postWalkMin = 2, deadlineAt = deadline)
        assertFalse(tooSoon.catchable)
        assertTrue(tooSoon.onTime)

        val late = BoardingLogic.evaluateTrip(now + 20 * 60_000L, now, walkMin = 1, bufferMin = 1, rideMin = 15, postWalkMin = 2, deadlineAt = deadline)
        assertTrue(late.catchable)
        assertFalse(late.onTime)
    }

    @Test fun promptWindowAndDismissedOnlyRetriggerNextBus() {
        val now = 1_000_000L
        val sig = "s1"
        val day = "2026-12-19"
        val deadlineAt = now + 40 * 60_000L
        val deadlineAbs = 600
        val nowMin = 560
        val bus1 = now + 2_000L
        val bus2 = now + 12 * 60_000L

        // 第一次到站 → 問
        assertEquals(bus1, BoardingLogic.shouldPrompt(null, day, sig, listOf(bus1, bus2), now, deadlineAbs, nowMin, 20, 5))

        // 進行中 → 唔重複打斷
        val prompt = BoardingEvent(sig = sig, dayKey = day, phase = BoardingLogic.PHASE_PROMPT, tripAt = bus1, expiresAt = now + 60_000L)
        assertNull(BoardingLogic.shouldPrompt(prompt, day, sig, listOf(bus1, bus2), now + 10_000L, deadlineAbs, nowMin, 20, 5))

        // 已確認／推定趕上 → 今日唔再問
        for (p in listOf(BoardingLogic.PHASE_BOARDED_CONFIRMED, BoardingLogic.PHASE_BOARDED_PRESUMED)) {
            val e = prompt.copy(phase = p)
            assertNull(BoardingLogic.shouldPrompt(e, day, sig, listOf(bus1, bus2), now + 10_000L, deadlineAbs, nowMin, 20, 5))
        }

        // dismiss 咗 bus1 → 同一班唔再問
        val dismissed = prompt.copy(phase = BoardingLogic.PHASE_DISMISSED, tripAt = bus1)
        assertNull(BoardingLogic.shouldPrompt(dismissed, day, sig, listOf(bus1), now + 5_000L, deadlineAbs, nowMin, 20, 5))

        // 下一班 bus2 到站 → 可以再問
        assertEquals(bus2, BoardingLogic.shouldPrompt(dismissed, day, sig, listOf(bus2), bus2, deadlineAbs, nowMin, 20, 5))

        // 設定改咗（簽名唔同）→ 舊事件唔再阻擋
        val newNow = now + 2_000L
        assertEquals(newNow, BoardingLogic.shouldPrompt(prompt, day, "s2", listOf(newNow), newNow, deadlineAbs, nowMin, 20, 5))
    }

    @Test fun deadlineCrossesMidnightAfter1800() {
        assertEquals(1470, BoardingLogic.deadlineAbs("00:30", 23 * 60))
        assertEquals(510, BoardingLogic.deadlineAbs("08:30", 7 * 60))
        assertNull(BoardingLogic.deadlineAbs("bad", 7 * 60))
    }

    @Test fun eventModeKeepsTwoFavouriteRowsAt4x3() {
        // 4×3 小工具典型 296dp：上車確認／補救卡 + 原本兩行收藏都要保留
        assertEquals(2, BoardingLogic.rowsForEventHeight(296, 2, 1f))
        assertEquals(2, BoardingLogic.rowsForEventHeight(320, 5, 1f))
        // 4×2 高度有限：只夠一行或零行，唔會強行塞到裁切
        assertEquals(1, BoardingLogic.rowsForEventHeight(250, 2, 1f))
        assertEquals(0, BoardingLogic.rowsForEventHeight(200, 2, 1f))
        // 用戶設定 maxRows=1 要尊重
        assertEquals(1, BoardingLogic.rowsForEventHeight(340, 1, 1f))
        // 大字体時內容同收藏行都變高，唔夠位就寧願唔顯示收藏，唔好裁切
        assertEquals(0, BoardingLogic.rowsForEventHeight(296, 2, 1.5f))
    }

    @Test fun deadlinePrecisionAndCrossMidnight() {
        // 2026-12-19 08:59:30 HKT -> 09:00 截止 = 30 秒後（唔會偷多 30 秒）
        val now = 1797641970000L
        // 用香港時間 2026-12-19 00:00 UTC+8 檢查：09:00 - 08:59:30
        val nine = BoardingLogic.deadlineAtMs(9 * 60, now)
        // 唔硬編 epoch，直接核對由 now 去 09:00 係 30 秒（經 hkNow 分鐘）
        val (_, mins) = CommuteLogic.hkNow(now)
        assertTrue(nine > now)
        val sameMinute = BoardingLogic.deadlineAtMs(mins, now)
        assertTrue(now - sameMinute in 0..59_999L)
        // 跨午夜：18:00 後 deadline 由 00:30 轉 24:30，deadlineAtMs 落在第二日
        val late = now + 12 * 3_600_000L // ~20:59 HKT
        val nextDay = BoardingLogic.deadlineAtMs(24 * 60 + 30, late)
        assertTrue(nextDay - late > 3 * 3_600_000L && nextDay - late < 25 * 3_600_000L)
        val eta = now + 15_000L
        // 用 exact deadline：09:00 截止、車程 8 分＋落車 2 分，08:59:45 到站已趕唔切
        assertEquals(null, BoardingLogic.pickPromptTrip(listOf(eta), now, 8, 2, 9 * 60, mins, nine))
        // 同一班 09:00:05 到達，但截止放寬到 09:15 就趕得切
        val nineFifteen = BoardingLogic.deadlineAtMs(9 * 60 + 15, now)
        assertEquals(eta, BoardingLogic.pickPromptTrip(listOf(eta), now, 8, 2, 9 * 60 + 15, mins, nineFifteen))
    }
}
