package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RideEtaLogicTest {
    private val now = 1_800_000_000_000L

    private fun row(route: String, dir: String, vararg etas: Long, nonRealtime: Set<Long> = emptySet()) =
        EtaClient.OfficialEtaRow(route, dir, "", "", 0, etas.toList(), nonRealtime)

    @Test fun picksEarliestRealtimeMatchingRouteAndDirection() {
        val rows = listOf(
            row("31", "I", now + 60_000L),
            row("31", "O", now + 300_000L, now + 120_000L, nonRealtime = setOf(now + 120_000L)),
            row("31A", "O", now + 30_000L)
        )
        val h = RideEtaLogic.pickEta(rows, "31", "O", "KMB", now)
        assertEquals(now + 300_000L, h.etaAt)
        assertEquals("eta", h.source)
    }

    @Test fun ignoresScheduledAndPastArrivals() {
        val rows = listOf(row("31", "O", now - 90_000L, now + 60_000L, nonRealtime = setOf(now + 60_000L)))
        assertNull(RideEtaLogic.pickEta(rows, "31", "O", "KMB", now).etaAt)
    }

    @Test fun acceptsDirectionlessNlbAndMtrRows() {
        val rows = listOf(row("1", "", now + 90_000L))
        assertEquals(now + 90_000L, RideEtaLogic.pickEta(rows, "1", "O", "NLB", now).etaAt)
        assertEquals(now + 90_000L, RideEtaLogic.pickEta(rows, "1", "I", "MTR", now).etaAt)
    }

    @Test fun neverGuessesForGmb() {
        val rows = listOf(row("40", "1", now + 60_000L))
        assertNull(RideEtaLogic.pickEta(rows, "40", "O", "GMB", now).etaAt)
    }
}
