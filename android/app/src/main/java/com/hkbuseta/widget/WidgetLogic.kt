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

    fun verdictForMargin(margin: Int): String = when {
        margin >= 2 -> "ok"
        margin >= 0 -> "tight"
        else -> "miss"
    }

    /**
     * 收藏行「到站時間下方」備註。
     * v2.12.49：官方預定／原定／未開出班次唔再佔用到站時間下方一行（該行只留畀「次班 N 分」）；
     * 預定標記仍然由標題列「預定班次／含預定班次」如實顯示，唔會扮成實時 GPS。
     * 行車受阻／暫停／停止等實質營運備註照保留（只喺冇次班可顯示時先出現）。
     */
    fun rowRemark(raw: String, scheduled: Boolean = false): String {
        val r = raw.trim()
        if (r.contains("受阻")) return "行車受阻"
        if (r.contains("暫停")) return "暫停服務"
        if (r.contains("停止") || r.contains("收班")) return "停止服務"
        if (scheduled || EtaClient.isScheduledRemark(r)) return ""
        if (r.isBlank()) return ""
        return r.take(5)
    }

    data class ScheduledSummary(val total: Int, val scheduled: Int) {
        val allScheduled: Boolean get() = total > 0 && scheduled == total
        val anyScheduled: Boolean get() = scheduled > 0
    }

    /** 目前實際仍有效、會顯示出嚟嘅班次入面，有幾多係官方預定班次。 */
    fun rowScheduledSummary(d: WidgetDisplay, now: Long): ScheduledSummary {
        var total = 0
        var sched = 0
        val firstLive = if (d.eta1At != null) liveMinutes(d.eta1At, d.eta1, now) != null else d.eta1 != null
        if (firstLive) {
            total++
            if (d.scheduled1) sched++
        }
        val secondLive = if (d.eta2At != null) liveMinutes(d.eta2At, d.eta2, now) != null else d.eta2 != null
        if (secondLive) {
            total++
            if (d.scheduled2) sched++
        }
        return ScheduledSummary(total, sched)
    }

    /**
     * 冇出門教練時按實際版式高度計行數：固定標題區約 34dp＋每行寬鬆比例 70.7dp
     * （v2.12.45 所有狀態：到站數字 40sp＋次班 16.5sp／路線牌 50dp）＋2dp 安全距離。
     * 107dp→1 行、178dp→2 行、249dp→3 行、319dp→4 行、390dp→5 行。
     */
    fun rowsForHeight(heightDp: Int, fontScale: Float = 1f): Int {
        if (heightDp <= 0) return 0
        val row = favoriteRowHeightDp(fontScale)
        val usable = heightDp - noCommuteFixedHeightDp(fontScale) - FILL_SAFETY_DP
        if (usable < row) return 0
        return (usable / row).toInt().coerceIn(0, MAX_ROWS)
    }

    /* 小工具實際版式高度（dp，fontScale=1 對照實機截圖量度）。
       出門教練固定區＝卡片上下 12＋標題列 max(22, 17.6×字級)＋出門教練行（超粗判斷字 46sp/細字 15sp）≈ 112dp；
       收藏行採 v2.12.45 所有狀態共用嘅寬鬆比例：上下 4dp 留白＋max(路線牌 50dp, 中間站名 25sp/方向 16sp, 右側 ETA 欄)。
       右側 ETA 大字 40sp，有「次班 N 分」14.5／16.5／14.5sp 第二行時約 70.7dp；冇第二行時約 54.4dp。
       Launcher 實際高度有機會同 options 差幾 dp，所以計算容量／填滿時預留 FILL_SAFETY_DP（v2.12.45 校準為 2dp，
       令 4×2 110dp 仍可顯示 1 行、4×3 296dp（有出門教練）顯示 2 行）。 */
    const val FILL_SAFETY_DP = 2f

    /** 小工具所有版式量度同 fitTextSp 共用嘅系統字體縮放上限（系統 2.0x／3.0x 都夾到 1.6x，避免行高不足截字）。 */
    fun widgetFontScale(fontScale: Float): Float = fontScale.coerceIn(0.85f, 1.6f)
    private fun safeFontScale(fontScale: Float): Float = widgetFontScale(fontScale)

    fun commuteFixedHeightDp(fontScale: Float): Float {
        val s = safeFontScale(fontScale)
        return 18f + maxOf(22f, 17.6f * s) + 72f * s
    }

    fun noCommuteFixedHeightDp(fontScale: Float): Float {
        val s = safeFontScale(fontScale)
        return 12f + maxOf(22f, 17.6f * s)
    }

    /** 收藏行實際高度（dp，v2.12.45 寬鬆比例）：預設用最保守嘅「有第二班 ETA」情況計容量，避免裁切。 */
    fun favoriteRowHeightDp(
        fontScale: Float,
        hasSecondaryEta: Boolean = true,
        hasEtaLabel: Boolean = false
    ): Float {
        val s = safeFontScale(fontScale)
        val centerText = 50.4f * s          // 站名 25sp＋2dp＋方向 16sp
        val etaNum = 47.2f * s              // 到站大字 40sp（includeFontPadding=false）
        val etaExtra = when {
            hasSecondaryEta -> 19.5f * s    // 次班 16.5sp
            hasEtaLabel -> 16.2f * s        // 營運備註 13.5sp
            else -> 0f
        }
        return 4f + maxOf(50f, centerText, etaNum + etaExtra)
    }

    fun footerHeightDp(fontScale: Float): Float {
        val s = safeFontScale(fontScale)
        return 2f + 13f * s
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
     * 固定區約 112dp，每行收藏按 v2.12.45 寬鬆比例（有「次班 N 分」第二行）約 70.7dp，再預留 2dp 安全距離。
     * 185dp → 1 行、256dp → 2 行、327dp → 3 行、397dp → 4 行、468dp → 5 行；110dp／180dp → 0 行。
     * 4×3 常用 296dp 維持 2 行，唔會裁切放大後嘅收藏行。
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

    /**
     * v2.12.45：所有小組件狀態（非通勤日、趕得上／等 N 分鐘／偏緊／趕唔上、上班中、
     * 下班第一班、上車確認／補救卡、載入／錯誤等）收藏行統一用同一套更寬鬆嘅閱讀比例；
     * 出門教練超大標題完全不變。路線牌、站名、方向、到站數字同次班字級會放大；
     * 實際字級再按闊度用 fitTextSp 動態揀，確保長站名都唔會被 ellipsize 截字。
     */
    const val SPACIOUS_CHIP_WIDTH_DP = 56f
    const val SPACIOUS_CHIP_HEIGHT_DP = 50f
    const val SPACIOUS_ETA_NUM_SP = 40f
    const val SPACIOUS_ETA_UNIT_SP = 17.5f
    const val SPACIOUS_ETA_LABEL_SP = 13.5f
    const val SPACIOUS_NEXT_LABEL_SP = 14.5f
    const val SPACIOUS_NEXT_NUM_SP = 16.5f
    const val SPACIOUS_NEXT_UNIT_SP = 14.5f

    /** 收藏行中間文字可用闊度（dp）：已扣路線牌、左距 9dp、ETA 欄左距 6dp、右欄闊度同 2dp 安全距離。 */
    fun favoriteTextWidthDp(contentWidthDp: Float, chipWidthDp: Float, etaColumnWidthDp: Float): Float {
        return (contentWidthDp - chipWidthDp - 9f - 6f - etaColumnWidthDp - 2f).coerceAtLeast(40f)
    }

    /**
     * 估算所有狀態共用嘅寬鬆收藏行右側 ETA 欄闊度（dp），畀左側站名／方向預留實際闊度：
     * 主班 40sp（連 17.5sp「分」）、次班 14.5／16.5／14.5sp 混合字級、備註 13.5sp。
     */
    fun spaciousEtaColumnWidthDp(
        primaryText: String,
        primaryUnitVisible: Boolean,
        nextText: String?,
        labelText: String?,
        fontScale: Float = 1f,
        unitText: String = "分"
    ): Float {
        val s = fontScale.coerceIn(0.5f, 3f)
        val primaryW = textEm(primaryText) * SPACIOUS_ETA_NUM_SP * s +
            if (primaryUnitVisible) 2f + textEm(unitText) * SPACIOUS_ETA_UNIT_SP * s else 0f
        val nextW = if (nextText.isNullOrBlank()) 0f else textEm(nextText) * SPACIOUS_NEXT_NUM_SP * s
        val labelW = if (labelText.isNullOrBlank()) 0f else textEm(labelText) * SPACIOUS_ETA_LABEL_SP * s
        return (maxOf(primaryW, nextW, labelW) + 1f).coerceAtLeast(0f)
    }

    /**
     * v2.12.39：估算文字闊度（em）——用嚟喺窄小工具動態揀字級，寧願細一級都唔好被 ellipsize 截走字。
     * 中文字／全形標點／省略號 1.0em；數字 0.60em；大寫 0.66em、細寫 0.55em；空格 0.28em。
     * 估算會偏保守（估闊少少），確保揀到嘅字級唔會超出實際可用闊度。
     */
    fun textEm(text: String): Float {
        var em = 0f
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            em += charEm(cp)
            i += Character.charCount(cp)
        }
        return em
    }

    private fun charEm(cp: Int): Float = when {
        cp == ' '.code -> 0.28f
        cp in 0x30..0x39 -> 0.60f                                  // 0-9
        cp == ':'.code || cp == '.'.code || cp == ','.code || cp == ';'.code ||
            cp == '!'.code || cp == '|'.code || cp == '\''.code -> 0.30f
        cp == '-'.code || cp == '('.code || cp == ')'.code || cp == '/'.code -> 0.38f
        cp in 0x41..0x5A -> 0.66f                                  // A-Z
        cp in 0x61..0x7A -> 0.55f                                  // a-z
        cp < 0x80 -> 0.55f                                         // 其他 ASCII（% @ # & 等）
        cp == 0x00B7 || cp == 0x2022 -> 0.40f                      // · •
        cp == 0x2026 || cp == 0x2014 -> 1.0f                       // … —
        cp in 0x2E80..0xA4CF -> 1.0f                               // CJK 部首／假名／注音／漢字
        cp in 0xAC00..0xD7AF -> 1.0f                               // 諺文
        cp in 0xF900..0xFAFF -> 1.0f                               // 相容漢字
        cp in 0xFE30..0xFE4F -> 1.0f                               // 相容標點
        cp in 0xFF00..0xFFEF -> 1.0f                               // 全形
        cp in 0x20000..0x3FFFF -> 1.0f                             // 擴展漢字
        cp in 0x2010..0x2BFF -> 0.90f                              // 引號、箭嘴、圈號、技術符號
        else -> 0.68f                                              // 拉丁擴充、希臘、西里爾等
    }

    /**
     * v2.12.39：由大到細揀第一個「估算闊度 ≤ maxWidthDp」嘅字級；全部超闊就回傳最細嗰個。
     * sp × fontScale = 實際渲染 dp 闊度（同 TextView.setTextSize(SP) 一致）；letterSpacing 逐字加減。
     */
    fun fitTextSp(
        text: String,
        maxWidthDp: Float,
        sizesSp: FloatArray,
        fontScale: Float = 1f,
        letterSpacing: Float = 0f
    ): Float {
        if (sizesSp.isEmpty()) return 0f
        if (maxWidthDp <= 0f || text.isEmpty()) return sizesSp[0]
        val scale = fontScale.coerceIn(0.5f, 3f)
        val em = (textEm(text) + letterSpacing * text.length).coerceAtLeast(0.1f)
        for (sp in sizesSp) {
            if (em * sp * scale <= maxWidthDp) return sp
        }
        return sizesSp[sizesSp.size - 1]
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
