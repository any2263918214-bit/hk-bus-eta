package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WidgetLogicTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L

    @Test fun widgetFontScaleCapsAt1_6ForLayoutAndTextFit() {
        assertEquals(1.6f, WidgetLogic.widgetFontScale(2.0f), 0.0001f)
        assertEquals(1.6f, WidgetLogic.widgetFontScale(3.0f), 0.0001f)
        assertEquals(0.85f, WidgetLogic.widgetFontScale(0.5f), 0.0001f)
        assertEquals(1.2f, WidgetLogic.widgetFontScale(1.2f), 0.0001f)
    }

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

    @Test fun rowsForHeightThresholds() {
        // v2.12.45：每行寬鬆比例 70.7dp（40sp 到站數字＋16.5sp 次班）＋固定 34dp＋2dp 安全
        assertEquals(0, WidgetLogic.rowsForHeight(80))
        assertEquals(0, WidgetLogic.rowsForHeight(106))
        assertEquals(1, WidgetLogic.rowsForHeight(107))
        assertEquals(1, WidgetLogic.rowsForHeight(110))
        assertEquals(1, WidgetLogic.rowsForHeight(177))
        assertEquals(2, WidgetLogic.rowsForHeight(178))
        assertEquals(2, WidgetLogic.rowsForHeight(180))
        assertEquals(2, WidgetLogic.rowsForHeight(248))
        assertEquals(3, WidgetLogic.rowsForHeight(249))
        assertEquals(3, WidgetLogic.rowsForHeight(318))
        assertEquals(4, WidgetLogic.rowsForHeight(319))
        assertEquals(4, WidgetLogic.rowsForHeight(389))
        assertEquals(5, WidgetLogic.rowsForHeight(390))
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
        // v2.12.45：固定區 112dp（44sp 超大標題＋14.5sp 細字）＋每行寬鬆 70.7dp＋2dp 安全
        assertEquals(0, WidgetLogic.rowsForHeightWithCommute(110))
        assertEquals(0, WidgetLogic.rowsForHeightWithCommute(180))
        assertEquals(0, WidgetLogic.rowsForHeightWithCommute(184))
        assertEquals(1, WidgetLogic.rowsForHeightWithCommute(185))
        assertEquals(1, WidgetLogic.rowsForHeightWithCommute(255))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(256))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(296))
        assertEquals(2, WidgetLogic.rowsForHeightWithCommute(326))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(327))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(360))
        assertEquals(3, WidgetLogic.rowsForHeightWithCommute(396))
        assertEquals(4, WidgetLogic.rowsForHeightWithCommute(397))
        assertEquals(4, WidgetLogic.rowsForHeightWithCommute(467))
        assertEquals(5, WidgetLogic.rowsForHeightWithCommute(468))
        assertEquals(5, WidgetLogic.rowsForHeightWithCommute(500))
        // 110/180dp：唔夠位就寧願零行收藏，只顯示出門教練；4×3 常用 296dp 維持 2 行，327dp 先放 3 行
        assertEquals(0, WidgetLogic.rowsForWidget(0, 110, commute = true))
        assertEquals(1, WidgetLogic.rowsForWidget(0, 250, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(0, 296, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(0, 317, commute = true))
        assertEquals(3, WidgetLogic.rowsForWidget(0, 327, commute = true))
        assertEquals(1, WidgetLogic.rowsForWidget(1, 500, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(2, 500, commute = true))
        assertEquals(2, WidgetLogic.rowsForWidget(0, null, commute = true))
        assertEquals(4, WidgetLogic.rowsForWidget(4, null, commute = true))
        // 關咗開關：4×2 110dp 仍可顯示 1 行、180dp 顯示 2 行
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
        assertEquals(70.7f, twoEtaRows[0], 0.01f)
        assertEquals(54.4f, WidgetLogic.favoriteRowHeightDp(1f, hasSecondaryEta = false), 0.01f)
        // 296dp 格位、2 條有次班 ETA：296 - 112 - 141.4 - 2 = 40.6dp，平均每行 +20dp
        assertEquals(listOf(20, 20), WidgetLogic.fillRowExtraPaddingDp(296, twoEtaRows, commute = true))
        // 260dp 格位、2 條：260 - 112 - 141.4 - 2 = 4.6dp，平均每行 +2dp
        assertEquals(listOf(2, 2), WidgetLogic.fillRowExtraPaddingDp(260, twoEtaRows, commute = true))
        // 有 footer 時要先扣 footer 高度（15dp），唔好頂走底線字
        assertEquals(listOf(12, 12), WidgetLogic.fillRowExtraPaddingDp(296, twoEtaRows, commute = true, footerVisible = true))
        // 冇出門教練：110dp、1 行（冇第二班）→ 110 - 34 - 50 - 2 = 24dp
        assertEquals(listOf(24), WidgetLogic.fillRowExtraPaddingDp(110, listOf(50f), commute = false))
        // 一行有第二班、一行冇：按實際基礎高度計，剩餘平均分配
        val mixed = listOf(70.7f, 54.4f)
        assertEquals(listOf(28, 28), WidgetLogic.fillRowExtraPaddingDp(296, mixed, commute = true))
        // 高度不足／冇收藏行／未知高度 → 全部 0，唔會強行加大
        assertEquals(listOf(0, 0, 0), WidgetLogic.fillRowExtraPaddingDp(200, List(3) { 70.7f }, commute = true))
        assertEquals(emptyList<Int>(), WidgetLogic.fillRowExtraPaddingDp(296, emptyList(), commute = true))
        assertEquals(listOf(0, 0), WidgetLogic.fillRowExtraPaddingDp(0, twoEtaRows, commute = true))
        // 系統字體放大 1.3 倍：實際行高（90.71dp），填滿量相應減少
        val bigRow = listOf(
            WidgetLogic.favoriteRowHeightDp(1.3f, hasSecondaryEta = true),
            WidgetLogic.favoriteRowHeightDp(1.3f, hasSecondaryEta = true)
        )
        assertEquals(90.71f, bigRow[0], 0.01f)
        assertEquals(listOf(0, 0), WidgetLogic.fillRowExtraPaddingDp(296, bigRow, commute = true, fontScale = 1.3f))
        assertEquals(listOf(6, 6), WidgetLogic.fillRowExtraPaddingDp(330, bigRow, commute = true, fontScale = 1.3f))
    }

    @Test fun textEmEstimatesCjkAndAsciiWidths() {
        assertEquals(11f, WidgetLogic.textEm("需唔需要幫你搵下一班？"), 0.01f)
        assertEquals(5f, WidgetLogic.textEm("上到車未？"), 0.01f)
        assertEquals(2.7f, WidgetLogic.textEm("13:24"), 0.01f)   // 4 個數字 0.60em ＋ 冒號 0.30em
        assertEquals(0.28f, WidgetLogic.textEm(" "), 0.01f)
        assertEquals(0f, WidgetLogic.textEm(""), 0.01f)
    }

    @Test fun fitTextSpShrinksHeadlineOnlyWhenNeeded() {
        val sizes = floatArrayOf(26f, 24f, 22f, 20f, 18f)
        // 5 字短標題喺窄格都保持 26sp
        assertEquals(26f, WidgetLogic.fitTextSp("上到車未？", 200f, sizes, 1f, -0.02f), 0.01f)
        // 11 字長標題：300dp 用返 26sp；240dp 縮到 22sp；190dp 連 18sp 都超闊就回傳最細 18sp
        assertEquals(26f, WidgetLogic.fitTextSp("需唔需要幫你搵下一班？", 300f, sizes, 1f, -0.02f), 0.01f)
        assertEquals(22f, WidgetLogic.fitTextSp("需唔需要幫你搵下一班？", 240f, sizes, 1f, -0.02f), 0.01f)
        assertEquals(18f, WidgetLogic.fitTextSp("需唔需要幫你搵下一班？", 190f, sizes, 1f, -0.02f), 0.01f)
        // 260dp：11 字 × (1 − 0.02) × 24sp = 258.7dp 啱啱好；如果冇 letterSpacing −0.02 就要縮到 22sp
        assertEquals(24f, WidgetLogic.fitTextSp("需唔需要幫你搵下一班？", 260f, sizes, 1f, -0.02f), 0.01f)
        assertEquals(22f, WidgetLogic.fitTextSp("需唔需要幫你搵下一班？", 260f, sizes, 1f, 0f), 0.01f)
    }

    @Test fun fitTextSpRespectsFontScaleAndCommuteSub() {
        val subSizes = floatArrayOf(14.5f, 13.5f, 12.5f, 11.5f, 10.5f, 9.5f)
        val longSub = "23:43 前到 和豐工業中心 · 打磚坪街68號"
        // 4 欄小工具右欄有 ETA 時左欄淨約 190–200dp：14.5sp 會截尾，所以縮到 10.5sp
        assertEquals(10.5f, WidgetLogic.fitTextSp(longSub, 199f, subSizes, 1f, 0.012f), 0.01f)
        // 闊啲（右欄隱藏／大格）就唔使縮咁多
        assertEquals(13.5f, WidgetLogic.fitTextSp(longSub, 260f, subSizes, 1f, 0.012f), 0.01f)
        // 系統字體放大 1.3 倍：同一個 sp 實際闊 1.3 倍，要再縮多級
        assertEquals(10.5f, WidgetLogic.fitTextSp(longSub, 260f, subSizes, 1.3f, 0.012f), 0.01f)
        // 未知闊度（<= 0）或空字串：保持原本最大字級
        assertEquals(14.5f, WidgetLogic.fitTextSp(longSub, 0f, subSizes, 1f, 0.012f), 0.01f)
        assertEquals(14.5f, WidgetLogic.fitTextSp("", 100f, subSizes, 1f, 0.012f), 0.01f)
    }

    @Test fun fitTextSpFitsBoardingFootnoteAndNoAltSub() {
        val footSizes = floatArrayOf(11.5f, 11f, 10.5f, 10f, 9.5f, 9f, 8.5f)
        val noaltSizes = floatArrayOf(13f, 12.5f, 12f, 11.5f, 11f, 10.5f, 10f, 9.5f)
        val foot = "60 秒內無回覆會自動關閉，並當作趕上"
        val longFoot = "同時搵同線下一班＋附近最快到公司；60 秒無回覆自動開始"
        val noalt = "同線下一班同附近站都冇趕得切嘅班次"
        // 預設 4 欄約 276dp：短提示用最大 11.5sp，長提示要縮到 10sp；窄格再縮一至兩級
        assertEquals(11.5f, WidgetLogic.fitTextSp(foot, 276f, footSizes, 1f), 0.01f)
        assertEquals(10.5f, WidgetLogic.fitTextSp(foot, 190f, footSizes, 1f), 0.01f)
        assertEquals(10f, WidgetLogic.fitTextSp(longFoot, 276f, footSizes, 1f), 0.01f)
        assertEquals(8.5f, WidgetLogic.fitTextSp(longFoot, 220f, footSizes, 1f), 0.01f)
        // 「搵唔到」副標題：闊格 13sp，窄格 11sp；系統字體放大 1.3 倍會再降級
        assertEquals(13f, WidgetLogic.fitTextSp(noalt, 276f, noaltSizes, 1f), 0.01f)
        assertEquals(11f, WidgetLogic.fitTextSp(noalt, 190f, noaltSizes, 1f), 0.01f)
        assertEquals(12f, WidgetLogic.fitTextSp(noalt, 276f, noaltSizes, 1.3f), 0.01f)
    }

    @Test fun rowRemarkHidesScheduledLabelForNextBusLine() {
        // v2.12.49：到站時間下方只顯示「次班 N 分」，預定班次唔再顯示喺嗰一行（標題列仍會寫「預定班次／含預定班次」）
        assertEquals("", WidgetLogic.rowRemark("原定班次", scheduled = true))
        assertEquals("", WidgetLogic.rowRemark("預定班次", scheduled = true))
        assertEquals("", WidgetLogic.rowRemark("未開出", scheduled = true))
        // 即使 scheduled flag 缺失，官方文字本身係預定班次都唔會顯示到站時間下方
        assertEquals("", WidgetLogic.rowRemark("原定班次", scheduled = false))
        assertEquals("", WidgetLogic.rowRemark("Scheduled", scheduled = false))
        // 行車受阻／暫停／停止等實質營運備註照保留
        assertEquals("行車受阻", WidgetLogic.rowRemark("行車受阻", scheduled = false))
        assertEquals("暫停服務", WidgetLogic.rowRemark("暫停服務", scheduled = false))
        assertEquals("停止服務", WidgetLogic.rowRemark("停止服務", scheduled = false))
        // 其他官方短備註維持原文（最多 5 字）
        assertEquals("特別班次", WidgetLogic.rowRemark("特別班次", scheduled = false))
        assertEquals("", WidgetLogic.rowRemark("", scheduled = false))
    }

    @Test fun spaciousRowTypographyFitsAllStates() {
        // v2.12.45：所有狀態共用同一寬鬆收藏行（站名最多 25sp、方向 16sp、路線牌 56×50dp、ETA 40sp），
        // 按實際右欄 ETA 闊度預留後，寬格 4 欄（334dp）兩條收藏都保持 25sp，唔會被截字；
        // 涵蓋「即將／N 分」、「次班 N 分」、「—／備註」等所有狀態文字。
        val stopSizes = floatArrayOf(25f, 24f, 23f, 22f, 21f, 20f, 19f, 18f, 17f, 16f, 15f, 14f, 13f, 12f, 11f, 10f)
        val destSizes = floatArrayOf(16f, 15.5f, 15f, 14.5f, 14f, 13.5f, 13f, 12.5f, 12f, 11.5f, 11f, 10.5f, 10f)
        val eta1 = WidgetLogic.spaciousEtaColumnWidthDp("12", true, "次班 27 分", null, 1f, "分")
        assertEquals(79.54f, eta1, 0.01f)
        val mid1 = WidgetLogic.favoriteTextWidthDp(334f, WidgetLogic.SPACIOUS_CHIP_WIDTH_DP, eta1)
        assertEquals(181.46f, mid1, 0.01f)
        assertEquals(25f, WidgetLogic.fitTextSp("戴麟趾夫人診所", mid1, stopSizes), 0.01f)
        val toWidth = WidgetLogic.textEm("往") * 13f + 5f
        assertEquals(16f, WidgetLogic.fitTextSp("石籬(循環線)", mid1 - toWidth, destSizes, 1f, 0.012f), 0.01f)

        val eta2 = WidgetLogic.spaciousEtaColumnWidthDp("即將", false, "次班 11 分", null, 1f, "分")
        assertEquals(81f, eta2, 0.01f)
        val mid2Wide = WidgetLogic.favoriteTextWidthDp(334f, WidgetLogic.SPACIOUS_CHIP_WIDTH_DP, eta2)
        assertEquals(25f, WidgetLogic.fitTextSp("葵涌屏麗徑", mid2Wide, stopSizes), 0.01f)
        // 窄格（300dp 內容闊度）：7 字站名自動縮到 20sp，12 字長站名縮到 12sp，都唔會被 ellipsize 截走
        val mid2Narrow = WidgetLogic.favoriteTextWidthDp(300f, WidgetLogic.SPACIOUS_CHIP_WIDTH_DP, eta2)
        assertEquals(146f, mid2Narrow, 0.01f)
        assertEquals(20f, WidgetLogic.fitTextSp("戴麟趾夫人診所", mid2Narrow, stopSizes), 0.01f)
        assertEquals(12f, WidgetLogic.fitTextSp("香港仔隧道轉車站往銅鑼灣", mid2Narrow, stopSizes), 0.01f)
        // 系統字體放大 1.3 倍：右欄預留同步變闊，唔會同站名重疊
        val etaScaled = WidgetLogic.spaciousEtaColumnWidthDp("即將", false, "次班 11 分", null, 1.3f, "分")
        assertEquals(105f, etaScaled, 0.01f)
        // 營運備註（例如「行車受阻」）都比主班／次班窄；保留字級唔會反過來擠壓站名
        val etaLabel = WidgetLogic.spaciousEtaColumnWidthDp("—", false, null, "行車受阻", 1f, "分")
        assertEquals(55f, etaLabel, 0.01f)
    }
}
