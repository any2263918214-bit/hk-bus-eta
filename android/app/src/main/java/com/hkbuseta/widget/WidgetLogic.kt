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
     * Android 4×2/4×3/4×4/4×5 的實際高度約 110/180/250/320dp。
     * 每行實際約 52–60dp（含字體放大），所以閾值留安全距離，寧願少一行都唔好裁切。
     */
    fun rowsForHeight(heightDp: Int): Int = when {
        heightDp < 160 -> 1
        heightDp < 240 -> 2
        heightDp < 305 -> 3
        heightDp < 370 -> 4
        else -> 5
    }

    /** 頂部「出門教練」嗰行實際高度約 76dp（v2.12.2 再放大到站時間後同 widget_home.xml 預留）。 */
    const val COMMUTE_BLOCK_DP = 76

    /**
     * 開咗「顯示出門教練」時，要先扣咗頂部嗰行嘅高度，再用同一套門檻計收藏行數。
     * 扣完唔夠 60dp（例如 4×2 嘅 110dp 小工具）就一行收藏都唔放，只顯示出門教練，
     * 免得收藏行被裁切。180dp → 1 行、250dp → 2 行、320dp → 3 行、450dp → 5 行。
     */
    fun rowsForHeightWithCommute(heightDp: Int): Int {
        val rest = heightDp - COMMUTE_BLOCK_DP
        return if (rest < 60) 0 else rowsForHeight(rest)
    }

    /** 按小工具實際高度與使用者上限計顯示行數；高度未知時用上限或預設（3 行，有出門教練就 2 行）。 */
    fun rowsForWidget(maxRows: Int?, heightDp: Int?, commute: Boolean = false): Int {
        val limit = if (maxRows != null && maxRows in 1..MAX_ROWS) maxRows else 0
        if (heightDp != null && heightDp > 0) {
            val byHeight = if (commute) rowsForHeightWithCommute(heightDp) else rowsForHeight(heightDp)
            return if (limit in 1..MAX_ROWS) minOf(byHeight, limit) else byHeight
        }
        return if (limit in 1..MAX_ROWS) limit else if (commute) 2 else minOf(3, MAX_ROWS)
    }
}
