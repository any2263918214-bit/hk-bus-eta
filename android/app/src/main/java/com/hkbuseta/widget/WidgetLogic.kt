package com.hkbuseta.widget

/**
 * 小工具純計算邏輯：不依賴 Android Framework，方便 JVM 單元測試。
 * 規則與網頁版及 WidgetUpdateWorker 一致：預留 2 分鐘以上才算「趕得上」。
 */
internal object WidgetLogic {
    const val MAX_ROWS = 5

    /** 有絕對到站時間就用它計剩餘分鐘；已過站超過 1 分鐘視為冇班次；舊快照退回儲存分鐘數。 */
    fun liveMinutes(etaAt: Long?, fallback: Int?, now: Long): Int? {
        if (etaAt != null) {
            if (now > etaAt + 60_000L) return null
            val m = ((etaAt - now) / 60_000L).toInt()
            return if (m < 0) 0 else m
        }
        return fallback
    }

    /** 距離到站還有幾多分鐘（更新快照時用）；已過站夾到 0。 */
    fun minsUntil(at: Long?, now: Long): Int? {
        if (at == null) return null
        val m = ((at - now) / 60_000L).toInt()
        return if (m < 0) 0 else m
    }

    /** 第一班有效就做主 ETA、第二班做「下班」；第一班過站就將第二班提升做主 ETA。 */
    fun promoteEtas(eta1Live: Int?, eta2Live: Int?): Pair<Int?, Int?> = when {
        eta1Live != null -> eta1Live to eta2Live
        eta2Live != null -> eta2Live to null
        else -> null to null
    }

    fun verdictForMargin(margin: Int): String = when {
        margin >= 2 -> "ok"
        margin >= 0 -> "tight"
        else -> "miss"
    }

    fun liveVerdict(walkMin: Int?, etaMin: Int): String {
        if (walkMin == null) return "noloc"
        return verdictForMargin(etaMin - walkMin)
    }

    /**
     * 冇出門教練時按實際版式高度計行數：
     * 固定標題區＝卡片上下 12dp＋標題列 max(22dp, 20sp×字級)；
     * 每行＝上下 margin 4dp＋內距 8dp＋max(路線牌 38dp, 站名 17sp＋副標 12sp, 右側 30sp ETA＋12sp 次班)。
     * fontScale=1：固定區 34dp、有次班 ETA 嘅行 69.7dp、冇次班 52.5dp；另預留 6dp 安全距離。
     * 110dp→1 行、180dp→2 行、250dp→3 行、319dp→4 行、389dp→5 行。
     */
    fun rowsForHeight(heightDp: Int, fontScale: Float = 1f): Int {
        if (heightDp <= 0) return 0
        val row = favoriteRowHeightDp(fontScale)
        val usable = heightDp - noCommuteFixedHeightDp(fontScale) - FILL_SAFETY_DP
        if (usable < row) return 0
        return (usable / row).toInt().coerceIn(0, MAX_ROWS)
    }

    /* v2.12.12：小工具實際版式高度（dp，fontScale=1 對照新排版）。
       卡片上下 12dp＋標題列 max(22dp, 20×字級)；
       收藏行＝上下 margin 4dp＋內距 8dp（上4下4）＋max(路線牌 38dp, 站名/副標, 右側 ETA 30sp＋次班 12sp)；
       出門教練固定區＝標題區＋出門教練區 padding 6dp＋最保守右側 ETA 欄（30sp 數字＋12sp 到站鐘數）≈ 97.7dp。
       Launcher 實際高度有機會同 options 差幾 dp，所以計算容量／填滿時都預留 FILL_SAFETY_DP。 */
    const val FILL_SAFETY_DP = 6f

    // 以 includeFontPadding=false 嘅保守行高係數（sp × 1.35）
    private const val LINE_FACTOR = 1.35f

    private fun safeFontScale(fontScale: Float): Float = fontScale.coerceIn(0.85f, 1.6f)

    private fun commuteBlockHeightDp(s: Float): Float {
        // paddingTop 3 + paddingBottom 3 + 右側 ETA 欄（30sp 數字＋1dp＋12sp 到站鐘數）
        return 6f + LINE_FACTOR * 30f * s + 1f + LINE_FACTOR * 12f * s
    }

    fun commuteFixedHeightDp(fontScale: Float): Float {
        val s = safeFontScale(fontScale)
        return noCommuteFixedHeightDp(s) + commuteBlockHeightDp(s)
    }

    fun noCommuteFixedHeightDp(fontScale: Float): Float {
        val s = safeFontScale(fontScale)
        // 卡片上下 padding 12dp＋標題列（刷新掣 22dp / 15sp 標題 ×1.35）
        return 12f + maxOf(22f, LINE_FACTOR * 15f * s)
    }

