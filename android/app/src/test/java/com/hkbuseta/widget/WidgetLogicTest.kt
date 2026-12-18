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

    @Test fun promoteEtasDropsPassedFirstBus() {
        assertEquals(3 to 7, WidgetLogic.promoteEtas(3, 7))
        assertEquals(3 to null, WidgetLogic.promoteEtas(3, null))
        assertEquals(7 to null, WidgetLogic.promoteEtas(null, 7))
        assertEquals(null to null, WidgetLogic.promoteEtas(null, null))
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
        assertEquals(1, WidgetLogic.rowsForHeight(110))
        assertEquals(1, WidgetLogic.rowsForHeight(159))
        assertEquals(2, WidgetLogic.rowsForHeight(160))
        assertEquals(2, WidgetLogic.rowsForHeight(180))
        assertEquals(2, WidgetLogic.rowsForHeight(239))
        assertEquals(3, WidgetLogic.rowsForHeight(240))
        assertEquals(3, WidgetLogic.rowsForHeight(250))
        assertEquals(4, WidgetLogic.rowsForHeight(320))
        assertEquals(5, WidgetLogic.rowsForHeight(370))
        assertEquals(5, WidgetLogic.rowsForHeight(500))
    }

    @Test fun rowsRespectUserLimitAndDefaults() {
        assertEquals(1, WidgetLogic.rowsForWidget(0, 110))
        assertEquals(2, WidgetLogic.rowsForWidget(0, 180))
        assertEquals(2, WidgetLogic.rowsForWidget(2, 500))
        assertEquals(5, WidgetLogic.rowsForWidget(0, 500))
        assertEquals(3, WidgetLogic.rowsForWidget(0, null))
        assertEquals(4, WidgetLogic.rowsForWidget(4, null))
        assertEquals(3, WidgetLogic.rowsForWidget(99, null))
    }

    @Test fun commuteBlockTakesOneRowOfSpace() {
        assertEquals(0, WidgetLogic.rowsForHeightWithCommute(110))
        assertEquals(1, WidgetLogic.rowsForHeightWithCommute(180))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(241))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(242))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(245))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(250))
        assertEquals(4, WidgetLogic.rowsForHeightWithCommute(320))
        assertEquals(5, WidgetLogic.rowsForHeightWithCommute(370))
        assertEquals(5, WidgetLogic.rowsForHeightWithCommute(450))
        assertEquals(5, WidgetLogic.rowsForHeightWithCommute(500))
        // 4×2 嘅 110dp：唔夠位就寧願零行收藏，只顯示出門教練；245dp 用盡高度放 3 行，冇透明空位
        assertEquals(0, WidgetLogic.rowsForWidget(0, 110, commute = true))
        assertEquals(3, WidgetLogic.rowsForWidget(0, 250, commute = true))
        assertEquals(1, WidgetLogic.rowsForWidget(1, 500, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(2, 500, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(0, null, commute = true))
        assertEquals(4, WidgetLogic.rowsForWidget(4, null, commute = true))
        // 關咗開關：同舊版完全一樣
        assertEquals(1, WidgetLogic.rowsForWidget(0, 110, commute = false))
        assertEquals(2, WidgetLogic.rowsForWidget(0, 180, commute = false))
    }
}
