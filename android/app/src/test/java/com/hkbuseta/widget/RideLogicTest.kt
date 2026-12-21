package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RideLogicTest {
    // Three stops spaced ~500m north along a straight line.
    private val stops = listOf(
        RideLogic.Stop("A", 22.3000, 114.1700),
        RideLogic.Stop("B", 22.3045, 114.1700),
        RideLogic.Stop("C", 22.3090, 114.1700)
    )
    private val now = 1_800_000_000_000L

    @Test fun locatesProgressAlongRoute() {
        val p = RideLogic.locate(stops, 22.3015, 114.1700, -1, true)
        assertNotNull(p)
        assertEquals(0, p!!.idx)
        assertTrue(p.perp < 5.0)
        assertTrue(p.along > 150.0 && p.along < 200.0)
    }

    @Test fun advancesTowardsDestinationAndTriggersHere() {
        // Just before stop C (dest index 2), still <=450m to C -> HERE, not yet arrived.
        val d = RideLogic.evaluate(stops, 2, 1, 22.3070, 114.1700, 8.0, now, now)
        assertTrue(d.ok)
        assertEquals(1, d.idx) // cannot skip directly from B to C in one fix
        assertTrue(d.left in 0.0..450.0)
        assertEquals(RideLogic.LEVEL_HERE, d.level)
    }

    @Test fun arrivesAtDestination() {
        val d = RideLogic.evaluate(stops, 2, 1, 22.3090, 114.1700, 8.0, now, now)
        assertTrue(d.ok)
        assertEquals(RideLogic.LEVEL_ARRIVED, d.level)
    }

    @Test fun twoStopsBeforeTriggersPrepare() {
        val d = RideLogic.evaluate(stops, 2, 0, 22.3005, 114.1700, 8.0, now, now)
        assertTrue(d.ok)
        assertEquals(0, d.idx)
        assertEquals(RideLogic.LEVEL_TWO, d.level)
    }

    @Test fun rejectsPoorAccuracyStaleAndOffRoute() {
        val badAcc = RideLogic.evaluate(stops, 2, -1, 22.3005, 114.1700, 80.0, now, now)
        assertFalse(badAcc.ok); assertEquals("acc", badAcc.why)
        val stale = RideLogic.evaluate(stops, 2, -1, 22.3005, 114.1700, 10.0, now, now - 120_000)
        assertFalse(stale.ok); assertEquals("stale", stale.why)
        val off = RideLogic.evaluate(stops, 2, -1, 22.3020, 114.1800, 10.0, now, now)
        assertFalse(off.ok); assertEquals("offroute", off.why)
    }

    @Test fun doesNotMoveBackwardsWhenGpsJitters() {
        val d = RideLogic.evaluate(stops, 2, 1, 22.3005, 114.1700, 10.0, now, now)
        assertTrue(d.ok)
        assertEquals(1, d.idx)
    }

    @Test fun expiresAfterThreeHours() {
        assertFalse(RideLogic.isExpired(now, now + 3 * 60 * 60 * 1000L - 1))
        assertTrue(RideLogic.isExpired(now, now + 3 * 60 * 60 * 1000L + 1))
    }

    @Test fun rejectsFutureFixTimestamp() {
        val now = 1_700_000_000_000L
        val d = RideLogic.evaluate(stops, 2, 0, 22.3005, 114.1700, 8.0, now, now + 120_000L)
        assertFalse(d.ok)
        assertEquals("stale", d.why)
    }

    @Test fun wideReacquireJumpsUpToEightStopsOnlyAfterLongGap() {
        val now = 1_700_000_000_000L
        val longStops = (0..12).map { i -> RideLogic.Stop("S$i", 22.3000 + i * 0.002, 114.1700) }
        val latAtEight = 22.3000 + 8 * 0.002 + 0.0002
        val blocked = RideLogic.evaluate(longStops, 12, 1, latAtEight, 114.1700, 8.0, now, now, now)
        assertFalse(blocked.ok)
        val jumped = RideLogic.evaluate(longStops, 12, 1, latAtEight, 114.1700, 8.0, now, now, now - 60_000L)
        assertTrue(jumped.ok)
        assertEquals(8, jumped.idx)
        // Even a fix near stop 12 is capped at prev + 8 in a single wide step.
        val latAtTwelve = 22.3000 + 12 * 0.002
        val capped = RideLogic.evaluate(longStops, 12, 1, latAtTwelve - 0.0001, 114.1700, 8.0, now, now, now - 60_000L)
        assertTrue(capped.ok)
        assertEquals(9, capped.idx)
    }

    @Test fun adjacentDestinationDoesNotFirePrematurePrepareAlert() {
        // Destination is the next stop after boarding: at boarding stop only (not within 450m yet) -> no alert.
        val atBoard = RideLogic.evaluate(stops, 1, 0, 22.3002, 114.1700, 8.0, now, now, boardIdx = 0)
        assertTrue(atBoard.ok)
        assertEquals(RideLogic.LEVEL_NONE, atBoard.level)
        // Within 450m of the adjacent stop -> HERE (not ARRIVED until arrival).
        val approaching = RideLogic.evaluate(stops, 1, 0, 22.3015, 114.1700, 8.0, now, now, boardIdx = 0)
        assertEquals(RideLogic.LEVEL_HERE, approaching.level)
    }

    @Test fun highSpeedCorridorToleratesLongSpacingOffset() {
        val lonOffset = 0.00078 // ~80m lateral offset
        val slow = RideLogic.evaluate(stops, 2, 1, 22.3050, 114.1700 + lonOffset, 8.0, now, now)
        assertEquals("offroute", slow.why)
        val fast = RideLogic.evaluate(stops, 2, 1, 22.3050, 114.1700 + lonOffset, 8.0, now, now, speedMps = 20.0)
        assertTrue(fast.ok)
    }

    @Test fun locateWithBoardingFloorDoesNotSnapToEarlierLoopSegment() {
        val loop = (0..5).map { i -> RideLogic.Stop("L$i", 22.3000 + i * 0.002, 114.1700) }
        val p = RideLogic.locate(loop, 22.3002, 114.1700, 4, true, floorIdx = 3)
        assertNotNull(p)
        assertTrue(p!!.idx >= 3)
        val d = RideLogic.evaluate(loop, 5, 4, 22.3002, 114.1700, 8.0, now, now - 60_000L, boardIdx = 3)
        assertTrue(d.idx >= 3)
    }

    @Test fun autoBoardsOnlyWhenCandidateArrivesOrIsNearBoardStopInWindow() {
        val cand = now + 60_000L
        assertFalse(RideLogic.shouldAutoBoard(cand, now, 500.0))
        assertFalse(RideLogic.shouldAutoBoard(cand, now, 20.0))
        // 45 秒窗口內且已在站牌 80 米內 → 可提前確認上車
        assertTrue(RideLogic.shouldAutoBoard(cand, now + 15_000L, 20.0))
        // 距離上車站太遠時，即使進入窗口仍要等到達時間前 15 秒
        assertFalse(RideLogic.shouldAutoBoard(cand, now + 15_000L, 300.0))
        assertTrue(RideLogic.shouldAutoBoard(cand, now + 45_000L, null))
        // 沒有候選時間 → 直接開始
        assertTrue(RideLogic.shouldAutoBoard(0L, now, null))
    }

    @Test fun officialCurvedPathAvoidsFalseOffRoute() {
        // 站點直線 A→B 是正北；官方走線中途向東彎出約 100 米（模擬 31 線名逸居→荃富街公園）。
        val bulge = RideLogic.Point(22.30225, 114.1700 + 0.0010)
        val path = listOf(
            RideLogic.Point(stops[0].lat, stops[0].lon),
            bulge,
            RideLogic.Point(stops[1].lat, stops[1].lon),
            RideLogic.Point(stops[2].lat, stops[2].lon)
        )
        // 彎路位置離站點直線弦約 100 米：舊直線判定會誤報 offroute。
        val chordOnly = RideLogic.evaluate(stops, 2, 0, bulge.lat, bulge.lon, 10.0, now, now, boardIdx = 0)
        assertEquals("offroute", chordOnly.why)
        // 沿官方走線投影：車就在車路上，必須正常通過。
        val onPath = RideLogic.evaluate(
            stops, 2, 0, bulge.lat, bulge.lon, 10.0, now, now, boardIdx = 0,
            path = path
        )
        assertTrue(onPath.ok)
        assertEquals(0, onPath.idx)
    }

    @Test fun officialPathAdvancesProgressAndReachesDestination() {
        val bulge = RideLogic.Point(22.30225, 114.1700 + 0.0010)
        val path = listOf(
            RideLogic.Point(stops[0].lat, stops[0].lon),
            bulge,
            RideLogic.Point(stops[1].lat, stops[1].lon),
            RideLogic.Point(stops[2].lat, stops[2].lon)
        )
        val afterB = RideLogic.evaluate(stops, 2, 0, 22.3048, 114.1700, 8.0, now, now, boardIdx = 0, path = path)
        assertTrue(afterB.ok)
        assertEquals(1, afterB.idx)
        val atC = RideLogic.evaluate(stops, 2, 1, 22.3089, 114.1700, 8.0, now, now, boardIdx = 0, path = path)
        assertTrue(atC.ok)
        assertEquals(RideLogic.LEVEL_ARRIVED, atC.level)
    }

    @Test fun looseChordFallbackToleratesCurvedRoadWithoutOfficialGeometry() {
        val lonOffset = 0.00095 // 約 98 米
        val strict = RideLogic.evaluate(stops, 2, 0, 22.30225, 114.1700 + lonOffset, 10.0, now, now, boardIdx = 0)
        assertEquals("offroute", strict.why)
        val loose = RideLogic.evaluate(
            stops, 2, 0, 22.30225, 114.1700 + lonOffset, 10.0, now, now, boardIdx = 0,
            chordLoose = true
        )
        assertTrue(loose.ok)
    }

    @Test fun distanceToStopIsMeters() {
        val d = RideLogic.distanceM(stops[0].lat, stops[0].lon, stops[1].lat, stops[1].lon)
        assertTrue(d > 450.0 && d < 550.0)
    }
}
