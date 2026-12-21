package com.hkbuseta.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 把收藏同小工具快照畫成 RemoteViews。
 * 深色煙熏毛玻璃卡片、大號路線公司色牌、粗體方向、藍色到站時間；
 * 保留「次班 N 分」第二班資訊與更新時間，唔顯示步行距離文字。
 */
object WidgetRenderer {
    private const val MAX_ROWS = WidgetLogic.MAX_ROWS
    // v2.12.39：動態字級——窄小工具寧願細一級都唔好被 ellipsize 截字
    private val BOARDING_HEADLINE_SP = floatArrayOf(26f, 24f, 22f, 20f, 18f)
    private val BOARDING_SEARCH_HEADLINE_SP = floatArrayOf(22f, 20f, 18f, 16f)
    private val BOARDING_DONE_HEADLINE_SP = floatArrayOf(30f, 28f, 26f, 24f, 22f)
    private val BOARDING_SUB_SP = floatArrayOf(12f, 11f, 10.5f, 10f, 9.5f)
    // v2.12.42：上車卡底部提示同「搵唔到」副標題都按實際闊度動態揀字級
    private val BOARDING_FOOTNOTE_SP = floatArrayOf(11.5f, 11f, 10.5f, 10f, 9.5f, 9f, 8.5f)
    private val BOARDING_NOALT_SUB_SP = floatArrayOf(13f, 12.5f, 12f, 11.5f, 11f, 10.5f, 10f, 9.5f)
    private const val BOARDING_COUNTDOWN_RESERVE_DP = 46f
    // v2.12.43：長目的地／替代班次／上車站名接動態字級，避免 ellipsize 截字
    private val BOARDING_PRIMARY_LINE2_SP = floatArrayOf(16f, 15f, 14f, 13f, 12f, 11f, 10f, 9.5f, 8.5f)
    private val BOARDING_SECONDARY_SP = floatArrayOf(10.5f, 10f, 9.5f, 9f, 8.5f, 8f)
    private val BOARDING_CTX_STOP_SP = floatArrayOf(13f, 12.5f, 12f, 11.5f, 11f, 10.5f, 10f, 9.5f, 9f, 8.5f)
    private val BOARDING_CTX_DIR_SP = floatArrayOf(10f, 9.5f, 9f, 8.5f, 8f)
    private const val BOARDING_CTX_BADGE_RESERVE_DP = 72f
    private const val BOARDING_PRIMARY_RIGHT_RESERVE_DP = 58f
    private val COMMUTE_SUB_SP = floatArrayOf(14.5f, 13.5f, 12.5f, 11.5f, 10.5f, 9.5f)
    // v2.12.45：所有狀態共用寬鬆收藏行（超大標題不變），長文字按可用闊度逐級縮字
    private val SPACIOUS_CHIP_SP = floatArrayOf(23.5f, 22.5f, 21.5f, 20.5f, 19.5f, 18.5f, 17.5f, 16.5f, 15.5f, 14.5f, 13.5f)
    private val SPACIOUS_STOP_SP = floatArrayOf(25f, 24f, 23f, 22f, 21f, 20f, 19f, 18f, 17f, 16f, 15f, 14f, 13f, 12f, 11f, 10f)
    private val SPACIOUS_DEST_SP = floatArrayOf(16f, 15.5f, 15f, 14.5f, 14f, 13.5f, 13f, 12.5f, 12f, 11.5f, 11f, 10.5f, 10f)
    private const val SPACIOUS_TO_SP = 13f
    private const val DEFAULT_WIDGET_WIDTH_DP = 300f
    private const val WIDGET_CARD_H_PADDING_DP = 24f
    private const val TEXT_FIT_SAFETY_DP = 4f
    private val ROW_IDS = intArrayOf(
        R.id.row1, R.id.row2, R.id.row3, R.id.row4, R.id.row5
    )
    private val CHIP_IDS = intArrayOf(
        R.id.chip1, R.id.chip2, R.id.chip3, R.id.chip4, R.id.chip5
    )
    private val DEST_IDS = intArrayOf(
        R.id.dest1, R.id.dest2, R.id.dest3, R.id.dest4, R.id.dest5
    )
    private val STOP_IDS = intArrayOf(
        R.id.stop1, R.id.stop2, R.id.stop3, R.id.stop4, R.id.stop5
    )
    private val TO_IDS = intArrayOf(
        R.id.to1, R.id.to2, R.id.to3, R.id.to4, R.id.to5
    )
    private val ETA_NUM_IDS = intArrayOf(
        R.id.eta_num1, R.id.eta_num2, R.id.eta_num3, R.id.eta_num4, R.id.eta_num5
    )
    private val ETA_UNIT_IDS = intArrayOf(
        R.id.eta_unit1, R.id.eta_unit2, R.id.eta_unit3, R.id.eta_unit4, R.id.eta_unit5
    )
    private val ETA_LABEL_IDS = intArrayOf(
        R.id.eta_label1, R.id.eta_label2, R.id.eta_label3, R.id.eta_label4, R.id.eta_label5
    )
    private val ETA_NEXT_IDS = intArrayOf(
        R.id.eta_next1, R.id.eta_next2, R.id.eta_next3, R.id.eta_next4, R.id.eta_next5
    )
    private val DIVIDER_IDS = intArrayOf(
        R.id.divider1, R.id.divider2, R.id.divider3, R.id.divider4
    )

    fun renderAll(context: Context, refreshing: Boolean = false) {
        Lang.init(context)
        val manager = AppWidgetManager.getInstance(context) ?: return
        val ids = manager.getAppWidgetIds(ComponentName(context, BusWidgetProvider::class.java))
        if (ids == null || ids.isEmpty()) return
        val favorites = WidgetStore.getFavorites(context)
        val snapshots = WidgetStore.getSnapshots(context)
        for (id in ids) {
            try {
                val views = buildViews(context, id, favorites, snapshots, refreshing, manager)
                manager.updateAppWidget(id, views)
            } catch (e: Exception) {
                // 單一小工具出錯唔影響其他；寫 logcat 方便排查
                Log.w("NextBusWidget", "renderAll widget=$id failed", e)
            }
        }
    }

    fun renderWidget(context: Context, appWidgetId: Int) {
        Lang.init(context)
        val manager = AppWidgetManager.getInstance(context) ?: return
        val favorites = WidgetStore.getFavorites(context)
        val snapshots = WidgetStore.getSnapshots(context)
        try {
            val views = buildViews(context, appWidgetId, favorites, snapshots, false, manager)
            manager.updateAppWidget(appWidgetId, views)
        } catch (e: Exception) {
            Log.w("NextBusWidget", "renderWidget widget=$appWidgetId failed", e)
        }
    }

    private fun buildViews(
        context: Context,
        appWidgetId: Int,
        favorites: List<WidgetFavorite>,
        snapshots: Map<String, WidgetDisplay>,
        refreshing: Boolean,
        manager: AppWidgetManager
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_home)

        val options: Bundle? = try {
            manager.getAppWidgetOptions(appWidgetId)
        } catch (e: Exception) {
            null
        }
        val config = WidgetStore.getConfig(context, appWidgetId)
        val showCommute = config?.showCommute == true
        // v2.12.48：版式量度同 fitTextSp 用同一個夾好嘅 scale（最高 1.6x），避免系統字體 2.0x／3.0x 時行高不足截字。
        val fontScale = WidgetLogic.widgetFontScale(context.resources.configuration.fontScale)
        val heightDp = widgetHeightDp(context, options)
        val contentWidthDp = widgetContentWidthDp(context, options)
        val nowMs = System.currentTimeMillis()
        val visibleCommute = if (showCommute) WidgetStore.getCommute(context) else null
        val boardingEvent = if (showCommute && BoardingManager.isOutboundWindow(visibleCommute, nowMs)) {
            BoardingManager.visibleEvent(context, visibleCommute, nowMs)
        } else null
        val eventVisible = boardingEvent != null
        val maxRows = if (eventVisible) {
            val h = heightDp ?: 296
            BoardingLogic.rowsForEventHeight(h, config?.maxRows, fontScale, boardingEvent?.phase)
        } else {
            rowsForWidgetHeight(config, heightDp, fontScale)
        }

        views.setLocalizedTextViewText(R.id.widget_title, context.getString(R.string.widget_name))

        val pool: List<WidgetFavorite> = if (config == null) {
            favorites
        } else {
            val selected = config.selectedKeys.toSet()
            if (selected.isEmpty()) favorites else favorites.filter { it.key in selected }
        }
        // 嚴格跟返小工具實際高度顯示行數，唔再強制 2 行；否則 4×2 會裁咗第二行。
        val shown = pool.take(maxRows)
        // 4×2（約 110dp）只夠放 1 行，唔加 footer 以免底線文字被裁切。
        val footerVisible = !eventVisible && maxRows > 1 && shown.isNotEmpty() && pool.size > shown.size

        // 更新時間／紅點：計晒呢個小工具真正顯示嘅來源（收藏 + 出門教練而家顯示緊嘅 ETA），
        // 任何一個失敗都唔可以當成「實時」；取最舊一個時間，避免用新鮮嗰行遮住過期嗰行。
        val displayedSnaps = shown.mapNotNull { snapshots[it.key] }
        val missingShownSnap = shown.any { snapshots[it.key] == null }
        val commuteEtaNow = if (showCommute) WidgetStore.getCommuteEta(context) else null
        val commuteRetEtaNow = if (showCommute) WidgetStore.getCommuteRetEta(context) else null
        val commuteConfigured = showCommute && visibleCommute != null

        // v2.12：頂部可選「出門教練」嗰行（預設關；開咗先會顯示，舊小工具一行都唔變）
        // v2.12.40：先畫出門教練，再按佢實際顯示嘅狀態決定頂欄要追蹤邊個 ETA 來源
        //（朝早 ETA／下班返程退程 ETA／返程失敗／唔使追蹤），唔會再靠估。
        var commuteState = ""
        if (showCommute) {
            commuteState = bindCommute(
                context, views,
                visibleCommute,
                commuteEtaNow,
                commuteRetEtaNow,
                nowMs,
                boardingEvent,
                contentWidthDp,
                fontScale
            )
        } else {
            views.setViewVisibility(R.id.commute_block, View.GONE)
            views.setViewVisibility(R.id.commute_div, View.GONE)
        }
        val commuteEtaSource = if (commuteConfigured) CommuteLogic.etaSourceForState(commuteState) else CommuteLogic.ETA_NONE

