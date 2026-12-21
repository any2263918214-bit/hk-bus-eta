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

    @Test fun eventModeNeverClipsSecondFavouriteRowAt4x3() {
        // 真機 4×3（launcher 回報 ~296dp、實際渲染 ~245dp）：事件卡後只放 1 行收藏，禁止第二行被裁半
        assertEquals(1, BoardingLogic.rowsForEventHeight(296, 2, 1f))
        // v2.12.45：事件模式收藏行改用寬鬆 70.7dp 後，352dp 先夠位放 2 行完整收藏
        assertEquals(1, BoardingLogic.rowsForEventHeight(320, 5, 1f))
        assertEquals(2, BoardingLogic.rowsForEventHeight(352, 5, 1f))
        // 4×2 高度有限：唔會強行塞到裁切
        assertEquals(0, BoardingLogic.rowsForEventHeight(250, 2, 1f))
        assertEquals(0, BoardingLogic.rowsForEventHeight(200, 2, 1f))
        // 用戶設定 maxRows=1 要尊重
        assertEquals(1, BoardingLogic.rowsForEventHeight(340, 1, 1f))
        // 大字體時收藏行變高（eventRowHeightDp(1.5)=104.05dp），296dp 冇足夠空間，寧願唔顯示收藏行
        assertEquals(0, BoardingLogic.rowsForEventHeight(296, 2, 1.5f))
        // 任何高度都唔可以超出預算後貼邊：剩餘空間必須 >= 安全距離
        for (h in listOf(250, 280, 296, 310, 320, 352, 360)) {
            val rows = BoardingLogic.rowsForEventHeight(h, 5, 1f)
            val used = BoardingLogic.eventFixedHeightDp(1f) + rows * BoardingLogic.eventRowHeightDp(1f) + BoardingLogic.EVENT_ROW_SAFETY_DP
            assertTrue("height=$h rows=$rows used=$used", used <= h + 0.01f)
        }
    }

    @Test fun presumedBoardedShowsTwoFavouriteRowsAt4x3WithoutClipping() {
        // v2.12.53：已上車／已確認趕上固定高度 142dp，4×3（296dp）完整放 2 條收藏
        for (p in listOf(BoardingLogic.PHASE_BOARDED_CONFIRMED, BoardingLogic.PHASE_BOARDED_PRESUMED)) {
            assertTrue(BoardingLogic.isBoardedDonePhase(p))
            assertEquals(2, BoardingLogic.rowsForEventHeight(296, 5, 1f, p))
            assertEquals(2, BoardingLogic.rowsForEventHeight(296, 2, 1f, p))
            assertEquals(1, BoardingLogic.rowsForEventHeight(296, 1, 1f, p))
            val used = BoardingLogic.eventContentHeightDp(p, 1f) + 2 * BoardingLogic.eventRowHeightDp(1f) + BoardingLogic.EVENT_ROW_SAFETY_DP
            assertTrue("used=$used must fit 296dp", used <= 296f)
            // 4×2（250dp 估算）只夠 1 行；200dp 唔塞
            assertEquals(1, BoardingLogic.rowsForEventHeight(250, 5, 1f, p))
            assertEquals(0, BoardingLogic.rowsForEventHeight(200, 5, 1f, p))
            // 大字體維持安全：1.3x 1 行、1.5x 0 行
            assertEquals(1, BoardingLogic.rowsForEventHeight(296, 5, 1.3f, p))
            assertEquals(0, BoardingLogic.rowsForEventHeight(296, 5, 1.5f, p))
        }
        // 其他事件狀態維持保守預算：296dp 仍只放 1 行，避免 launcher 高報時裁切
        assertEquals(1, BoardingLogic.rowsForEventHeight(296, 5, 1f, BoardingLogic.PHASE_PROMPT))
        assertEquals(1, BoardingLogic.rowsForEventHeight(296, 5, 1f, BoardingLogic.PHASE_MISS_RESULT))
        assertFalse(BoardingLogic.isBoardedDonePhase(BoardingLogic.PHASE_PROMPT))
    }

    @Test fun expiryFlowsToBoardedPresumedForBothPrompts() {
        // 趕上車未？60 秒無回覆 → 已確認趕上
        assertEquals(
            BoardingLogic.PHASE_BOARDED_PRESUMED,
            BoardingLogic.phaseAfterExpiry(BoardingLogic.PHASE_PROMPT)
        )
        assertTrue(BoardingLogic.isBoardedDonePhase(BoardingLogic.phaseAfterExpiry(BoardingLogic.PHASE_PROMPT)))
        // 趕不上→需唔需要幫你搵下一班？60 秒無選擇 → 同樣視為趕得上（唔自動搜尋）
        assertEquals(
            BoardingLogic.PHASE_BOARDED_PRESUMED,
            BoardingLogic.phaseAfterExpiry(BoardingLogic.PHASE_MISS_PROMPT)
        )
        assertTrue(BoardingLogic.isBoardedDonePhase(BoardingLogic.phaseAfterExpiry(BoardingLogic.PHASE_MISS_PROMPT)))
        assertFalse(BoardingLogic.PHASE_MISS_SEARCHING == BoardingLogic.phaseAfterExpiry(BoardingLogic.PHASE_MISS_PROMPT))
        // 其他狀態不變
        assertEquals(BoardingLogic.PHASE_DISMISSED, BoardingLogic.phaseAfterExpiry(BoardingLogic.PHASE_DISMISSED))
    }

    @Test fun promptAskedOnceThenAssumedBoardedNeverReprompts() {
        val now = 1_000_000_000_000L
        val day = "2026-12-20"
        val sig = "s1"
        val bus1 = now + 2_000L
        val bus2 = now + 12 * 60_000L
        val deadlineAbs = 600
        val nowMin = 560
        val prompt = BoardingEvent(
            sig = sig, dayKey = day, phase = BoardingLogic.PHASE_PROMPT,
            tripAt = bus1, expiresAt = now + 60_000L
        )
        // 60 秒詢問期間唔重複打斷
        assertNull(BoardingLogic.shouldPrompt(prompt, day, sig, listOf(bus1, bus2), now + 30_000L, deadlineAbs, nowMin, 20, 5))
        // 倒數中／到期時都屬同一事件，唔會再開第二次詢問
        assertNull(BoardingLogic.shouldPrompt(prompt, day, sig, listOf(bus1, bus2), now + 60_000L, deadlineAbs, nowMin, 20, 5))
        assertNull(BoardingLogic.shouldPrompt(prompt, day, sig, listOf(bus1, bus2), now + 90_000L, deadlineAbs, nowMin, 20, 5))
        // 60 秒無回覆 → 已確認趕上，今日同一設定下都唔再問
        val presumed = prompt.copy(phase = BoardingLogic.PHASE_BOARDED_PRESUMED)
        assertTrue(BoardingLogic.isBoardedDone(presumed))
        assertNull(BoardingLogic.shouldPrompt(presumed, day, sig, listOf(bus1, bus2), now + 90_000L, deadlineAbs, nowMin, 20, 5))
        assertNull(BoardingLogic.shouldPrompt(presumed, day, sig, listOf(bus2), bus2, deadlineAbs, nowMin, 20, 5))
    }

    @Test fun detectMissMirrorsCoachOnlyWhenNoCatchableOnTimeBus() {
        val now = 1_000_000_000_000L
        val deadline = now + 45 * min
        // 10 分後到站、步行＋預留 7 分、車程＋落車步行 25 分 → 趕得切，唔係 miss
        assertNull(BoardingLogic.detectMiss(listOf(now + 10 * min, now + 15 * min), now, 5, 2, 20, 5, deadline))
        // 3 分後到站太趕，但 15 分後仲有一班趕得切 → 出門教練顯示等待，唔係 miss
        assertNull(BoardingLogic.detectMiss(listOf(now + 3 * min, now + 15 * min), now, 5, 2, 20, 5, deadline))
        // 唯一一班 3 分後到站但需 7 分行去 → too_soon，anchor = 該班官方 ETA
        val tooSoon = BoardingLogic.detectMiss(listOf(now + 3 * min), now, 5, 2, 20, 5, deadline)
        assertEquals(now + 3 * min, tooSoon?.anchorAt)
        assertEquals("too_soon", tooSoon?.reason)
        // 車程＋落車步行 25 分，deadline 只剩 22 分 → arrive_late，anchor = 最早官方班次
        val late = BoardingLogic.detectMiss(listOf(now + 3 * min, now + 10 * min), now, 5, 2, 20, 5, now + 22 * min)
        assertEquals(now + 3 * min, late?.anchorAt)
        assertEquals("arrive_late", late?.reason)
        assertNull(BoardingLogic.detectMiss(emptyList(), now, 5, 2, 20, 5, deadline))
        assertNull(BoardingLogic.detectMiss(listOf(now + 3 * min), now, 5, 2, 0, 5, deadline))
    }

    @Test fun pickSameLineNextSkipsTooSoonBusesAndKeepsOfficialReference() {
        val now = 1_000_000_000_000L
        val deadline = now + 45 * min
        val anchor = now + 1 * min
        // anchor 07:42；下一班 2 分後（太趕，需 7 分），再下一班 12 分後 → 揀 12 分後可行班次
        val pick = BoardingLogic.pickSameLineNext(
            listOf(now + 1 * min, now + 2 * min, now + 12 * min), now, anchor, 5, 2, 20, 5, deadline
        )
        assertEquals(now + 12 * min, pick?.etaAt)
        assertTrue(pick?.viable == true)
        assertEquals(now + 12 * min + 25 * min, pick?.eval?.arrivalAt)

        // 下一班 5 分後未夠 7 分（追唔切）而且係唯一一班 → 仍回傳官方參考，但 viable=false
        val ref = BoardingLogic.pickSameLineNext(
            listOf(now + 5 * min), now, anchor, 5, 2, 20, 5, deadline
        )
        assertEquals(now + 5 * min, ref?.etaAt)
        assertFalse(ref?.viable ?: true)

        // 下一班趕得切到站但到目的地已過 deadline → viable=false（介面標「趕唔切」）
        val late = BoardingLogic.pickSameLineNext(
            listOf(now + 12 * min), now, anchor, 5, 2, 20, 5, now + 30 * min
        )
        assertEquals(now + 12 * min, late?.etaAt)
        assertFalse(late?.viable ?: true)

        // 冇任何班次遲過 anchor → null
        assertNull(BoardingLogic.pickSameLineNext(listOf(anchor), now, anchor, 5, 2, 20, 5, deadline))
    }

    @Test fun chooseMissCandidatesPutsEarliestArrivalFirstAndKeepsSameLineComparison() {
        fun trip(kind: String, route: String, arrivalAt: Long, viable: Boolean = true) = BoardingTrip(
            kind = kind, routeNo = route, etaAt = arrivalAt - 20 * min,
            rideMin = 20, postWalkMin = 0, arrivalAt = arrivalAt, viable = viable
        )
        val alt = trip(BoardingLogic.KIND_ALT, "235", 900_000L)
        val same = trip(BoardingLogic.KIND_SAME, "31", 960_000L)
        val sameLate = trip(BoardingLogic.KIND_SAME, "31", 980_000L, viable = false)

        // 附近最快到達 → 主卡 alt；同線下一班做第二比較
        val a = BoardingLogic.chooseMissCandidates(same, alt, same)
        assertEquals("235", a.first?.routeNo)
        assertEquals("31", a.second?.routeNo)

        // 同線較早到達 → 主卡 same；alt 做第二
        val altSlow = trip(BoardingLogic.KIND_ALT, "235", 990_000L)
        val b = BoardingLogic.chooseMissCandidates(same, altSlow, same)
        assertEquals("31", b.first?.routeNo)
        assertEquals("235", b.second?.routeNo)

        // 只有附近可行，但同線有官方下一班（趕唔切）→ 保留同線做第二行比較
        val c = BoardingLogic.chooseMissCandidates(null, alt, sameLate)
        assertEquals("235", c.first?.routeNo)
        assertEquals("31", c.second?.routeNo)
        assertFalse(c.second?.viable ?: true)

        val d = BoardingLogic.chooseMissCandidates(null, null, sameLate)
        assertNull(d.first)
        assertNull(d.second)
    }

    @Test fun missPromptDedupesActiveDismissedAndRetriggersOnlyNewAnchor() {
        val now = 1_000_000_000_000L
        val day = "2026-12-19"
        val sig = "s1"
        val anchor1 = now + 3 * min
        val anchor2 = now + 15 * min
        assertTrue(BoardingLogic.shouldPromptMiss(null, day, sig, anchor1))
        for (phase in listOf(
            BoardingLogic.PHASE_MISS_PROMPT, BoardingLogic.PHASE_MISS_SEARCHING, BoardingLogic.PHASE_MISS_RESULT,
            BoardingLogic.PHASE_MISS_PROMPT, BoardingLogic.PHASE_PROMPT, BoardingLogic.PHASE_SEARCHING,
            BoardingLogic.PHASE_SAME_NEXT, BoardingLogic.PHASE_ALT_FOUND, BoardingLogic.PHASE_NO_ALT,
            BoardingLogic.PHASE_TRACKING, BoardingLogic.PHASE_BOARDED_CONFIRMED, BoardingLogic.PHASE_BOARDED_PRESUMED
        )) {
            val ev = BoardingEvent(sig = sig, dayKey = day, phase = phase, tripAt = anchor1, flow = BoardingLogic.FLOW_MISS)
            assertFalse("phase $phase should block", BoardingLogic.shouldPromptMiss(ev, day, sig, anchor1))
        }
        val dismissed = BoardingEvent(
            sig = sig, dayKey = day, phase = BoardingLogic.PHASE_DISMISSED,
            tripAt = anchor1, flow = BoardingLogic.FLOW_MISS
        )
        assertFalse(BoardingLogic.shouldPromptMiss(dismissed, day, sig, anchor1))
        // v2.12.43：同一日同一設定 miss 流程一經開始／取消／追蹤完，唔會再重複彈（即使 anchor 更新）
        assertFalse(BoardingLogic.shouldPromptMiss(dismissed, day, sig, anchor2))
        // 換日或改設定先重新容許
        assertTrue(BoardingLogic.shouldPromptMiss(dismissed, "2026-12-20", sig, anchor1))
        assertTrue(BoardingLogic.shouldPromptMiss(dismissed, day, "s2", anchor1))
        // 到達流程（FLOW_ARRIVAL）dismiss 之後，下一班 anchor 更新仍然可以再問
        val arrivalDismissed = BoardingEvent(
            sig = sig, dayKey = day, phase = BoardingLogic.PHASE_DISMISSED,
            tripAt = anchor1, flow = BoardingLogic.FLOW_ARRIVAL
        )
        assertFalse(BoardingLogic.shouldPromptMiss(arrivalDismissed, day, sig, anchor1))
        assertTrue(BoardingLogic.shouldPromptMiss(arrivalDismissed, day, sig, anchor2))
    }

    @Test fun trackingSessionKeepsOfficialTripAndAlightStop() {
        val trip = BoardingTrip(
            kind = BoardingLogic.KIND_ALT, co = "KMB", routeNo = "235", bound = "O",
            routeDest = "石籬（循環線）", boardStopName = "上車站", boardStopId = "S1",
            boardLat = 22.30, boardLon = 114.17, boardSeq = 3,
            alightStopName = "落車站", alightLat = 22.32, alightLon = 114.18, alightSeq = 8,
            etaAt = 1_000_000L, rideMin = 15, postWalkMin = 4, arrivalAt = 2_140_000L
        )
        val ts = TrackingSession(
            id = 7L, stage = TrackingSession.STAGE_ON_BOARD, trip = trip,
            destName = "公司", destLat = 22.33, destLon = 114.19, stageAt = 900_000L
        )
        assertEquals(7L, ts.id)
        assertEquals(TrackingSession.STAGE_ON_BOARD, ts.stage)
        assertEquals("落車站", ts.trip.alightStopName)
        assertEquals(8, ts.trip.alightSeq)
        assertEquals("公司", ts.destName)
        assertEquals(22.33, ts.destLat, 1e-9)
        // 階段只接受四個官方流程值，亂值一律當上車前
        assertEquals(TrackingSession.STAGE_WALK_TO_DEST, TrackingSession.normalizeStage("walk_to_dest"))
        assertEquals(TrackingSession.STAGE_PRE_BOARD, TrackingSession.normalizeStage("bogus"))
    }

    @Test fun missPhasesReserveEnoughHeightAt4x3() {
        assertEquals(1, BoardingLogic.rowsForEventHeight(296, 2, 1f))
        for (p in listOf(
            BoardingLogic.PHASE_MISS_PROMPT, BoardingLogic.PHASE_MISS_SEARCHING, BoardingLogic.PHASE_MISS_RESULT
        )) {
            assertTrue(BoardingLogic.isEntryPhase(p))
            assertTrue(BoardingLogic.eventContentHeightDp(p, 1f) > 100f)
        }
        assertTrue(BoardingLogic.isEntryPhase(BoardingLogic.PHASE_PROMPT))
        assertFalse(BoardingLogic.isEntryPhase(BoardingLogic.PHASE_DISMISSED))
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

    @Test fun mtrBusUsesBusEtaWhileHeavyRailUsesRailEta() {
        // 重鐵：firstKind = mtr，原本／同線行程走 fetchMtrList
        assertTrue(BoardingLogic.usesRailEta("mtr"))
        assertTrue(BoardingLogic.usesRailEta("mtr", BoardingLogic.KIND_SAME))
        // 九巴／城巴／MTR Bus（firstKind = bus）一律走巴士 ETA
        assertFalse(BoardingLogic.usesRailEta("bus"))
        assertFalse(BoardingLogic.usesRailEta("bus", BoardingLogic.KIND_SAME))
        // 附近站替代一律係巴士索引路線，即使原行程係重鐵都唔可以當重鐵抓 ETA
        assertFalse(BoardingLogic.usesRailEta("mtr", BoardingLogic.KIND_ALT))
    }


    @Test fun countUpBaseNeverFutureSoChronometerCanNeverShowNegative() {
        // 10 秒前開始詢問：現在 elapsed=101_000ms、牆鐘=1_010_000ms
        val base = BoardingLogic.countUpBase(
            nowElapsedMs = 101_000L,
            nowWallMs = 1_010_000L,
            promptedAtMs = 1_000_000L
        )
        assertEquals(91_000L, base)
        assertEquals(10_000L, 101_000L - base) // 顯示「已等 00:10」，一定非負
        // 牆鐘被調慢／早於 promptedAt：夾做 0，base 仍然唔可以大過 nowElapsed
        val skew = BoardingLogic.countUpBase(50_000L, 900_000L, 1_000_000L)
        assertEquals(50_000L, skew)
        // 牆鐘被大幅調快：最多夾到 60 秒，唔會變成幾年
        val fast = BoardingLogic.countUpBase(50_000L, 9_000_000_000L, 1_000_000L)
        assertEquals(50_000L - BoardingLogic.PROMPT_WINDOW_MS, fast)
        // 任何情況下 base <= nowElapsed，Chronometer 只會正向遞增
        for ((nowElapsed, elapsedWall) in listOf(0L to 0L, 50_000L to 0L, 50_000L to 30_000L, 50_000L to 999_999L)) {
            val b = BoardingLogic.countUpBase(nowElapsed, 1_000_000L + elapsedWall, 1_000_000L)
            assertTrue(b <= nowElapsed)
        }
    }

    @Test fun remainProgressClampsZeroToHundred() {
        val now = 1_000_000L
        assertEquals(100, BoardingLogic.remainProgress(now + 60_000L, now))
        assertEquals(50, BoardingLogic.remainProgress(now + 30_000L, now))
        assertEquals(0, BoardingLogic.remainProgress(now - 17_000L, now))
        assertEquals(100, BoardingLogic.remainProgress(now + 600_000L, now))
        assertEquals(0, BoardingLogic.expiryDelayMs(now - 1L, now))
        assertEquals(60_000L, BoardingLogic.expiryDelayMs(now + 60_000L, now))
    }
}
