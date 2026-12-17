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

    fun liveVerdict(walkMin: Int?, etaMin: Int): String {
        if (walkMin == null) return "noloc"
        return verdictForMargin(etaMin - walkMin)
    }

    fun rowsForHeight(heightDp: Int): Int = when {
        heightDp < 120 -> 1
        heightDp < 205 -> 2
        heightDp < 275 -> 3
        heightDp < 345 -> 4
        else -> 5
    }

    /** 按小工具實際高度與使用者上限計顯示行數；高度未知時用上限或預設 3 行。 */
    fun rowsForWidget(maxRows: Int?, heightDp: Int?): Int {
        val limit = if (maxRows != null && maxRows in 1..MAX_ROWS) maxRows else 0
        if (heightDp != null && heightDp > 0) {
            val byHeight = rowsForHeight(heightDp)
            return if (limit in 1..MAX_ROWS) minOf(byHeight, limit) else byHeight
        }
        return if (limit in 1..MAX_ROWS) limit else minOf(3, MAX_ROWS)
    }

    /** 自動行數模式：有 2 個以上收藏至少顯示 2 行，避免高度估算過低只顯示 1 個。 */
    fun autoRows(configMaxRows: Int?, configIsNull: Boolean): Boolean {
        return configIsNull || configMaxRows == null || configMaxRows == 0
    }
}