        val times = ArrayList<Long>()
        displayedSnaps.forEach { times.add(it.updatedAt) }
        // 有已顯示收藏沒有快照（載入中）時，頂欄唔可以借其他行嘅時間扮「已更新」。
        if (missingShownSnap) times.add(0L)
        var commuteReady = true
        var commuteError = false
        when (commuteEtaSource) {
            CommuteLogic.ETA_MORNING -> {
                times.add(commuteEtaNow?.updatedAt ?: 0L)
                if (commuteEtaNow?.failed == true) {
                    commuteError = true
                    commuteReady = false
                } else if (commuteEtaNow == null) {
                    commuteReady = false
                }
            }
            CommuteLogic.ETA_RETURN -> {
                // 下班返程倒數：有退程 ETA 快照就計佢嘅新鮮度；舊快照失敗都要熄「實時」
                if (commuteRetEtaNow != null) {
                    times.add(commuteRetEtaNow.updatedAt)
                    if (commuteRetEtaNow.failed) {
                        commuteError = true
                        commuteReady = false
                    }
                }
            }
            CommuteLogic.ETA_RET_FAILED -> {
                times.add(commuteRetEtaNow?.updatedAt ?: 0L)
                commuteError = true
                commuteReady = false
            }
            else -> {}
        }
        val updatedAt = if (times.isEmpty()) 0L else times.minOrNull() ?: 0L
        val hasError = displayedSnaps.any { it.verdict == "error" || it.verdict == "unsupported" } || commuteError
        val anySource = shown.isNotEmpty() || commuteConfigured
        val favReady = shown.isEmpty() || shown.all {
            val v = snapshots[it.key]?.verdict
            v != null && v != "error" && v != "unsupported"
        }
        val allReady = anySource && favReady && commuteReady
        val ageMs = if (updatedAt > 0L) (nowMs - updatedAt).coerceAtLeast(0L) else Long.MAX_VALUE
        val fresh = updatedAt > 0L && ageMs < 3 * 60_000L && allReady && !hasError
        // 如果顯示嘅班次全部係官方「原定／預定／未開出」非實時班次，標題唔可以寫「實時」；
        // 混合實時＋預定班次就要寫「含預定班次」，唔可以靠一行柔藍色遮住。
        val favSchedSummaries = displayedSnaps
            .filter { it.verdict != "error" && it.verdict != "unsupported" }
            .map { WidgetLogic.rowScheduledSummary(it, nowMs) }
        var schedTotal = favSchedSummaries.sumOf { it.total }
        var schedCount = favSchedSummaries.sumOf { it.scheduled }
        val clockPhaseForBadge = commuteState == "working" || commuteState == "rest" ||
            commuteState == "retloading" || commuteState == "return" || commuteState == "return_next" ||
            commuteState == "retfailed"
        val boardingOverridesCommute = showCommute && boardingEvent != null && !clockPhaseForBadge
        if (!boardingOverridesCommute && showCommute) {
            when (commuteEtaSource) {
                CommuteLogic.ETA_MORNING -> commuteEtaNow?.takeIf { !it.failed }?.let { ce ->
                    val live = ce.liveEtas(nowMs)
                    schedTotal += live.size
                    schedCount += live.count { ce.isScheduled(it) }
                }
                CommuteLogic.ETA_RETURN -> commuteRetEtaNow?.takeIf { !it.failed }?.let { ce ->
                    val first = ce.firstLiveAt(nowMs)
                    if (first != null) {
                        schedTotal += 1
                        if (ce.isScheduled(first)) schedCount += 1
                    }
                }
            }
        }
        if (boardingOverridesCommute && boardingEvent != null) {
            val phasesWithEta = setOf(
                BoardingLogic.PHASE_PROMPT, BoardingLogic.PHASE_MISS_PROMPT,
                BoardingLogic.PHASE_SAME_NEXT, BoardingLogic.PHASE_ALT_FOUND,
                BoardingLogic.PHASE_MISS_RESULT, BoardingLogic.PHASE_TRACKING,
                BoardingLogic.PHASE_BOARDED_CONFIRMED, BoardingLogic.PHASE_BOARDED_PRESUMED
            )
            if (boardingEvent.phase in phasesWithEta) {
                schedTotal += 1
                if (boardingEvent.result?.scheduled == true || boardingEvent.scheduled) schedCount += 1
            }
        }
        val allArrivalsScheduled = schedTotal > 0 && schedCount == schedTotal
        val anyArrivalsScheduled = schedCount > 0

