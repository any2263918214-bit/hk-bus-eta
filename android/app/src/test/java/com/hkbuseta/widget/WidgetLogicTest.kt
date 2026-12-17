package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WidgetLogicTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L

    @Test fun liveMinutesCountsDownWithAbsoluteEta() {
        assertEquals(9, WidgetLogic.liveMinutes(now + 9 * min + 30_000L, 20, now))
        assertEquals(0, WidgetLogic.liveMinutes(now + 10_000L, 5, now))
    }

    @Test fun liveMinutesDropsBusOneMinuteAfterPassing() {
        assertNull(WidgetLogic.liveMinutes(now - 2 * min, 5, now))
        assertEquals(0, WidgetLogic.liveMinutes(now - 30_000L, null, now))
    }

    @Test fun liveMinutesFallsBackForLegacySnapshot() {
        assertEquals(7, WidgetLogic.liveMinutes(null, 7, now))
        assertNull(WidgetLogic.liveMinutes(null, null, now))
    }

    @Test fun minsUntilClampsPastToZero() {
        assertEquals(5, WidgetLogic.minsUntil(now + 5 * min + 59_000L, now))
        assertEquals(0, WidgetLogic.minsUntil(now - min, now))
        assertNull(WidgetLogic.minsUntil(null, now))
    }

    @Test fun verdictThresholdsMatchWebRules() {
        assertEquals("ok", WidgetLogic.verdictForMargin(2))
        assertEquals("tight", WidgetLogic.verdictForMargin(0))
        assertEquals("tight", WidgetLogic.verdictForMargin(1))
        assertEquals("miss", WidgetLogic.verdictForMargin(-1))
    }

    @Test fun liveVerdictNeedsWalkTime() {
        assertEquals("noloc", WidgetLogic.liveVerdict(null, 5))
        assertEquals("ok", WidgetLogic.liveVerdict(5, 7))
        assertEquals("tight", WidgetLogic.liveVerdict(5, 5))
        assertEquals("miss", WidgetLogic.liveVerdict(5, 4))
    }

    @Test fun rowsForHeightThresholds() {
        assertEquals(1, WidgetLogic.rowsForHeight(80))
        assertEquals(2, WidgetLogic.rowsForHeight(120))
        assertEquals(3, WidgetLogic.rowsForHeight(205))
        assertEquals(4, WidgetLogic.rowsForHeight(275))
        assertEquals(5, WidgetLogic.rowsForHeight(345))
    }

    @Test fun rowsRespectUserLimitAndDefaults() {
        assertEquals(2, WidgetLogic.rowsForWidget(2, 500))
        assertEquals(5, WidgetLogic.rowsForWidget(0, 500))
        assertEquals(3, WidgetLogic.rowsForWidget(0, null))
        assertEquals(4, WidgetLogic.rowsForWidget(4, null))
        assertEquals(3, WidgetLogic.rowsForWidget(99, null))
    }

    @Test fun autoRowsOnlyWhenConfigMissingOrZero() {
        assertEquals(true, WidgetLogic.autoRows(null, true))
        assertEquals(true, WidgetLogic.autoRows(0, false))
        assertEquals(false, WidgetLogic.autoRows(3, false))
    }
}
