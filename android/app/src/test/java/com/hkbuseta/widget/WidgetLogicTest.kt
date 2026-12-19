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
        // v2.12.12：固定 34dp、每行最保守 69.7dp（30sp ETA＋12sp 次班）＋6dp 安全距離
        assertEquals(0, WidgetLogic.rowsForHeight(80))
        assertEquals(0, WidgetLogic.rowsForHeight(109))
        assertEquals(1, WidgetLogic.rowsForHeight(110))
        assertEquals(1, WidgetLogic.rowsForHeight(159))
        assertEquals(1, WidgetLogic.rowsForHeight(179))
        assertEquals(2, WidgetLogic.rowsForHeight(180))
        assertEquals(2, WidgetLogic.rowsForHeight(238))
        assertEquals(2, WidgetLogic.rowsForHeight(239))
        assertEquals(2, WidgetLogic.rowsForHeight(240))
        assertEquals(2, WidgetLogic.rowsForHeight(249))
        assertEquals(3, WidgetLogic.rowsForHeight(250))
        assertEquals(3, WidgetLogic.rowsForHeight(318))
        assertEquals(4, WidgetLogic.rowsForHeight(319))
        assertEquals(4, WidgetLogic.rowsForHeight(370))
        assertEquals(4, WidgetLogic.rowsForHeight(388))
        assertEquals(5, WidgetLogic.rowsForHeight(389))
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
        // v2.12.12：出門教練固定區 97.7dp（上班中收成一行），每行最保守 69.7dp＋6dp 安全距離
        assertEquals(0, WidgetLogic.rowsForHeightWithCommute(110))
        assertEquals(0, WidgetLogic.rowsForHeightWithCommute(173))
        assertEquals(1, WidgetLogic.rowsForHeightWithCommute(174))
        assertEquals(1, WidgetLogic.rowsForHeightWithCommute(180))
        assertEquals(1, WidgetLogic.rowsForHeightWithCommute(243))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(244))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(250))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(296))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(312))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(313))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(317))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(382))
        assertEquals(4, WidgetLogic.rowsForHeightWithCommute(383))
        assertEquals(4, WidgetLogic.rowsForHeightWithCommute(448))
        assertEquals(4, WidgetLogic.rowsForHeightWithCommute(452))
        assertEquals(5, WidgetLogic.rowsForHeightWithCommute(453))
        assertEquals(5, WidgetLogic.rowsForHeightWithCommute(500))
        assertEquals(0, WidgetLogic.rowsForWidget(0, 110, commute = true))
        assertEquals(1, WidgetLogic.rowsForWidget(0, 180, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(0, 296, commute = true))
        assertEquals(3, WidgetLogic.rowsForWidget(0, 313, commute = true))
        assertEquals(1, WidgetLogic.rowsForWidget(1, 500, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(2, 500, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(0, null, commute = true))
        assertEquals(4, WidgetLogic.rowsForWidget(4, null, commute = true))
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
        assertEquals(69.7f, twoEtaRows[0], 0.01f)
        assertEquals(53.15f, WidgetLogic.favoriteRowHeightDp(1f, hasSecondaryEta = false), 0.01f)
        assertEquals(68.7f, WidgetLogic.favoriteRowHeightDp(1f, hasSecondaryEta = false, hasEtaLabel = true), 0.01f)
        // 296dp 格位、2 條有次班 ETA：296 - 97.7 - 139.4 - 6 = 52.9dp，平均每行 +26dp
        assertEquals(listOf(26, 26), WidgetLogic.fillRowExtraPaddingDp(296, twoEtaRows, commute = true))
        // 260dp 格位、2 條：260 - 97.7 - 139.4 - 6 = 16.9dp，平均每行 +8dp
        assertEquals(listOf(8, 8), WidgetLogic.fillRowExtraPaddingDp(260, twoEtaRows, commute = true))
        // 有 footer 時要先扣 footer 高度（16.85dp）
        assertEquals(listOf(18, 18), WidgetLogic.fillRowExtraPaddingDp(296, twoEtaRows, commute = true, footerVisible = true))
        // 冇出門教練：110dp、1 行（冇次班）→ 110 - 34 - 53.15 - 6 = 16.85dp
        assertEquals(listOf(16), WidgetLogic.fillRowExtraPaddingDp(110, listOf(53.15f), commute = false))
        // 一行有次班、一行冇：按實際基礎高度計，剩餘平均分配
        val mixed = listOf(69.7f, 53.15f)
        assertEquals(listOf(34, 34), WidgetLogic.fillRowExtraPaddingDp(296, mixed, commute = true))
        // 高度不足／冇收藏行／未知高度 → 全部 0
        assertEquals(listOf(0, 0, 0), WidgetLogic.fillRowExtraPaddingDp(200, List(3) { 69.7f }, commute = true))
        assertEquals(emptyList<Int>(), WidgetLogic.fillRowExtraPaddingDp(296, emptyList(), commute = true))
        assertEquals(listOf(0, 0), WidgetLogic.fillRowExtraPaddingDp(0, twoEtaRows, commute = true))
        // 系統字體放大 1.3 倍：行高 86.71dp、出門教練固定區 119.04dp
        val bigRow = listOf(
            WidgetLogic.favoriteRowHeightDp(1.3f, hasSecondaryEta = true),
            WidgetLogic.favoriteRowHeightDp(1.3f, hasSecondaryEta = true)
        )
        assertEquals(86.71f, bigRow[0], 0.01f)
        assertEquals(listOf(0, 0), WidgetLogic.fillRowExtraPaddingDp(296, bigRow, commute = true, fontScale = 1.3f))
        assertEquals(listOf(15, 15), WidgetLogic.fillRowExtraPaddingDp(330, bigRow, commute = true, fontScale = 1.3f))
    }
}