    /** 收藏行實際高度（dp）：預設用最保守嘅「有次班 ETA」情況計容量，避免裁切。 */
    fun favoriteRowHeightDp(
        fontScale: Float,
        hasSecondaryEta: Boolean = true,
        hasEtaLabel: Boolean = false
    ): Float {
        val s = safeFontScale(fontScale)
        // 中間欄：站名 17sp＋margin 2dp＋「往 目的地」12sp
        val centerText = LINE_FACTOR * 17f * s + 2f + LINE_FACTOR * 12f * s
        // 右欄：倒數字 30sp＋次班 12sp（marginTop 1dp）或特殊狀態字 12sp
        val etaNum = LINE_FACTOR * 30f * s
        val etaExtra = when {
            hasSecondaryEta -> 1f + LINE_FACTOR * 12f * s
            hasEtaLabel -> LINE_FACTOR * 12f * s
            else -> 0f
        }
        return 12f + maxOf(38f, centerText, etaNum + etaExtra)
    }

    fun footerHeightDp(fontScale: Float): Float {
        val s = safeFontScale(fontScale)
        return 1f + LINE_FACTOR * 11f * s
    }

    /** 相對於 OPTION_APPWIDGET_MIN_HEIGHT／MAX_HEIGHT：直屏高度用 maxHeight，橫屏高度用 minHeight。 */
    fun widgetHeightDp(minHeightDp: Int, maxHeightDp: Int, landscape: Boolean): Int {
        val minH = if (minHeightDp > 0) minHeightDp else 0
        val maxH = if (maxHeightDp > 0) maxHeightDp else 0
        val preferred = if (landscape) minH else maxH
        return when {
            preferred > 0 -> preferred
            minH > 0 -> minH
            maxH > 0 -> maxH
            else -> 0
        }
    }

    /**
     * 開咗「顯示出門教練」時按實際量度高度計收藏行數：
     * v2.12.12：固定區約 97.7dp（上班中收成一行、無 46sp 大字），每行最保守約 69.7dp，再預留 6dp 安全距離。
     * 174dp → 1 行、244dp → 2 行、313dp → 3 行、383dp → 4 行、453dp → 5 行；110dp → 0 行。
     */
    fun rowsForHeightWithCommute(heightDp: Int, fontScale: Float = 1f): Int {
        if (heightDp <= 0) return 0
        val row = favoriteRowHeightDp(fontScale)
        val usable = heightDp - commuteFixedHeightDp(fontScale) - FILL_SAFETY_DP
        if (usable < row) return 0
        return (usable / row).toInt().coerceIn(0, MAX_ROWS)
    }

    /**
     * v2.12.10 方案 A：小工具格位通常高過實際內容（例如 4×3 格只有 2 條收藏）。
     * 按每條已顯示收藏行嘅實際基礎高度（有冇第二班 ETA／狀態字）計出多出高度，
     * 平均分配到各行嘅上下 padding，令白卡填滿格位、消除底部空白；
     * 高度不足或冇收藏行時回傳全 0，唔會犧牲原有行數或裁切內容。
     */
    fun fillRowExtraPaddingDp(
        heightDp: Int,
        rowBaseHeightsDp: List<Float>,
        commute: Boolean,
        footerVisible: Boolean = false,
        fontScale: Float = 1f
    ): List<Int> {
        if (heightDp <= 0 || rowBaseHeightsDp.isEmpty()) return List(rowBaseHeightsDp.size) { 0 }
        val fixed = if (commute) commuteFixedHeightDp(fontScale) else noCommuteFixedHeightDp(fontScale)
        val footer = if (footerVisible) footerHeightDp(fontScale) else 0f
        val spare = heightDp - fixed - rowBaseHeightsDp.sum() - footer - FILL_SAFETY_DP
        if (spare <= 0f) return List(rowBaseHeightsDp.size) { 0 }
        val perRow = (spare / rowBaseHeightsDp.size).toInt().coerceAtLeast(0)
        return List(rowBaseHeightsDp.size) { perRow }
    }

    /** 按小工具實際高度與使用者上限計顯示行數；高度未知時用上限或預設（3 行，有出門教練就 2 行）。 */
    fun rowsForWidget(maxRows: Int?, heightDp: Int?, commute: Boolean = false, fontScale: Float = 1f): Int {
        val limit = if (maxRows != null && maxRows in 1..MAX_ROWS) maxRows else 0
        if (heightDp != null && heightDp > 0) {
            val byHeight = if (commute) rowsForHeightWithCommute(heightDp, fontScale) else rowsForHeight(heightDp, fontScale)
            return if (limit in 1..MAX_ROWS) minOf(byHeight, limit) else byHeight
        }
        return if (limit in 1..MAX_ROWS) limit else if (commute) 2 else minOf(3, MAX_ROWS)
    }
}
