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


    @Test fun minuteBucketSeparatesLateAlarmFromNextMinuteTick() {
        val base = 1_800_000_000_000L // :00.000
        val lateAlarm = base + 59_800L // 20:51:59.800
        val nextTick = base + 60_000L  // 20:52:00.000
        assertEquals(WidgetRefreshPolicy.minuteBucket(lateAlarm) + 1, WidgetRefreshPolicy.minuteBucket(nextTick))
        // 同一分鐘內 alarm 與 ACTION_TIME_TICK 相差幾百毫秒只算一次
        assertEquals(WidgetRefreshPolicy.minuteBucket(base + 300L), WidgetRefreshPolicy.minuteBucket(base + 800L))
    }

    @Test fun onlyRefreshesWhenInteractiveAndWidgetsExist() {
        assertTrue(WidgetRefreshPolicy.shouldRefresh(interactive = true, hasWidgets = true))
        assertFalse(WidgetRefreshPolicy.shouldRefresh(interactive = false, hasWidgets = true))
        assertFalse(WidgetRefreshPolicy.shouldRefresh(interactive = true, hasWidgets = false))
        assertFalse(WidgetRefreshPolicy.shouldRefresh(interactive = false, hasWidgets = false))
    }
}