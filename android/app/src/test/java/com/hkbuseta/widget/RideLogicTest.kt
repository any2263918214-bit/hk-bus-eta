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
}
