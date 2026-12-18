package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetRefreshPolicyTest {
    @Test fun nextMinuteTickAlignsAfterNextBoundary() {
        val now = 1_800_000_050_000L // :50.000
        val next = WidgetRefreshPolicy.nextMinuteTick(now)
        assertEquals(now - (now % 60_000L) + 60_300L, next)
        assertTrue(next > now)
        assertEquals(300L, next % 60_000L)
    }

    @Test fun wakeProbeIsOneMinuteLater() {
        val now = 1_800_000_000_000L
        assertEquals(now + 60_000L, WidgetRefreshPolicy.wakeProbeAt(now))
    }

    @Test fun onlyRefreshesWhenInteractiveAndWidgetsExist() {
        assertTrue(WidgetRefreshPolicy.shouldRefresh(interactive = true, hasWidgets = true))
        assertFalse(WidgetRefreshPolicy.shouldRefresh(interactive = false, hasWidgets = true))
        assertFalse(WidgetRefreshPolicy.shouldRefresh(interactive = true, hasWidgets = false))
        assertFalse(WidgetRefreshPolicy.shouldRefresh(interactive = false, hasWidgets = false))
    }
}