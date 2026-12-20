package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RideWatchLogicTest {
    @Test fun keepsFiredMarkersForActiveCompositeKeys() {
        val fired = mutableMapOf("KMB.31|O" to RideLogic.LEVEL_HERE, "KMB.31|I" to RideLogic.LEVEL_TWO)
        RideWatchLogic.pruneFired(fired, setOf("KMB.31|O"))
        assertEquals(RideLogic.LEVEL_HERE, fired["KMB.31|O"])
        assertFalse(fired.containsKey("KMB.31|I"))
        assertEquals(1, fired.size)
    }

    @Test fun repeatedTickDoesNotClearActiveMarker() {
        val fired = mutableMapOf("KMB.31|O" to RideLogic.LEVEL_HERE)
        val active = setOf("KMB.31|O")
        repeat(3) { RideWatchLogic.pruneFired(fired, active) }
        assertTrue(fired.containsKey("KMB.31|O"))
        assertEquals(RideLogic.LEVEL_HERE, fired["KMB.31|O"])
    }

    @Test fun removesMarkersAfterRideDisappears() {
        val fired = mutableMapOf("KMB.31|O" to RideLogic.LEVEL_TWO)
        val startedAt = mutableMapOf("KMB.31|O" to 123L)
        RideWatchLogic.pruneFired(fired, emptySet())
        RideWatchLogic.pruneStartedAt(startedAt, emptySet())
        assertTrue(fired.isEmpty())
        assertTrue(startedAt.isEmpty())
    }

    @Test fun reconcileKeepsMarkersWhenRideIdentityUnchanged() {
        val now = 1_700_000_000_000L
        val fired = mutableMapOf("KMB.31|O" to RideLogic.LEVEL_HERE)
        val startedAt = mutableMapOf<String, Long>()
        val destSeen = mutableMapOf<String, Int>()
        val start = RideWatchLogic.reconcileRide("KMB.31|O", now - 10_000L, 5, now, fired, startedAt, destSeen)
        assertEquals(now - 10_000L, start)
        RideWatchLogic.reconcileRide("KMB.31|O", now - 10_000L, 5, now + 5_000L, fired, startedAt, destSeen)
        assertEquals(RideLogic.LEVEL_HERE, fired["KMB.31|O"])
    }

    @Test fun reconcileResetsMarkersWhenDestinationOrStartChanges() {
        val now = 1_700_000_000_000L
        val fired = mutableMapOf("KMB.31|O" to RideLogic.LEVEL_HERE)
        val startedAt = mutableMapOf<String, Long>()
        val destSeen = mutableMapOf<String, Int>()
        RideWatchLogic.reconcileRide("KMB.31|O", now - 10_000L, 5, now, fired, startedAt, destSeen)
        RideWatchLogic.reconcileRide("KMB.31|O", now - 10_000L, 8, now, fired, startedAt, destSeen)
        assertFalse(fired.containsKey("KMB.31|O"))
        fired["KMB.31|O"] = RideLogic.LEVEL_ARRIVED
        RideWatchLogic.reconcileRide("KMB.31|O", now, 8, now, fired, startedAt, destSeen)
        assertFalse(fired.containsKey("KMB.31|O"))
        assertEquals(now, startedAt["KMB.31|O"])
    }

    @Test fun reconcilePrunesStaleDestSeenWithActiveKeys() {
        val destSeen = mutableMapOf("KMB.31|O" to 5, "KMB.31|I" to 3)
        RideWatchLogic.pruneDestSeen(destSeen, setOf("KMB.31|O"))
        assertEquals(setOf("KMB.31|O"), destSeen.keys)
    }
}