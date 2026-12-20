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
}