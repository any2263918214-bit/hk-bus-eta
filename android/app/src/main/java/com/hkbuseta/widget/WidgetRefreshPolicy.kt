package com.hkbuseta.widget

/**
 * 小工具刷新策略的純計算，方便 JVM 單元測試。
 */
internal object WidgetRefreshPolicy {
    const val MINUTE_MS = 60_000L
    const val DUPLICATE_SCREEN_EVENT_MS = 3_000L
    const val TICK_OFFSET_MS = 300L

    /** 下一個牆鐘分鐘邊界之後少少，避開剛好在邊界搶先執行。 */
    fun nextMinuteTick(now: Long): Long =
        now - (now % MINUTE_MS) + MINUTE_MS + TICK_OFFSET_MS

    fun shouldRefresh(interactive: Boolean, hasWidgets: Boolean): Boolean =
        interactive && hasWidgets

    /** 牆鐘分鐘編號：alarm 同 ACTION_TIME_TICK 去重用，跨分鐘一定要算新一分鐘。 */
    fun minuteBucket(now: Long): Long = now / MINUTE_MS
}