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
        // v2.12.10：固定區實際 101.3dp＋每行最保守 60.3dp（有第二班 ETA）＋6dp 安全距離
        assertEquals(0, WidgetLogic.rowsForHeightWithCommute(110))
        assertEquals(1, WidgetLogic.rowsForHeightWithCommute(180))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(241))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(250))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(277))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(288))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(289))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(296))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(320))
        assertEquals(4, WidgetLogic.rowsForHeightWithCommute(349))
        assertEquals(4, WidgetLogic.rowsForHeightWithCommute(370))
        assertEquals(5, WidgetLogic.rowsForHeightWithCommute(409))
        assertEquals(5, WidgetLogic.rowsForHeightWithCommute(450))
        assertEquals(5, WidgetLogic.rowsForHeightWithCommute(500))
        // 4×2 嘅 110dp：唔夠位就寧願零行收藏，只顯示出門教練；250/277dp 放 2 行，296dp 放 3 行
        assertEquals(0, WidgetLogic.rowsForWidget(0, 110, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(0, 250, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(0, 277, commute = true))
        assertEquals(3, WidgetLogic.rowsForWidget(0, 296, commute = true))
        assertEquals(1, WidgetLogic.rowsForWidget(1, 500, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(2, 500, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(0, null, commute = true))
        assertEquals(4, WidgetLogic.rowsForWidget(4, null, commute = true))
        // 關咗開關：同舊版完全一樣
        assertEquals(1, WidgetLogic.rowsForWidget(0, 110, commute = false))
        assertEquals(2, WidgetLogic.rowsForWidget(0, 180, commute = false))
    }

    @Test fun widgetHeightUsesPortraitMaxAndLandscapeMin() {
        assertEquals(296, WidgetLogic.widgetHeightDp(minHeightDp = 180, maxHeightDp = 296, landscape = false))
        assertEquals(180, WidgetLogic.widgetHeightDp(minHeightDp = 180, maxHeightDp = 296, landscape = true))
        // launcher 只畀一個值時 fallback 另一個
        assertEquals(180, WidgetLogic.widgetHeightDp(minHeightDp = 0, maxHeightDp = 180, landscape = false))
        assertEquals(180, WidgetLogic.widgetHeightDp(minHeightDp = 180, maxHeightDp = 0, landscape = true))
        assertEquals(0, WidgetLogic.widgetHeightDp(minHeightDp = 0, maxHeightDp = 0, landscape = false))
    }

    @Test fun spareHeightDistributedAcrossShownRows() {
        val twoEtaRows = listOf(
            WidgetLogic.favoriteRowHeightDp(1f, hasSecondaryEta = true),
            WidgetLogic.favoriteRowHeightDp(1f, hasSecondaryEta = true)
        )
        assertEquals(60.3f, twoEtaRows[0], 0.01f)
        assertEquals(50f, WidgetLogic.favoriteRowHeightDp(1f, hasSecondaryEta = false), 0.01f)
        // 296dp 格位、2 條有第二班 ETA：296 - 101.3 - 120.6 - 6 = 68.1dp，平均每行 +34dp
        assertEquals(listOf(34, 34), WidgetLogic.fillRowExtraPaddingDp(296, twoEtaRows, commute = true))
        // 250dp 格位、2 條：250 - 101.3 - 120.6 - 6 = 22.1dp，平均每行 +11dp
        assertEquals(listOf(11, 11), WidgetLogic.fillRowExtraPaddingDp(250, twoEtaRows, commute = true))
        // 有 footer 時要先扣 footer 高度（15dp），唔好頂走底線字
        assertEquals(listOf(26, 26), WidgetLogic.fillRowExtraPaddingDp(296, twoEtaRows, commute = true, footerVisible = true))
        // 冇出門教練：110dp、1 行（冇第二班）→ 110 - 34 - 50 - 6 = 20dp
        assertEquals(listOf(20), WidgetLogic.fillRowExtraPaddingDp(110, listOf(50f), commute = false))
        // 一行有第二班、一行冇：按實際基礎高度計，剩餘平均分配
        val mixed = listOf(60.3f, 50f)
        assertEquals(listOf(39, 39), WidgetLogic.fillRowExtraPaddingDp(296, mixed, commute = true))
        // 高度不足／冇收藏行／未知高度 → 全部 0，唔會強行加大
        assertEquals(listOf(0, 0, 0), WidgetLogic.fillRowExtraPaddingDp(200, List(3) { 60.3f }, commute = true))
        assertEquals(emptyList<Int>(), WidgetLogic.fillRowExtraPaddingDp(296, emptyList(), commute = true))
        assertEquals(listOf(0, 0), WidgetLogic.fillRowExtraPaddingDp(0, twoEtaRows, commute = true))
        // 系統字體放大 1.3 倍：renderer 會傳入放大後嘅實際行高（76.59dp），填滿量相應減少
        val bigRow = listOf(
            WidgetLogic.favoriteRowHeightDp(1.3f, hasSecondaryEta = true),
            WidgetLogic.favoriteRowHeightDp(1.3f, hasSecondaryEta = true)
        )
        assertEquals(76.59f, bigRow[0], 0.01f)
        val bigFont = WidgetLogic.fillRowExtraPaddingDp(296, bigRow, commute = true, fontScale = 1.3f)
        assertEquals(listOf(8, 8), bigFont)
    }
}