        val statusTime = if (updatedAt > 0L) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(updatedAt)) else ""
        val statusText = when {
            refreshing -> context.getString(R.string.widget_updating)
            hasError -> if (updatedAt > 0L) context.getString(R.string.widget_failed_at, statusTime)
                else context.getString(R.string.widget_verdict_error)
            updatedAt > 0L -> {
                if (ageMs >= 3 * 60_000L) context.getString(R.string.widget_updated_stale, statusTime)
                else context.getString(R.string.widget_updated_at, statusTime)
            }
            else -> context.getString(R.string.widget_waiting)
        }
        views.setLocalizedTextViewText(R.id.widget_status, statusText)
        // v2.12.10 深色煙熏玻璃：狀態文字統一用第二檔 68% 白，唔再喺深底上用深色字。
        views.setTextColor(
            R.id.widget_status,
            ContextCompat.getColor(context, R.color.widget_glass_text_secondary)
        )

        // 紅點同「實時」只在目前顯示嘅資料夠新（3 分鐘內）、全部成功而且唔係純預定班次時先出現；
        // 失敗／離線即隱藏「實時」；超過 3 分鐘顯示「已延遲」。
        when {
            hasError || updatedAt <= 0L || !allReady -> {
                views.setViewVisibility(R.id.widget_live_dot, View.GONE)
                views.setViewVisibility(R.id.widget_realtime, View.GONE)
                views.setLocalizedTextViewText(R.id.widget_realtime, "")
            }
            !fresh -> {
                views.setViewVisibility(R.id.widget_live_dot, View.GONE)
                views.setViewVisibility(R.id.widget_realtime, View.VISIBLE)
                views.setLocalizedTextViewText(R.id.widget_realtime, context.getString(R.string.widget_delayed))
                views.setTextColor(R.id.widget_realtime, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
            }
            allArrivalsScheduled -> {
                views.setViewVisibility(R.id.widget_live_dot, View.GONE)
                views.setViewVisibility(R.id.widget_realtime, View.VISIBLE)
                views.setLocalizedTextViewText(R.id.widget_realtime, context.getString(R.string.widget_scheduled_only))
                views.setTextColor(R.id.widget_realtime, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
            }
            anyArrivalsScheduled -> {
                views.setViewVisibility(R.id.widget_live_dot, View.GONE)
                views.setViewVisibility(R.id.widget_realtime, View.VISIBLE)
                views.setLocalizedTextViewText(R.id.widget_realtime, context.getString(R.string.widget_scheduled_mixed))
                views.setTextColor(R.id.widget_realtime, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
            }
            else -> {
                views.setViewVisibility(R.id.widget_live_dot, View.VISIBLE)
                views.setViewVisibility(R.id.widget_realtime, View.VISIBLE)
                views.setLocalizedTextViewText(R.id.widget_realtime, context.getString(R.string.widget_realtime))
                views.setTextColor(R.id.widget_realtime, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
            }
        }

        val emptyMsg = when {
            favorites.isEmpty() -> context.getString(R.string.widget_empty)
            pool.isEmpty() -> context.getString(R.string.widget_selection_missing)
            else -> null
        }
        if (emptyMsg != null) {
            if (showCommute) {
                // 出門教練照顯示，下面唔顯示收藏提示（4×2 開咗出門教練就可能係咁）
                views.setViewVisibility(R.id.widget_empty, View.GONE)
                for (row in ROW_IDS) views.setViewVisibility(row, View.GONE)
                for (divider in DIVIDER_IDS) views.setViewVisibility(divider, View.GONE)
            } else {
                showMessage(views, emptyMsg)
            }
        } else {
            views.setViewVisibility(R.id.widget_empty, View.GONE)
            // v2.12.45：所有狀態嘅收藏行都用 layout_weight 均分卡片剩餘高度（widget_home.xml），
            // 唔再靠 launcher 回報高度估 padding——就算實際高度同 options 有差異，
            // 有幾多行收藏都會自動撐滿、垂直居中，消除底部大片空白。
            for (i in 0 until MAX_ROWS) {
                if (i < shown.size) {
                    bindRow(
                        context, views, i, shown[i], snapshots[shown[i].key],
                        contentWidthDp = contentWidthDp,
                        fontScale = fontScale
                    )
                } else {
                    views.setViewVisibility(ROW_IDS[i], View.GONE)
                }
                if (i < DIVIDER_IDS.size) {
                    views.setViewVisibility(
                        DIVIDER_IDS[i],
                        if (i < shown.size - 1) View.VISIBLE else View.GONE
                    )
                }
            }
        }

        if (footerVisible) {
            views.setViewVisibility(R.id.widget_footer, View.VISIBLE)
            views.setLocalizedTextViewText(
                R.id.widget_footer,
                context.getString(R.string.widget_more, pool.size - shown.size)
            )
        } else {
            views.setViewVisibility(R.id.widget_footer, View.GONE)
        }

        // 點小工具任意位置打開 App
        views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context))
        // 刷新掣：唔好被 root 點擊覆蓋，所以明確指定
        val refreshPi = refreshIntent(context)
        views.setOnClickPendingIntent(R.id.widget_refresh, refreshPi)
        // AppWidgetHostView 會將小朋友点击交畀最近可点元件的 PendingIntent；
        // 所以實時標籤、更新時間同刷新圖示都要各自綁同一個刷新 PendingIntent，
        // 否則點文字會跌返去 widget_root（開 App）而唔係刷新。
        views.setOnClickPendingIntent(R.id.widget_realtime, refreshPi)
        views.setOnClickPendingIntent(R.id.widget_status, refreshPi)
        views.setOnClickPendingIntent(R.id.widget_refresh_icon, refreshPi)

        return views
    }

    /** 無收藏／配置失效時，用居中提示，其餘行隱藏。 */
    private fun showMessage(views: RemoteViews, message: String) {
        views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
        views.setLocalizedTextViewText(R.id.widget_empty, message)
        for (row in ROW_IDS) views.setViewVisibility(row, View.GONE)
        for (divider in DIVIDER_IDS) views.setViewVisibility(divider, View.GONE)
    }

    /**
     * v2.12 頂部「出門教練」嗰行。
     * 判斷同 App 內 commuteDecide 同一套規則；數字全部嚟自網頁同步嘅 CommuteSnapshot + 官方 ETA。
     * 冇設定 → 「未設定出門教練」；沒有 ETA → 「讀取到站時間…」；官方失敗／冇預報 → 如實顯示，唔亂估。
     */
    private fun bindCommute(
        context: Context,
        views: RemoteViews,
        snap: CommuteSnapshot?,
        eta: CommuteEta?,
        retEta: CommuteEta?,
        nowMs: Long,
        boardingEvent: BoardingEvent? = null,
        contentWidthDp: Float = DEFAULT_WIDGET_WIDTH_DP - WIDGET_CARD_H_PADDING_DP - TEXT_FIT_SAFETY_DP,
        fontScale: Float = 1f
    ): String {
        views.setViewVisibility(R.id.commute_block, View.VISIBLE)
        views.setViewVisibility(R.id.commute_div, View.VISIBLE)
        views.setViewVisibility(R.id.boarding_block, View.GONE)
        views.setViewVisibility(R.id.commute_normal, View.VISIBLE)
        views.setOnClickPendingIntent(R.id.commute_block, openCommuteIntent(context))

        // v2.12.11：「上班中」等主要判斷全部用 100% 純白＋超粗字，唔再用灰白，確保一眼睇清。
        val neutral = ContextCompat.getColor(context, R.color.widget_glass_text_primary)
        val primary = ContextCompat.getColor(context, R.color.widget_glass_text_primary)
        val tightColor = ContextCompat.getColor(context, R.color.widget_glass_text_primary)
        val missColor = ContextCompat.getColor(context, R.color.widget_glass_text_primary)

        // v2.12.39：小字按實際可用闊度揀字級；右欄有 ETA 時先扣返右欄估計闊度（同真正 layout 同樣 8dp 間距）。
        var etaNumText: String? = null
        var etaUnitShown = false
        var etaAtText: String? = null

        fun hideEtaCol() {
            views.setViewVisibility(R.id.commute_eta_col, View.GONE)
            etaNumText = null
            etaUnitShown = false
            etaAtText = null
        }

        fun showEtaCol(num: String, unit: Boolean, at: String?) {
            etaNumText = num
            etaUnitShown = unit
            etaAtText = at
        }

        fun etaColReserveDp(): Float = etaNumText?.let { num ->
            val numW = WidgetLogic.textEm(num) * 36f * fontScale +
                if (etaUnitShown) 2f + WidgetLogic.textEm(context.getString(R.string.widget_eta_unit)) * 16f * fontScale else 0f
            val atW = etaAtText?.let { WidgetLogic.textEm(it) * 13.5f * fontScale } ?: 0f
            maxOf(numW, atW) + 8f + TEXT_FIT_SAFETY_DP
        } ?: 0f

        // 左欄實際可用闊度：小工具內容闊度減右欄 ETA 預留（同 layout 8dp 間距一致）
        fun availWidthDp(): Float = (contentWidthDp - etaColReserveDp()).coerceAtLeast(72f)

        fun setSub(text: CharSequence) {
            views.setLocalizedTextViewText(R.id.commute_sub, text)
            views.setTextViewTextSize(
                R.id.commute_sub, TypedValue.COMPLEX_UNIT_SP,
                WidgetLogic.fitTextSp(text.toString(), availWidthDp(), COMMUTE_SUB_SP, fontScale, 0.012f)
            )
        }

        // v2.12.40：大判斷字級改為按真實可用闊度動態揀（唔再寫死 220dp）
        fun dec(text: String, color: Int) { setDec(views, context, text, color, availWidthDp()) }

        if (snap == null) {
            hideEtaCol()
            dec(context.getString(R.string.widget_commute_unset), neutral)
            setSub(context.getString(R.string.widget_commute_sub_unset))
            return "unset"
        }

        // v2.12.4：頂部「出門教練」膠囊同「31 往 石籬（循環線）」成行刪走，直接放大顯示判斷
        val (wd, nowMin) = CommuteLogic.hkNow(nowMs)
        val etasMin = if (eta == null || eta.failed) emptyList() else CommuteLogic.etaMinutes(eta.etasAt, nowMs)
        val firstEta: Int? = etasMin.firstOrNull()
        val firstEtaScheduled = eta?.takeIf { !it.failed }?.let { ce ->
            ce.firstLiveAt(nowMs)?.let { ce.isScheduled(it) } == true
        } == true

        val retEtasMin = if (retEta == null || retEta.failed) emptyList() else CommuteLogic.etaMinutes(retEta.etasAt, nowMs)
        val retFirstScheduled = retEta?.takeIf { !it.failed }?.let { ce ->
            ce.firstLiveAt(nowMs)?.let { ce.isScheduled(it) } == true
        } == true
        val retCfgOk = snap.returnConfigured()
        val retSig = listOf(
            snap.deadline, snap.offWork, snap.retMode, snap.retFirstKind,
            snap.retMtrLine, snap.retMtrStation, snap.retMtrDests.joinToString(","),
            snap.retRouteKey, snap.retBound, snap.retBoardStop,
            snap.retBoardStopId, snap.retWalkMin.toString(), snap.days.joinToString(","), snap.savedAt.toString()
        ).joinToString("|")
        val dayKey = CommuteLogic.hkDateKey(nowMs)
        val storedFirst = if (retCfgOk) WidgetStore.getReturnFirst(context, retSig, dayKey) else null

        val target = if (snap.hasDest && snap.destName.isNotBlank()) snap.destName else snap.alightName
        val d = CommuteLogic.decide(
            deadline = snap.deadline, days = snap.days, bufferMin = snap.bufferMin,
            wd = wd, nowMin = nowMin, etasIn = etasMin,
            walkMin = snap.walkMin, rideMin = snap.rideMin, postWalkMin = snap.postWalkMin,
            hasDest = snap.hasDest,
            hasReturn = retCfgOk, offWork = snap.offWork,
            retEtasIn = if (retCfgOk) (if (retEta == null) null else retEtasMin) else null,
            retWalkMin = snap.retWalkMin, firstReturnAbs = storedFirst,
            retFailed = retEta?.failed == true
        )
        if ((d.state == "return" || d.state == "return_next") && d.retFirstAbs != null && d.retFirstAbs != storedFirst) {
            WidgetStore.saveReturnFirst(context, retSig, dayKey, d.retFirstAbs)
        }
        val deadlineClock = CommuteLogic.clock(d.deadlineAbs ?: 0)
        fun estSuffix(): String = when {
            snap.walkEst && snap.rideEst -> context.getString(R.string.widget_commute_est_both)
            snap.walkEst -> context.getString(R.string.widget_commute_est_walk)
            snap.rideEst -> context.getString(R.string.widget_commute_est_ride)
            else -> ""
        }

        // v2.12.6：上班中／下班返程／休息中／讀取下班班次 — 依時鐘判斷，唔受早上 ETA 未返嚟或失敗影響
        val clockPhase = d.state == "working" || d.state == "rest" || d.state == "retloading" ||
            d.state == "return" || d.state == "return_next" || d.state == "retfailed"
        // v2.12.19：到站詢問／補救結果只喺出門時段取替原本出門教練；上班中／放工／休息時段照顯示時鐘狀態
        if (!clockPhase && boardingEvent != null) {
            renderBoarding(context, views, boardingEvent, nowMs, contentWidthDp, fontScale)
            return d.state
        }
        // v2.12.41：非通勤日 Worker 唔再抓通勤 ETA，教練卡只顯示「今日唔係通勤日」，右欄唔好留低舊 ETA／「—」
        if (d.state == "off") {
            hideEtaCol()
            dec(context.getString(R.string.widget_commute_off), neutral)
            setSub(context.getString(R.string.widget_commute_sub_deadline, deadlineClock, target))
            return d.state
        }
        if (clockPhase) {
            when (d.state) {
                "return", "return_next" -> {
                    val wait = d.retWaitMin ?: 0
                    val arr = CommuteLogic.clock(nowMin + wait)
                    val stale = retEta?.failed == true
                    views.setViewVisibility(R.id.commute_eta_col, View.VISIBLE)
                    dec(context.getString(
                        if (d.state == "return_next") R.string.widget_commute_return_next else R.string.widget_commute_return
                    ), primary)
                    if (stale) {
                        // v2.12.43：斷網／更新失敗時保留上次確認首班，但唔再倒數扮實時
                        views.setLocalizedTextViewText(R.id.commute_eta_num, "—")
                        views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                        views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
                        val updClock = retEta?.updatedAt?.takeIf { it > 0L }?.let { BoardingNotifier.formatClock(it) }
                        val atText = if (updClock != null) "截至 $updClock" else context.getString(R.string.widget_commute_eta_failed)
                        views.setViewVisibility(R.id.commute_eta_at, View.VISIBLE)
                        views.setLocalizedTextViewText(R.id.commute_eta_at, atText)
                        showEtaCol("—", false, atText)
                        setSub("上次確認 $arr 到站 · 未能更新")
                    } else {
                        val numText: String
                        if (wait <= 1) {
                            numText = context.getString(R.string.widget_eta_imminent)
                            views.setLocalizedTextViewText(R.id.commute_eta_num, numText)
                            views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                        } else {
                            numText = wait.toString()
                            views.setLocalizedTextViewText(R.id.commute_eta_num, numText)
                            views.setViewVisibility(R.id.commute_eta_unit, View.VISIBLE)
                        }
                        views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(
                            context, if (retFirstScheduled) R.color.widget_eta_blue_soft else R.color.widget_eta_blue
                        ))
                        val atText = if (retFirstScheduled)
                            context.getString(R.string.widget_commute_eta_scheduled_at, arr)
                        else context.getString(R.string.widget_commute_eta_at, arr)
                        views.setViewVisibility(R.id.commute_eta_at, View.VISIBLE)
                        views.setLocalizedTextViewText(R.id.commute_eta_at, atText)
                        showEtaCol(numText, wait > 1, atText)
                        setSub(if (wait <= 1)
                            context.getString(R.string.widget_commute_sub_return_soon, arr)
                        else
                            context.getString(R.string.widget_commute_sub_return, arr, wait))
                    }
                }
                "working" -> {
                    hideEtaCol()
                    dec(context.getString(R.string.widget_commute_working), neutral)
                    val offMin = d.offWorkMin
                    setSub(if (offMin != null)
                        context.getString(R.string.widget_commute_sub_working_off, deadlineClock, CommuteLogic.clock(offMin))
                    else
                        context.getString(R.string.widget_commute_sub_working, deadlineClock))
                }
                "retloading" -> {
                    hideEtaCol()
                    dec(context.getString(R.string.widget_commute_retloading), neutral)
                    setSub(context.getString(R.string.widget_commute_sub_retloading))
                }
                "retfailed" -> {
                    // v2.12.40：返程 ETA 抓取失敗唔再誤報「休息中／冇班次」，如實講未能更新
                    hideEtaCol()
                    dec(context.getString(R.string.widget_commute_retfailed), neutral)
                    setSub(context.getString(R.string.widget_commute_sub_retfailed))
                }
                else -> {
                    hideEtaCol()
                    dec(context.getString(R.string.widget_commute_rest), neutral)
                    val sub = when (d.reason) {
                        "ret_passed" -> context.getString(R.string.widget_commute_sub_rest_passed)
                        "ret_late" -> context.getString(R.string.widget_commute_sub_rest_late)
                        "ret_none" -> context.getString(R.string.widget_commute_sub_rest_none)
                        else -> context.getString(R.string.widget_commute_sub_rest_nocfg)
                    }
                    setSub(sub)
                }
            }
            return d.state
        }

        // 右列：下一班（同收藏行一致：<= 1 分鐘顯示「即將」；已過站嗰班會自動由下一班補上）
        views.setViewVisibility(R.id.commute_eta_col, View.VISIBLE)
        when {
            firstEta != null -> {
                val numText: String
                if (firstEta <= 1) {
                    numText = context.getString(R.string.widget_eta_imminent)
                    views.setLocalizedTextViewText(R.id.commute_eta_num, numText)
                    views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                } else {
                    numText = firstEta.toString()
                    views.setLocalizedTextViewText(R.id.commute_eta_num, numText)
                    views.setViewVisibility(R.id.commute_eta_unit, View.VISIBLE)
                }
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(
                    context, if (firstEtaScheduled) R.color.widget_eta_blue_soft else R.color.widget_eta_blue
                ))
                val atText = if (firstEtaScheduled)
                    context.getString(R.string.widget_commute_eta_scheduled_at, CommuteLogic.clock(nowMin + firstEta))
                else context.getString(R.string.widget_commute_eta_at, CommuteLogic.clock(nowMin + firstEta))
                views.setViewVisibility(R.id.commute_eta_at, View.VISIBLE)
                views.setLocalizedTextViewText(R.id.commute_eta_at, atText)
                showEtaCol(numText, firstEta > 1, atText)
            }
            eta == null -> {
                // 第一次更新未返嚟
                views.setLocalizedTextViewText(R.id.commute_eta_num, "…")
                views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
                views.setViewVisibility(R.id.commute_eta_at, View.GONE)
                showEtaCol("…", false, null)
            }
            eta.failed -> {
                val atText = context.getString(R.string.widget_commute_eta_failed)
                views.setLocalizedTextViewText(R.id.commute_eta_num, "—")
                views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
                views.setViewVisibility(R.id.commute_eta_at, View.VISIBLE)
                views.setLocalizedTextViewText(R.id.commute_eta_at, atText)
                showEtaCol("—", false, atText)
            }
            else -> {
                // 官方成功但暫時冇班次：標題列已有全局更新時間，唔再重複顯示「HH:mm 更新」
                views.setLocalizedTextViewText(R.id.commute_eta_num, "—")
                views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
                views.setViewVisibility(R.id.commute_eta_at, View.GONE)
                showEtaCol("—", false, null)
            }
        }

        // 左列：大判斷 + 小字
        if (eta == null) {
            dec(context.getString(R.string.widget_commute_loading), neutral)
            setSub(context.getString(R.string.widget_commute_sub_loading))
            return d.state
        }
        if (eta.failed && etasMin.isEmpty()) {
            dec(context.getString(R.string.widget_commute_noeta), neutral)
            setSub(context.getString(R.string.widget_commute_sub_failed))
            return d.state
        }
        // 官方成功但快照已超過 3 分鐘、而且所有班次時間都已過去：係「資料過期」，
        // 唔可以講成「暫時沒有班次」（後者代表官方啱啱確認冇車）。
        if (!eta.failed && eta.etasAt.isNotEmpty() && etasMin.isEmpty() && nowMs - eta.updatedAt > 3 * 60_000L) {
            dec(context.getString(R.string.widget_commute_expired), neutral)
            setSub(context.getString(R.string.widget_commute_sub_expired))
            return "expired"
        }

        when (d.state) {
            "go" -> {
                dec(context.getString(R.string.widget_commute_go), primary)
                setSub(context.getString(R.string.widget_commute_sub_deadline, deadlineClock, target) + estSuffix())
            }
            "wait" -> {
                val wait = d.waitMin ?: 0
                dec(context.getString(R.string.widget_commute_wait, wait), primary)
                setSub(context.getString(R.string.widget_commute_sub_wait,
                    CommuteLogic.clock(nowMin + wait), deadlineClock) + estSuffix())
            }
            "tight" -> {
                dec(context.getString(R.string.widget_commute_tight), tightColor)
                setSub(context.getString(R.string.widget_commute_sub_deadline, deadlineClock, target) + estSuffix())
            }
            "miss" -> {
                dec(context.getString(R.string.widget_commute_miss), missColor)
                val sub = when (d.reason) {
                    "past_deadline" -> context.getString(R.string.widget_commute_sub_past, snap.deadline)
                    "too_soon" -> context.getString(R.string.widget_commute_sub_toosoon,
                        d.firstEtaMin ?: 0, (d.walkMin ?: 0) + snap.bufferMin)
                    else -> {
                        val first = d.firstEtaMin ?: 0
                        val arrive = nowMin + first + (d.rideMin ?: 0) + (d.postWalkMin ?: 0)
                        val late = maxOf(1, arrive - (d.deadlineAbs ?: arrive))
                        context.getString(R.string.widget_commute_sub_late, CommuteLogic.clock(arrive), late)
                    }
                }
                setSub(sub + estSuffix())
            }
            "off" -> {
                dec(context.getString(R.string.widget_commute_off), neutral)
                setSub(context.getString(R.string.widget_commute_sub_deadline, deadlineClock, target))
            }
            "noeta" -> {
                dec(context.getString(R.string.widget_commute_noeta), neutral)
                setSub(context.getString(R.string.widget_commute_sub_noeta))
            }
            "nowalk" -> {
                dec(context.getString(R.string.widget_commute_nowalk), neutral)
                setSub(context.getString(R.string.widget_commute_sub_nowalk))
            }
            "notime" -> {
                dec(context.getString(R.string.widget_commute_notime), neutral)
                setSub(context.getString(R.string.widget_commute_sub_notime))
            }
            "nodestwalk" -> {
                dec(context.getString(R.string.widget_commute_nodestwalk), neutral)
                setSub(context.getString(R.string.widget_commute_sub_nodestwalk))
            }
            else -> {
                dec(context.getString(R.string.widget_commute_badconfig), neutral)
                setSub(context.getString(R.string.widget_commute_sub_badconfig))
            }
        }
        return d.state
    }

    // ================= v2.12.19 上到車未？／補救結果 =================

    private fun renderBoarding(
        context: Context,
        views: RemoteViews,
        ev: BoardingEvent,
        nowMs: Long,
        contentWidthDp: Float,
        fontScale: Float
    ) {
        views.setViewVisibility(R.id.commute_normal, View.GONE)
        views.setViewVisibility(R.id.boarding_block, View.VISIBLE)
        val bodies = intArrayOf(
            R.id.boarding_prompt_body, R.id.boarding_search_body, R.id.boarding_result_body,
            R.id.boarding_noalt_body, R.id.boarding_done_body
        )
        for (b in bodies) views.setViewVisibility(b, View.GONE)

        val ts = WidgetStore.getTracking(context)?.takeIf { it.id == ev.id }
        val done = ev.phase == BoardingLogic.PHASE_BOARDED_CONFIRMED || ev.phase == BoardingLogic.PHASE_BOARDED_PRESUMED
        /* 有追蹤詳情工作階段嘅時候，即使小工具已確認上車都繼續顯示「追蹤卡」，
           令用家可以由小工具返去實時地圖；按「完成／取消追蹤」先收尾。 */
        if (done && ts == null) {
            views.setViewVisibility(R.id.boarding_context, View.GONE)
            views.setViewVisibility(R.id.boarding_done_body, View.VISIBLE)
            val doneTrip = ev.result
            val doneRide = doneTrip?.rideMin?.takeIf { it > 0 } ?: ev.rideMin
            val donePost = doneTrip?.postWalkMin ?: ev.postWalkMin
            val arrival = ev.tripAt + doneRide * 60_000L + donePost * 60_000L
            val dest = ev.destName.ifBlank { "目的地" }
            if (ev.phase == BoardingLogic.PHASE_BOARDED_CONFIRMED) {
                setFittedText(views, R.id.boarding_done_headline, "已上車", contentWidthDp, BOARDING_DONE_HEADLINE_SP, fontScale, -0.02f)
                views.setLocalizedTextViewText(R.id.boarding_done_sub,
                    "已確認上車 · 預計 ${BoardingNotifier.formatClock(arrival)} 到$dest")
            } else {
                setFittedText(views, R.id.boarding_done_headline, "已確認趕上", contentWidthDp, BOARDING_DONE_HEADLINE_SP, fontScale, -0.02f)
                views.setLocalizedTextViewText(R.id.boarding_done_sub,
                    "60 秒內未回覆，已按趕上處理\n預計 ${BoardingNotifier.formatClock(arrival)} 到$dest")
            }
            return
        }

        val tracking = ev.phase == BoardingLogic.PHASE_TRACKING || (done && ts != null)
        val trackTrip = ts?.trip
        // 共同路線／站頭 context：顯示實際嗰班車嘅路線、方向同上車／下車站。
        val ctxTrip = when {
            tracking -> ev.result ?: trackTrip
            ev.phase == BoardingLogic.PHASE_PROMPT || ev.phase == BoardingLogic.PHASE_SEARCHING ||
                ev.phase == BoardingLogic.PHASE_SAME_NEXT || ev.phase == BoardingLogic.PHASE_MISS_RESULT ||
                ev.phase == BoardingLogic.PHASE_ALT_FOUND -> ev.result
            else -> null
        }
        val ctxCo = ctxTrip?.co?.takeIf { it.isNotBlank() } ?: ev.co
        val ctxRouteNo = ctxTrip?.routeNo?.takeIf { it.isNotBlank() } ?: ev.routeNo
        val ctxDest = ctxTrip?.routeDest?.takeIf { it.isNotBlank() } ?: ev.routeDest
        val ctxStop = ctxTrip?.boardStopName?.takeIf { it.isNotBlank() } ?: ev.boardStopName
        val ctxAlight = ctxTrip?.alightStopName?.takeIf { it.isNotBlank() }
            ?: ev.alightStopName.takeIf { it.isNotBlank() }
        views.setViewVisibility(R.id.boarding_context, View.VISIBLE)
        views.setLocalizedTextViewText(R.id.boarding_chip, ctxRouteNo.ifBlank { "—" })
        val (chipDrawable, chipTextColor) = chipStyle(ctxCo)
        views.setInt(R.id.boarding_chip, "setBackgroundResource", chipDrawable)
        views.setTextColor(R.id.boarding_chip, ContextCompat.getColor(context, chipTextColor))
        val rawDir = ctxDest.trim()
        val dir = when {
            rawDir.isBlank() -> ""
            rawDir.startsWith("往") -> rawDir
            else -> "往 $rawDir"
        }
        // v2.12.43：動態字級＋窄格只保留上車站（下車站已由主卡「預計 HH:mm 到目的地」表達），唔再截字
        if (dir.isNotBlank()) {
            setFittedText(views, R.id.boarding_dir, dir, contentWidthDp - 38f - 8f - BOARDING_CTX_BADGE_RESERVE_DP - TEXT_FIT_SAFETY_DP,
                BOARDING_CTX_DIR_SP, fontScale)
        } else {
            views.setLocalizedTextViewText(R.id.boarding_dir, "")
        }
        val ctxAvail = (contentWidthDp - 38f - 8f - BOARDING_CTX_BADGE_RESERVE_DP - TEXT_FIT_SAFETY_DP).coerceAtLeast(72f)
        val fullPair = if (ctxAlight != null && ctxStop.isNotBlank()) "上$ctxStop → 下$ctxAlight" else ctxStop.ifBlank { "—" }
        val pair = if (ctxAlight != null && ctxStop.isNotBlank() &&
            WidgetLogic.textEm(fullPair) * 11f * fontScale <= ctxAvail) fullPair
        else if (ctxStop.isNotBlank()) "上$ctxStop" else fullPair
        setFittedText(views, R.id.boarding_stop, pair, ctxAvail, BOARDING_CTX_STOP_SP, fontScale)
        val blue = ContextCompat.getColor(context, R.color.widget_eta_blue)
        val amber = ContextCompat.getColor(context, R.color.widget_amber)
        val mint = ContextCompat.getColor(context, R.color.widget_mint)

        fun bindCountdown() {
            val elapsed = (nowMs - ev.promptedAt).coerceIn(0L, BoardingLogic.PROMPT_WINDOW_MS)
            try {
                // v2.12.59：明确关闭倒计时模式，改用「已等」正向计时。
                // 即使到期 alarm 被 OEM 延迟，Chronometer 也只会继续正数递增，绝不会再显示 -00:17。
                views.setChronometerCountDown(R.id.boarding_countdown, false)
                views.setChronometer(
                    R.id.boarding_countdown,
                    BoardingLogic.countUpBase(SystemClock.elapsedRealtime(), nowMs, ev.promptedAt),
                    "已等 %s",
                    true
                )
            } catch (e: Exception) {
                views.setLocalizedTextViewText(R.id.boarding_countdown, "已等 ${elapsed / 1000L} 秒")
            }
            val progress = BoardingLogic.remainProgress(ev.expiresAt, nowMs)
            views.setProgressBar(R.id.boarding_progress, 100, progress, false)
        }

        fun bindPrimaryCard(trip: BoardingTrip, isTracking: Boolean) {
            views.setViewVisibility(R.id.boarding_primary_card, View.VISIBLE)
            views.setInt(
                R.id.boarding_primary_card, "setBackgroundResource",
                if (isTracking) R.drawable.boarding_primary_card_track_bg else R.drawable.boarding_primary_card_bg
            )
            val etaSource = when {
                trip.scheduled -> "官方預定班次"
                isTracking -> "官方實時 ETA"
                else -> "官方 ETA"
            }
            views.setLocalizedTextViewText(
                R.id.boarding_primary_line1,
                "$etaSource ${BoardingNotifier.formatClock(trip.etaAt)} 到上車站"
            )
            val dest = ev.destName.ifBlank { "目的地" }
            val line2Width = (contentWidthDp - 21f - BOARDING_PRIMARY_RIGHT_RESERVE_DP).coerceAtLeast(110f)
            setFittedText(
                views, R.id.boarding_primary_line2,
                "預計 ${BoardingNotifier.formatClock(trip.arrivalAt)} 到$dest",
                line2Width, BOARDING_PRIMARY_LINE2_SP, fontScale
            )
            views.setLocalizedTextViewText(R.id.boarding_primary_in, "還有")
            val remainMs = trip.arrivalAt - nowMs
            when {
                remainMs <= -60_000L -> {
                    views.setLocalizedTextViewText(R.id.boarding_primary_num, "到達")
                    views.setTextViewTextSize(R.id.boarding_primary_num, TypedValue.COMPLEX_UNIT_SP, 17f)
                    views.setViewVisibility(R.id.boarding_primary_unit, View.GONE)
                }
                remainMs <= 75_000L -> {
                    views.setLocalizedTextViewText(R.id.boarding_primary_num, "即將")
                    views.setTextViewTextSize(R.id.boarding_primary_num, TypedValue.COMPLEX_UNIT_SP, 17f)
                    views.setViewVisibility(R.id.boarding_primary_unit, View.GONE)
                }
                else -> {
                    val mins = ((remainMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                    views.setLocalizedTextViewText(R.id.boarding_primary_num, mins.toString())
                    views.setTextViewTextSize(R.id.boarding_primary_num, TypedValue.COMPLEX_UNIT_SP, 24f)
                    views.setViewVisibility(R.id.boarding_primary_unit, View.VISIBLE)
                }
            }
            views.setTextColor(R.id.boarding_primary_num, blue)
            views.setTextColor(R.id.boarding_primary_unit, blue)
        }

        fun bindSecondary(sec: BoardingTrip?) {
            if (sec == null || tracking) {
                views.setViewVisibility(R.id.boarding_secondary_row, View.GONE)
                return
            }
            views.setViewVisibility(R.id.boarding_secondary_row, View.VISIBLE)
            val label = if (sec.kind == BoardingLogic.KIND_ALT) "附近替代" else "同線下一班"
            val secEta = Math.floorDiv(sec.etaAt - nowMs, 60_000L).toInt().coerceAtLeast(0)
            val secEtaText = (if (sec.scheduled) "預定 · " else "") +
                (if (secEta <= 1) "即將到站" else "${secEta}分到站")
            val mainArrival = ev.result?.arrivalAt ?: sec.arrivalAt
            val tag = if (!sec.viable) {
                "趕不上"
            } else {
                val diffMs = sec.arrivalAt - mainArrival
                when {
                    diffMs < 60_000L && diffMs > -60_000L -> "同樣時間"
                    diffMs < 0L -> "快 ${(-diffMs + 59_999L) / 60_000L} 分"
                    else -> "慢 ${(diffMs + 59_999L) / 60_000L} 分"
                }
            }
            // v2.12.43：目的地已由主卡顯示，次卡唔再重複；按實際剩餘闊度（扣右邊標籤）動態揀字級
            val tagW = WidgetLogic.textEm(tag) * 10f * fontScale + 6f + TEXT_FIT_SAFETY_DP
            val secWidth = (contentWidthDp - 18f - tagW).coerceAtLeast(80f)
            setFittedText(
                views, R.id.boarding_secondary_text,
                "$label ${sec.routeNo} · $secEtaText · ${BoardingNotifier.formatClock(sec.arrivalAt)} 到",
                secWidth, BOARDING_SECONDARY_SP, fontScale
            )
            views.setLocalizedTextViewText(R.id.boarding_secondary_tag, tag)
            views.setTextColor(
                R.id.boarding_secondary_tag,
                if (!sec.viable) amber else ContextCompat.getColor(context, R.color.widget_eta_blue_soft)
            )
        }

        fun trackingBadgeText(stage: String?): String = when (stage) {
            TrackingSession.STAGE_ON_BOARD -> "已上車"
            TrackingSession.STAGE_WALK_TO_DEST -> "已下車"
            TrackingSession.STAGE_ARRIVED -> "已到達"
            else -> "追蹤中"
        }

        fun bindTrackingStrip(session: TrackingSession?) {
            views.setViewVisibility(R.id.boarding_live_strip, View.VISIBLE)
            val stage = session?.stage ?: TrackingSession.STAGE_PRE_BOARD
            val dest = ev.destName.ifBlank { "目的地" }
            val liveText = when (stage) {
                TrackingSession.STAGE_ON_BOARD -> "上車後・沿線追蹤，下車後引導你前往$dest"
                TrackingSession.STAGE_WALK_TO_DEST -> "下車後・最近步行路線前往$dest"
                TrackingSession.STAGE_ARRIVED -> "已到達$dest"
                else -> "上車前・最近步行路線帶你前往上車站"
            }
            views.setLocalizedTextViewText(R.id.boarding_live_text, liveText)
            val accOk = session != null && (session.locatedAcc <= 0.0 || session.locatedAcc <= 200.0)
            val fresh = session != null && session.locatedAt > 0L && nowMs - session.locatedAt in 0..180_000L && accOk
            views.setLocalizedTextViewText(R.id.boarding_live_pill, if (fresh) "地圖已定位" else "開啟地圖")
        }

        fun bindResultButtons(trip: BoardingTrip, trackingMode: Boolean, sec: BoardingTrip?) {
            if (trackingMode) {
                val stage = ts?.stage ?: TrackingSession.STAGE_PRE_BOARD
                if (stage == TrackingSession.STAGE_ARRIVED) {
                    views.setLocalizedTextViewText(R.id.boarding_btn_primary, "完成")
                    views.setOnClickPendingIntent(
                        R.id.boarding_btn_primary,
                        actionIntent(context, BoardingManager.ACTION_DISMISS, ev.id, 9333)
                    )
                } else {
                    views.setLocalizedTextViewText(R.id.boarding_btn_primary, "查看地圖詳情")
                    views.setOnClickPendingIntent(R.id.boarding_btn_primary, openTrackDetailIntent(context))
                }
                views.setLocalizedTextViewText(R.id.boarding_btn_ghost, "取消追蹤")
                views.setOnClickPendingIntent(
                    R.id.boarding_btn_ghost,
                    actionIntent(context, BoardingManager.ACTION_DISMISS, ev.id, 9334)
                )
            } else {
                val trackLabel = if (trip.routeNo.isNotBlank() && trip.routeNo.length <= 5) "追蹤 ${trip.routeNo}" else "追蹤這班"
                views.setLocalizedTextViewText(R.id.boarding_btn_primary, trackLabel)
                views.setOnClickPendingIntent(
                    R.id.boarding_btn_primary,
                    actionIntent(context, BoardingManager.ACTION_TRACK, ev.id, 9333)
                )
                if (sec != null) {
                    val ghost = when {
                        sec.kind == BoardingLogic.KIND_SAME && sec.routeNo.length <= 5 -> "查看同線 ${sec.routeNo}"
                        sec.kind == BoardingLogic.KIND_ALT && sec.routeNo.length <= 5 -> "查看替代 ${sec.routeNo}"
                        else -> "查看另一班"
                    }
                    views.setLocalizedTextViewText(R.id.boarding_btn_ghost, ghost)
                    views.setOnClickPendingIntent(R.id.boarding_btn_ghost, openRouteForTripIntent(context, sec))
                } else {
                    views.setLocalizedTextViewText(R.id.boarding_btn_ghost, "暫時不需要")
                    views.setOnClickPendingIntent(
                        R.id.boarding_btn_ghost,
                        actionIntent(context, BoardingManager.ACTION_DISMISS, ev.id, 9334)
                    )
                }
            }
        }

        when (ev.phase) {
            BoardingLogic.PHASE_PROMPT -> {
                views.setViewVisibility(R.id.boarding_prompt_body, View.VISIBLE)
                setBoardingBadge(context, views, "已到站", blue, R.drawable.boarding_badge_bg)
                bindCountdown()
                setBoardingHeadline(views, "趕上車了嗎？", contentWidthDp, fontScale)
                setBoardingSub(views, if (ev.scheduled) "預定班次 · ${BoardingNotifier.formatClock(ev.tripAt)}" else "班次已到站 · ${BoardingNotifier.formatClock(ev.tripAt)}", contentWidthDp, fontScale)
                setFittedText(views, R.id.boarding_footnote, "60 秒內未回覆按趕上處理 · 只問一次", contentWidthDp, BOARDING_FOOTNOTE_SP, fontScale)
                views.setLocalizedTextViewText(R.id.boarding_btn_yes, "趕上了")
                views.setLocalizedTextViewText(R.id.boarding_btn_no, "沒趕上")
                views.setOnClickPendingIntent(R.id.boarding_btn_yes, actionIntent(context, BoardingManager.ACTION_YES, ev.id, 9331))
                views.setOnClickPendingIntent(R.id.boarding_btn_no, actionIntent(context, BoardingManager.ACTION_NO, ev.id, 9332))
                views.setOnClickPendingIntent(R.id.boarding_block, openCommuteIntent(context))
            }
            BoardingLogic.PHASE_MISS_PROMPT -> {
                views.setViewVisibility(R.id.boarding_prompt_body, View.VISIBLE)
                setBoardingBadge(context, views, "趕不上", amber, R.drawable.boarding_pill_amber_bg)
                bindCountdown()
                setBoardingHeadline(views, "需要幫你尋找下一班嗎？", contentWidthDp, fontScale)
                val dest = ev.destName.ifBlank { "目的地" }
                val schedPrefix = if (ev.scheduled) "預定班次 · " else ""
                val missSub = if (ev.reason == "arrive_late") {
                    // v2.12.43：造成遲到嘅原因係班次到目的地會遲過 deadline，唔係班次追唔到
                    schedPrefix + "${BoardingNotifier.formatClock(ev.tripAt)} 班次到達目的地會晚於 ${BoardingNotifier.formatClock(ev.deadlineAt)}"
                } else {
                    schedPrefix + "${BoardingNotifier.formatClock(ev.tripAt)} 班次趕不上 · 無法於 ${BoardingNotifier.formatClock(ev.deadlineAt)} 前到達$dest"
                }
                setBoardingSub(views, missSub, contentWidthDp, fontScale)
                setFittedText(views, R.id.boarding_footnote, "同時尋找同線下一班＋附近最快到公司；60 秒內未回覆按趕上處理", contentWidthDp, BOARDING_FOOTNOTE_SP, fontScale)
                views.setLocalizedTextViewText(R.id.boarding_btn_yes, "需要，幫我找")
                views.setLocalizedTextViewText(R.id.boarding_btn_no, "暫時不需要")
                views.setOnClickPendingIntent(R.id.boarding_btn_yes, actionIntent(context, BoardingManager.ACTION_YES, ev.id, 9331))
                views.setOnClickPendingIntent(R.id.boarding_btn_no, actionIntent(context, BoardingManager.ACTION_NO, ev.id, 9332))
                views.setOnClickPendingIntent(R.id.boarding_block, openCommuteIntent(context))
            }
            BoardingLogic.PHASE_SEARCHING -> {
                setBoardingBadge(context, views, "未趕上", amber, R.drawable.boarding_pill_amber_bg)
                views.setViewVisibility(R.id.boarding_search_body, View.VISIBLE)
                setFittedText(views, R.id.boarding_search_headline, "正在幫你尋找下一班…", contentWidthDp, BOARDING_SEARCH_HEADLINE_SP, fontScale, -0.02f)
                views.setLocalizedTextViewText(R.id.boarding_search_sub, "同時比對同一路線和附近車站")
                views.setLocalizedTextViewText(R.id.boarding_search_status, "① 同一路線下一班　② 附近車站最快班次")
                views.setOnClickPendingIntent(R.id.boarding_block, openCommuteIntent(context))
            }
            BoardingLogic.PHASE_MISS_SEARCHING -> {
                setBoardingBadge(context, views, "趕不上", amber, R.drawable.boarding_pill_amber_bg)
                views.setViewVisibility(R.id.boarding_search_body, View.VISIBLE)
                setFittedText(views, R.id.boarding_search_headline, "正在幫你同時尋找…", contentWidthDp, BOARDING_SEARCH_HEADLINE_SP, fontScale, -0.02f)
                views.setLocalizedTextViewText(R.id.boarding_search_sub, "同線下一班＋附近最快到公司，兩邊同時查詢")
                views.setLocalizedTextViewText(R.id.boarding_search_status, "① 同線下一班　② 附近最快到公司")
                views.setOnClickPendingIntent(R.id.boarding_block, openCommuteIntent(context))
            }
            BoardingLogic.PHASE_SAME_NEXT, BoardingLogic.PHASE_ALT_FOUND,
            BoardingLogic.PHASE_TRACKING, BoardingLogic.PHASE_BOARDED_CONFIRMED,
            BoardingLogic.PHASE_BOARDED_PRESUMED -> {
                val trip = ev.result ?: trackTrip
                if (trip == null) {
                    if (tracking) {
                        setBoardingBadge(context, views, trackingBadgeText(ts?.stage), blue, R.drawable.boarding_badge_bg)
                        views.setViewVisibility(R.id.boarding_result_body, View.VISIBLE)
                        views.setViewVisibility(R.id.boarding_primary_card, View.GONE)
                        views.setViewVisibility(R.id.boarding_secondary_row, View.GONE)
                        bindTrackingStrip(ts)
                        bindResultButtons(trip = BoardingTrip(), trackingMode = true, sec = null)
                        views.setOnClickPendingIntent(R.id.boarding_block, openTrackDetailIntent(context))
                        return
                    }
                    setBoardingBadge(context, views, "未趕上", amber, R.drawable.boarding_pill_amber_bg)
                    views.setViewVisibility(R.id.boarding_noalt_body, View.VISIBLE)
                    views.setViewVisibility(R.id.boarding_secondary_row, View.GONE)
                    setFittedText(views, R.id.boarding_noalt_sub, "同線下一班趕不上，附近站亦沒有可行班次", contentWidthDp, BOARDING_NOALT_SUB_SP, fontScale)
                    views.setOnClickPendingIntent(R.id.boarding_btn_noalt_dismiss, actionIntent(context, BoardingManager.ACTION_DISMISS, ev.id, 9335))
                    return
                }
                val isAlt = trip.kind == BoardingLogic.KIND_ALT
                views.setViewVisibility(R.id.boarding_result_body, View.VISIBLE)
                when {
                    tracking -> setBoardingBadge(context, views, trackingBadgeText(ts?.stage), blue, R.drawable.boarding_badge_bg)
                    isAlt -> setBoardingBadge(context, views, "最早到達", mint, R.drawable.boarding_pill_mint_bg)
                    else -> setBoardingBadge(context, views, "同線下一班", blue, R.drawable.boarding_badge_bg)
                }
                bindPrimaryCard(trip, tracking)
                bindSecondary(ev.secondary)
                if (tracking) {
                    bindTrackingStrip(ts)
                } else {
                    views.setViewVisibility(R.id.boarding_live_strip, View.GONE)
                }
                bindResultButtons(trip, tracking, ev.secondary)
                views.setOnClickPendingIntent(
                    R.id.boarding_block,
                    if (tracking) openTrackDetailIntent(context) else openCommuteIntent(context)
                )
            }
            BoardingLogic.PHASE_MISS_RESULT -> {
                val trip = ev.result
                if (trip == null) {
                    setBoardingBadge(context, views, "趕不上", amber, R.drawable.boarding_pill_amber_bg)
                    views.setViewVisibility(R.id.boarding_noalt_body, View.VISIBLE)
                    setFittedText(views, R.id.boarding_noalt_headline, "暫時找不到", contentWidthDp, BOARDING_SEARCH_HEADLINE_SP, fontScale, -0.02f)
                    setFittedText(views, R.id.boarding_noalt_sub, "同線下一班和附近站都沒有趕得上的班次", contentWidthDp, BOARDING_NOALT_SUB_SP, fontScale)
                    views.setOnClickPendingIntent(R.id.boarding_btn_noalt_dismiss, actionIntent(context, BoardingManager.ACTION_DISMISS, ev.id, 9335))
                    return
                }
                views.setViewVisibility(R.id.boarding_result_body, View.VISIBLE)
                setBoardingBadge(context, views, "最早到達", mint, R.drawable.boarding_pill_mint_bg)
                bindPrimaryCard(trip, false)
                bindSecondary(ev.secondary)
                views.setViewVisibility(R.id.boarding_live_strip, View.GONE)
                bindResultButtons(trip, false, ev.secondary)
                views.setOnClickPendingIntent(R.id.boarding_block, openCommuteIntent(context))
            }
            BoardingLogic.PHASE_NO_ALT -> {
                val missFlow = ev.flow == BoardingLogic.FLOW_MISS
                setBoardingBadge(context, views, if (missFlow) "趕不上" else "未趕上", amber, R.drawable.boarding_pill_amber_bg)
                views.setViewVisibility(R.id.boarding_noalt_body, View.VISIBLE)
                setFittedText(views, R.id.boarding_noalt_headline, "暫時找不到", contentWidthDp, BOARDING_SEARCH_HEADLINE_SP, fontScale, -0.02f)
                val sub = when (ev.reason) {
                    "no_location" -> "未取得目前位置，未能搜尋附近站"
                    "no_dest" -> "未同步目的地位置，請打開 App 更新"
                    "index_error" -> "附近站索引暫時未能載入"
                    "network", "error" -> "官方 ETA 暫時連接失敗，請稍後再試"
                    "network_partial" -> "部分官方 ETA 未能更新，暫時未確認到班次"
                    "no_nearby_stop" -> "附近 650 米內未找到合適車站"
                    "no_stop_match" -> "附近車站未能對應官方站號"
                    "same_late" -> "同線下一班和附近站都沒有趕得上的班次"
                    else -> if (missFlow) "同線下一班和附近站都沒有趕得上的班次"
                    else "同線下一班趕不上，附近站亦沒有可行班次"
                }
                setFittedText(views, R.id.boarding_noalt_sub, sub, contentWidthDp, BOARDING_NOALT_SUB_SP, fontScale)
                views.setOnClickPendingIntent(R.id.boarding_btn_noalt_dismiss, actionIntent(context, BoardingManager.ACTION_DISMISS, ev.id, 9335))
                views.setOnClickPendingIntent(R.id.boarding_block, openCommuteIntent(context))
            }
            else -> {
                views.setViewVisibility(R.id.boarding_search_body, View.VISIBLE)
            }
        }
    }

    private fun setBoardingBadge(context: Context, views: RemoteViews, text: String, color: Int, bg: Int) {
        views.setLocalizedTextViewText(R.id.boarding_badge, text)
        views.setTextColor(R.id.boarding_badge, color)
        views.setInt(R.id.boarding_badge, "setBackgroundResource", bg)
    }

    private fun actionIntent(context: Context, action: String, eventId: Long, requestCode: Int): PendingIntent {
        val i = Intent(context, BoardingActionReceiver::class.java).apply {
            this.action = action
            putExtra(BoardingManager.EXTRA_EVENT_ID, eventId)
        }
        return PendingIntent.getBroadcast(
            context, requestCode, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 「睇地圖詳情」：開 App 嘅 #/track 追蹤詳情頁（上車前／上車後／下車後實時地圖）。 */
    private fun openTrackDetailIntent(context: Context): PendingIntent {
        val hash = "#/track"
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(MainActivity.HOME_URL + hash)
            putExtra(MainActivity.EXTRA_DEEP_LINK, hash)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            context, 9338, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 「查看路線」：喺 App 打開（索引唔儲存網頁 routeKey，開 App 總比亂砌連結可靠）。 */
    private fun openRouteForTripIntent(context: Context, trip: BoardingTrip): PendingIntent {
        val url = trip.href.ifBlank { MainActivity.HOME_URL }
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(url)
            putExtra(MainActivity.EXTRA_DEEP_LINK, url)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context, 9337, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 判斷字（上班中／而家走／偏緊／趕唔上…）用超粗字，按實際字寬自動揀最大字級，最多 44sp，唔會截字。 */
    private fun fitDecSp(context: Context, text: String, maxWidthDp: Float): Float {
        val dm = context.resources.displayMetrics
        // v2.12.40：用返小工具真實可用闊度（已扣右欄 ETA 預留），唔再寫死 220dp
        val maxPx = maxWidthDp.coerceAtLeast(72f) * dm.density
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        }
        val sizes = floatArrayOf(44f, 42f, 40f, 38f, 36f, 34f, 32f, 30f, 28f, 26f, 24f, 22f, 20f)
        for (sp in sizes) {
            paint.textSize = sp * dm.scaledDensity
            if (paint.measureText(text) <= maxPx) return sp
        }
        return 20f
    }

    private fun setDec(views: RemoteViews, context: Context, text: String, color: Int, maxWidthDp: Float) {
        views.setLocalizedTextViewText(R.id.commute_dec, text)
        views.setTextColor(R.id.commute_dec, color)
        views.setTextViewTextSize(R.id.commute_dec, TypedValue.COMPLEX_UNIT_SP, fitDecSp(context, text, maxWidthDp))
    }

    /** 「次班 N 分」拆三段——label 14.5sp Medium 82% 柔藍、number 16.5sp Bold 等寬 #A8D4FF、unit 14.5sp Medium。
     * v2.12.45：所有狀態共用同一套寬鬆字級。 */
    private fun styledNextText(
        context: Context,
        eta: Int,
        labelSp: Float = WidgetLogic.SPACIOUS_NEXT_LABEL_SP,
        numSp: Float = WidgetLogic.SPACIOUS_NEXT_NUM_SP,
        unitSp: Float = WidgetLogic.SPACIOUS_NEXT_UNIT_SP
    ): CharSequence {
        val raw = context.getString(R.string.widget_next_short, eta)
        val num = eta.toString()
        val start = raw.indexOf(num)
        if (start < 0) return raw
        val end = start + num.length
        val x = context.resources.displayMetrics.scaledDensity
        val labelColor = ContextCompat.getColor(context, R.color.widget_next_label)
        val valueColor = ContextCompat.getColor(context, R.color.widget_eta_blue_soft)
        val out = SpannableString(raw)
        fun span(what: Any, from: Int, to: Int) {
            if (to > from) out.setSpan(what, from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // label「次班」：Medium、82% 柔藍
        span(ForegroundColorSpan(labelColor), 0, start)
        span(AbsoluteSizeSpan((labelSp * x).roundToInt(), false), 0, start)
        span(TypefaceSpan("sans-serif-medium"), 0, start)
        // number：Bold、等寬 #A8D4FF
        span(ForegroundColorSpan(valueColor), start, end)
        span(AbsoluteSizeSpan((numSp * x).roundToInt(), false), start, end)
        span(TypefaceSpan("sans-serif"), start, end)
        span(StyleSpan(Typeface.BOLD), start, end)
        // unit「分」：Medium、等寬 #A8D4FF
        span(ForegroundColorSpan(valueColor), end, raw.length)
        span(AbsoluteSizeSpan((unitSp * x).roundToInt(), false), end, raw.length)
        span(TypefaceSpan("sans-serif-medium"), end, raw.length)
        return out
    }

    /** v2.12.45：API 31+ 可經 RemoteViews 改路線牌實際大小；舊版維持 XML 預設 56×50dp。 */
    private fun setChipBox(views: RemoteViews, chipId: Int, widthDp: Float, heightDp: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setViewLayoutWidth(chipId, widthDp, TypedValue.COMPLEX_UNIT_DIP)
            views.setViewLayoutHeight(chipId, heightDp, TypedValue.COMPLEX_UNIT_DIP)
        }
    }

    private fun bindRow(
        context: Context,
        views: RemoteViews,
        index: Int,
        fav: WidgetFavorite,
        disp: WidgetDisplay?,
        contentWidthDp: Float = DEFAULT_WIDGET_WIDTH_DP - WIDGET_CARD_H_PADDING_DP - TEXT_FIT_SAFETY_DP,
        fontScale: Float = 1f
    ) {
        val rowId = ROW_IDS[index]
        views.setViewVisibility(rowId, View.VISIBLE)

        // 路線公司色牌：小巴綠、九巴紅、城巴黃、龍運橙、嶼巴青、港鐵巴士酒紅
        val chipId = CHIP_IDS[index]
        val routeText = fav.routeNo.ifBlank { "—" }
        views.setLocalizedTextViewText(chipId, routeText)
        val (chipDrawable, chipTextColor) = chipStyle(fav.co)
        views.setInt(chipId, "setBackgroundResource", chipDrawable)
        views.setTextColor(chipId, ContextCompat.getColor(context, chipTextColor))

        // 上車站名做大標題（粗體白字），方向縮細放下面
        val dest = fav.dest.ifBlank { fav.destEn }.ifBlank { "—" }
        val stop = fav.stopName.ifBlank { "—" }
        views.setLocalizedTextViewText(DEST_IDS[index], dest)
        views.setLocalizedTextViewText(STOP_IDS[index], stop)
        views.setLocalizedTextViewText(TO_IDS[index], context.getString(R.string.widget_to))

        // v2.12.45：所有狀態（非通勤日／等 N 分鐘／趕得上／偏緊／趕唔上／上班中／下班返程／
        // 上車確認／補救卡／載入／錯誤等）收藏行都用同一套寬鬆比例：
        // 路線牌 56×50dp、字級放大；站名／方向待右欄 ETA 確定後再按實際闊度動態揀字級。
        // 每次更新都明確重設字級／路線牌尺寸，避免 AppWidgetHostView 重用 View 時殘留舊尺寸。
        setChipBox(views, chipId, WidgetLogic.SPACIOUS_CHIP_WIDTH_DP, WidgetLogic.SPACIOUS_CHIP_HEIGHT_DP)
        val chipMaxW = WidgetLogic.SPACIOUS_CHIP_WIDTH_DP - 8f
        views.setTextViewTextSize(
            chipId, TypedValue.COMPLEX_UNIT_SP,
            WidgetLogic.fitTextSp(routeText, chipMaxW, SPACIOUS_CHIP_SP, fontScale, -0.02f)
        )
        views.setTextViewTextSize(TO_IDS[index], TypedValue.COMPLEX_UNIT_SP, SPACIOUS_TO_SP)
        views.setTextViewTextSize(ETA_NUM_IDS[index], TypedValue.COMPLEX_UNIT_SP, WidgetLogic.SPACIOUS_ETA_NUM_SP)
        views.setTextViewTextSize(ETA_UNIT_IDS[index], TypedValue.COMPLEX_UNIT_SP, WidgetLogic.SPACIOUS_ETA_UNIT_SP)
        views.setTextViewTextSize(ETA_LABEL_IDS[index], TypedValue.COMPLEX_UNIT_SP, WidgetLogic.SPACIOUS_ETA_LABEL_SP)
        views.setTextViewTextSize(ETA_NEXT_IDS[index], TypedValue.COMPLEX_UNIT_SP, WidgetLogic.SPACIOUS_NEXT_LABEL_SP)

        // 右側到站：以絕對到站時間即時計剩餘分鐘（每分鐘 tick 會重新呼叫 bindRow）。
        // 第一班過站後把仍然有效的第二班提升為主 ETA，避免顯示「—」但錯過下一班。
        val now = System.currentTimeMillis()
        val eta1Live = WidgetLogic.liveMinutes(disp?.eta1At, disp?.eta1, now)
        val eta2Live = WidgetLogic.liveMinutes(disp?.eta2At, disp?.eta2, now)
        val firstLive = eta1Live != null
        val secondLive = eta2Live != null
        val primaryEta = when {
            firstLive -> eta1Live
            secondLive -> eta2Live
            else -> null
        }
        val secondaryEta = if (firstLive && secondLive) eta2Live else null
        val primaryRemarkRaw = when {
            firstLive -> disp?.remark1.orEmpty()
            secondLive -> disp?.remark2.orEmpty()
            else -> ""
        }
        val primaryScheduled = when {
            firstLive -> disp?.scheduled1 == true
            secondLive -> disp?.scheduled2 == true
            else -> false
        }
        // v2.12.49：到站時間下方只顯示「次班 N 分」，預定班次唔再顯示喺嗰一行；
        // 標題列仍按實際情況寫「預定班次／含預定班次」，維持如實標示。
        val primaryRemark = WidgetLogic.rowRemark(primaryRemarkRaw, primaryScheduled)
        var etaNumShown = if (disp == null) "…" else "—"
        var etaUnitShown = false
        var remarkShown: String? = null
        if (primaryEta != null) {
            if (primaryEta <= 1) {
                etaNumShown = context.getString(R.string.widget_eta_imminent)
                views.setLocalizedTextViewText(ETA_NUM_IDS[index], etaNumShown)
                views.setViewVisibility(ETA_UNIT_IDS[index], View.GONE)
            } else {
                etaNumShown = primaryEta.toString()
                views.setLocalizedTextViewText(ETA_NUM_IDS[index], etaNumShown)
                views.setViewVisibility(ETA_UNIT_IDS[index], View.VISIBLE)
                etaUnitShown = true
            }
            // v2.12.49：預定同實時都用同一隻加深咗嘅到站藍色，睇得更清楚；預定狀態由標題列標示。
            views.setTextColor(ETA_NUM_IDS[index], ContextCompat.getColor(context, R.color.widget_eta_blue))
            // 到站時間下方只留「次班 N 分」；只有冇次班而又有行車受阻／暫停／停止等實質營運備註先顯示喺下方
            val showOperationalRemark = primaryRemark.isNotBlank() && secondaryEta == null
            if (showOperationalRemark) {
                remarkShown = primaryRemark
                views.setViewVisibility(ETA_LABEL_IDS[index], View.VISIBLE)
                views.setLocalizedTextViewText(ETA_LABEL_IDS[index], primaryRemark)
            } else {
                views.setViewVisibility(ETA_LABEL_IDS[index], View.GONE)
            }
        } else {
            views.setLocalizedTextViewText(ETA_NUM_IDS[index], etaNumShown)
            views.setViewVisibility(ETA_UNIT_IDS[index], View.GONE)
            views.setTextColor(ETA_NUM_IDS[index], ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
            // 特殊狀態（暫無班次／未能更新／官方停止服務備註等）直接寫喺原本「到站」嗰個位，保持如實
            val label = when {
                disp == null -> ""
                disp.verdict == "error" -> context.getString(R.string.widget_verdict_error)
                disp.verdict == "unsupported" -> context.getString(R.string.widget_verdict_unsupported)
                disp.note.isNotBlank() -> WidgetLogic.rowRemark(disp.note)
                disp.verdict == "none" -> context.getString(R.string.widget_no_buses)
                disp.verdict == "noloc" -> context.getString(R.string.widget_verdict_noloc)
                else -> ""
            }
            if (label.isBlank()) {
                views.setViewVisibility(ETA_LABEL_IDS[index], View.GONE)
            } else {
                remarkShown = label
                views.setViewVisibility(ETA_LABEL_IDS[index], View.VISIBLE)
                views.setLocalizedTextViewText(ETA_LABEL_IDS[index], label)
            }
        }

        // 下一班資訊：只寫「次班 N 分」，優先過營運備註；兩者唔會同時堆疊，避免到站時間下方出現其他字。
        // 次班就算官方標明「預定班次」都照顯示剩餘分鐘（官方已回傳實際到站 timestamp，唔係估算）。
        val showSecondary = secondaryEta != null
        var nextShown: String? = null
        if (showSecondary && secondaryEta != null) {
            nextShown = context.getString(R.string.widget_next_short, secondaryEta)
            views.setViewVisibility(ETA_NEXT_IDS[index], View.VISIBLE)
            views.setLocalizedTextViewText(
                ETA_NEXT_IDS[index],
                styledNextText(
                    context, secondaryEta,
                    WidgetLogic.SPACIOUS_NEXT_LABEL_SP,
                    WidgetLogic.SPACIOUS_NEXT_NUM_SP,
                    WidgetLogic.SPACIOUS_NEXT_UNIT_SP
                )
            )
            views.setTextColor(ETA_NEXT_IDS[index], ContextCompat.getColor(context, R.color.widget_eta_blue_soft))
        } else {
            views.setViewVisibility(ETA_NEXT_IDS[index], View.GONE)
        }

        // 按實際右欄文字闊度預留，再動態揀站名／方向字級；長站名都唔會 ellipsize 截字。
        // 呢段適用於所有狀態，包括「即將／N 分」、特殊狀態「—／未能更新」同「次班 N 分」。
        val etaColWidth = WidgetLogic.spaciousEtaColumnWidthDp(
            primaryText = etaNumShown,
            primaryUnitVisible = etaUnitShown,
            nextText = nextShown,
            labelText = remarkShown,
            fontScale = fontScale,
            unitText = context.getString(R.string.widget_eta_unit)
        )
        val middleWidth = WidgetLogic.favoriteTextWidthDp(
            contentWidthDp, WidgetLogic.SPACIOUS_CHIP_WIDTH_DP, etaColWidth
        )
        views.setTextViewTextSize(
            STOP_IDS[index], TypedValue.COMPLEX_UNIT_SP,
            WidgetLogic.fitTextSp(stop, middleWidth, SPACIOUS_STOP_SP, fontScale)
        )
        val toText = context.getString(R.string.widget_to)
        val toWidth = WidgetLogic.textEm(toText) * SPACIOUS_TO_SP * fontScale + 5f
        val destWidth = (middleWidth - toWidth).coerceAtLeast(40f)
        views.setTextViewTextSize(
            DEST_IDS[index], TypedValue.COMPLEX_UNIT_SP,
            WidgetLogic.fitTextSp(dest, destWidth, SPACIOUS_DEST_SP, fontScale, 0.012f)
        )

        views.setOnClickPendingIntent(rowId, openRouteIntent(context, fav))
    }

    private fun chipStyle(co: String): Pair<Int, Int> {
        // 玻璃風格路線牌：全部用半透明品牌底色＋白字，唔再喺黃底上用深色字。
        return when (co.uppercase(Locale.US)) {
            "KMB" -> R.drawable.chip_kmb to R.color.widget_glass_text_primary
            "CTB" -> R.drawable.chip_ctb to R.color.widget_glass_text_primary
            "LWB" -> R.drawable.chip_lwb to R.color.widget_glass_text_primary
            "NLB" -> R.drawable.chip_nlb to R.color.widget_glass_text_primary
            "GMB" -> R.drawable.chip_gmb to R.color.widget_glass_text_primary
            "MTR" -> R.drawable.chip_mtr to R.color.widget_glass_text_primary
            else -> R.drawable.chip_default to R.color.widget_glass_text_primary
        }
    }


    /** v2.12.39：上車詢問標題按實際內容闊度揀字級（26→24→22→20→18sp），窄格都唔會被 ellipsize 截字。 */
    private fun setBoardingHeadline(views: RemoteViews, text: String, contentWidthDp: Float, fontScale: Float) {
        setFittedText(views, R.id.boarding_headline, text, contentWidthDp, BOARDING_HEADLINE_SP, fontScale, -0.02f)
    }

    /** v2.12.40：其他上車卡單行標題／副標題同樣按實際可用闊度動態揀字級，唔會被 ellipsize 截字。 */
    private fun setFittedText(
        views: RemoteViews, viewId: Int, text: String,
        widthDp: Float, sizesSp: FloatArray, fontScale: Float, letterSpacing: Float = 0f
    ) {
        views.setLocalizedTextViewText(viewId, text)
        views.setTextViewTextSize(
            viewId, TypedValue.COMPLEX_UNIT_SP,
            WidgetLogic.fitTextSp(text, widthDp, sizesSp, fontScale, letterSpacing)
        )
    }

    /** 上車卡副標題同右邊倒數（「60 秒」）同排，預留返倒數闊度再揀字級。 */
    private fun setBoardingSub(views: RemoteViews, text: String, contentWidthDp: Float, fontScale: Float) {
        val avail = (contentWidthDp - BOARDING_COUNTDOWN_RESERVE_DP).coerceAtLeast(72f)
        setFittedText(views, R.id.boarding_sub, text, avail, BOARDING_SUB_SP, fontScale)
    }

    /** 直屏用 maxHeight、橫屏用 minHeight；launcher 只其中一個有值時 fallback 另一個。 */
    private fun widgetHeightDp(context: Context, options: Bundle?): Int? {
        if (options == null) return null
        val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        val maxH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val h = WidgetLogic.widgetHeightDp(minH, maxH, landscape)
        return if (h > 0) h else null
    }

    /**
     * v2.12.39：小工具內容可用闊度（dp）。直屏用 minWidth、橫屏用 maxWidth（同高度同樣規則），
     * 扣返卡片左右各 12dp padding 同 4dp 安全距離；launcher 冇提供時用 4 欄手機常見總闊 300dp 估算。
     */
    private fun widgetContentWidthDp(context: Context, options: Bundle?): Float {
        var widthDp = 0
        if (options != null) {
            val minW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
            val maxW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
            val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val preferred = if (landscape) maxW else minW
            widthDp = when {
                preferred > 0 -> preferred
                minW > 0 -> minW
                maxW > 0 -> maxW
                else -> 0
            }
        }
        val total = if (widthDp > 0) widthDp.toFloat() else DEFAULT_WIDGET_WIDTH_DP
        return (total - WIDGET_CARD_H_PADDING_DP - TEXT_FIT_SAFETY_DP).coerceAtLeast(96f)
    }

    private fun rowsForWidgetHeight(config: WidgetConfig?, heightDp: Int?, fontScale: Float): Int {
        // 開咗出門教練（Pro）就扣返頂部嗰行高度，免得收藏行被裁切
        return WidgetLogic.rowsForWidget(
            config?.maxRows,
            heightDp,
            config?.showCommute == true,
            fontScale
        )
    }

    /** 點「出門教練」嗰行 → 打開 App 內「我的通勤」（#/commute）。 */
    private fun openCommuteIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(MainActivity.HOME_URL + "#/commute")
            putExtra(MainActivity.EXTRA_DEEP_LINK, "#/commute")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            9090,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            9000,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openRouteIntent(context: Context, fav: WidgetFavorite): PendingIntent {
        val url = if (fav.href.isNotBlank()) {
            fav.href
        } else {
            "https://any2263918214-bit.github.io/hk-bus-eta/"
        }
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(url)
            putExtra(MainActivity.EXTRA_DEEP_LINK, url)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val requestCode = 100_000 + (fav.key.hashCode() and 0x3fffffff)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun refreshIntent(context: Context): PendingIntent {
        val intent = Intent(context, WidgetRefreshActivity::class.java).apply {
            action = "com.hkbuseta.widget.ACTION_WIDGET_REFRESH"
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
        }
        // 新 requestCode（9021）確保唔會重用舊版嘅廣播 PendingIntent。
        return PendingIntent.getActivity(
            context,
            9021,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}