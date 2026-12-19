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
import android.os.Bundle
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
 * v2.3：按參考排版重整——大號路線公司色牌、粗體方向、藍色到站狀態、狀態膠囊；
 * 保留「下班」下一班判斷與更新時間，唔再顯示步行距離文字。
 */
object WidgetRenderer {
    private const val MAX_ROWS = WidgetLogic.MAX_ROWS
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
        val fontScale = context.resources.configuration.fontScale
        val heightDp = widgetHeightDp(context, options)
        val maxRows = rowsForWidgetHeight(config, heightDp, fontScale)

        views.setTextViewText(R.id.widget_title, context.getString(R.string.widget_name))

        val pool: List<WidgetFavorite> = if (config == null) {
            favorites
        } else {
            val selected = config.selectedKeys.toSet()
            if (selected.isEmpty()) favorites else favorites.filter { it.key in selected }
        }
        // 嚴格跟返小工具實際高度顯示行數，唔再強制 2 行；否則 4×2 會裁咗第二行。
        val shown = pool.take(maxRows)
        // 4×2（約 110dp）只夠放 1 行，唔加 footer 以免底線文字被裁切。
        val footerVisible = maxRows > 1 && shown.isNotEmpty() && pool.size > shown.size

        // 更新時間／紅點只計呢個小工具真正顯示嘅收藏，唔好攞其他小工具或隱藏收藏嘅時間。
        val displayedSnaps = shown.mapNotNull { snapshots[it.key] }
        val favUpdatedAt = displayedSnaps.maxOfOrNull { it.updatedAt } ?: 0L
        // v2.12：4×2 開咗出門教練之後只有出門教練、零行收藏，標題列嘅時間／「實時」要跟出門教練 ETA 計，
        // 否則會永遠卡喺「等待更新」。
        val commuteOnly = showCommute && shown.isEmpty()
        val headerSnap = if (commuteOnly) WidgetStore.getCommute(context) else null
        val headerEta = if (commuteOnly) WidgetStore.getCommuteEta(context) else null
        val updatedAt = if (commuteOnly) (headerEta?.updatedAt ?: 0L) else favUpdatedAt
        val hasError = shown.any {
            val v = snapshots[it.key]?.verdict
            v == "error" || v == "unsupported"
        } || (commuteOnly && headerEta?.failed == true)
        // 只有全部顯示中嘅收藏都已有可用快照，先可以話成個小工具「實時」。
        val allReady = if (commuteOnly) {
            headerSnap != null && headerEta != null && !headerEta.failed
        } else {
            shown.isNotEmpty() && shown.all {
                val v = snapshots[it.key]?.verdict
                v != null && v != "error" && v != "unsupported"
            }
        }
        val nowMs = System.currentTimeMillis()
        val ageMin = if (updatedAt > 0L) (nowMs - updatedAt) / 60_000L else Long.MAX_VALUE
        val fresh = updatedAt > 0L && ageMin < 15L && allReady

        val statusText = when {
            refreshing -> context.getString(R.string.widget_updating)
            updatedAt > 0L -> {
                val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(updatedAt))
                if (ageMin >= 15L) {
                    context.getString(R.string.widget_updated_stale, time)
                } else {
                    context.getString(R.string.widget_updated_at, time)
                }
            }
            hasError -> context.getString(R.string.widget_verdict_error)
            else -> context.getString(R.string.widget_waiting)
        }
        views.setTextViewText(R.id.widget_status, statusText)
        // v2.12.10 深色煙熏玻璃：狀態文字統一用第二檔 68% 白，唔再喺深底上用深色字。
        views.setTextColor(
            R.id.widget_status,
            ContextCompat.getColor(context, R.color.widget_glass_text_secondary)
        )

        // 紅點同「實時」只在目前顯示嘅資料夠新而且冇錯誤時先出現；
        // 等待第一次更新時唔顯示「實時」；超過 15 分鐘即明示已延遲。
        views.setViewVisibility(R.id.widget_live_dot, if (fresh) View.VISIBLE else View.GONE)
        when {
            hasError -> {
                views.setViewVisibility(R.id.widget_realtime, View.GONE)
                views.setTextViewText(R.id.widget_realtime, "")
            }
            updatedAt <= 0L || !allReady -> {
                views.setViewVisibility(R.id.widget_realtime, View.GONE)
                views.setTextViewText(R.id.widget_realtime, "")
            }
            !fresh -> {
                views.setViewVisibility(R.id.widget_realtime, View.VISIBLE)
                views.setTextViewText(R.id.widget_realtime, context.getString(R.string.widget_delayed))
                views.setTextColor(R.id.widget_realtime, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
            }
            else -> {
                views.setViewVisibility(R.id.widget_realtime, View.VISIBLE)
                views.setTextViewText(R.id.widget_realtime, context.getString(R.string.widget_realtime))
                views.setTextColor(R.id.widget_realtime, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
            }
        }

        // v2.12：頂部可選「出門教練」嗰行（預設關；開咗先會顯示，舊小工具一行都唔變）
        if (showCommute) {
            bindCommute(
                context, views,
                WidgetStore.getCommute(context),
                WidgetStore.getCommuteEta(context),
                nowMs
            )
        } else {
            views.setViewVisibility(R.id.commute_block, View.GONE)
            views.setViewVisibility(R.id.commute_div, View.GONE)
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
            // v2.12.10 方案 A：格位高過實際內容（例如 4×3 只有 2 條收藏）時，
            // 先按每行實際內容（有冇第二班 ETA）取得基礎高度，再將多出高度平均分到
            // 已顯示收藏行嘅上下留白，白卡填滿格位、消除底部空白，亦唔會過度填充裁切。
            val rowBaseHeights = ArrayList<Float>(shown.size)
            for (i in 0 until MAX_ROWS) {
                if (i < shown.size) {
                    rowBaseHeights.add(bindRow(context, views, i, shown[i], snapshots[shown[i].key]))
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
            val extraPads = WidgetLogic.fillRowExtraPaddingDp(
                heightDp ?: 0, rowBaseHeights, showCommute, footerVisible, fontScale
            )
            for (i in extraPads.indices) {
                applyRowFillPadding(context, views, ROW_IDS[i], extraPads[i])
            }
        }

        if (footerVisible) {
            views.setViewVisibility(R.id.widget_footer, View.VISIBLE)
            views.setTextViewText(
                R.id.widget_footer,
                context.getString(R.string.widget_more, pool.size - shown.size)
            )
        } else {
            views.setViewVisibility(R.id.widget_footer, View.GONE)
        }

        // 點小工具任意位置打開 App
        views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context))
        // 刷新掣：唔好被 root 點擊覆蓋，所以明確指定
        views.setOnClickPendingIntent(R.id.widget_refresh, refreshIntent(context))

        return views
    }

    /** 無收藏／配置失效時，用居中提示，其餘行隱藏。 */
    private fun showMessage(views: RemoteViews, message: String) {
        views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
        views.setTextViewText(R.id.widget_empty, message)
        for (row in ROW_IDS) views.setViewVisibility(row, View.GONE)
        for (divider in DIVIDER_IDS) views.setViewVisibility(divider, View.GONE)
    }

    /**
     * v2.12 頂部「出門教練」嗰行。
     * 判斷同 App 內 commuteDecide 同一套規則；數字全部嚟自網頁同步嘅 CommuteSnapshot + 官方 ETA。
     * 冇設定 → 「未設定出門教練」；未有 ETA → 「讀取到站時間…」；官方失敗／冇預報 → 如實顯示，唔亂估。
     */
    private fun bindCommute(
        context: Context,
        views: RemoteViews,
        snap: CommuteSnapshot?,
        eta: CommuteEta?,
        nowMs: Long
    ) {
        views.setViewVisibility(R.id.commute_block, View.VISIBLE)
        views.setViewVisibility(R.id.commute_div, View.VISIBLE)
        views.setOnClickPendingIntent(R.id.commute_block, openCommuteIntent(context))

        // v2.12.11：「上班中」等主要判斷全部用 100% 純白＋超粗字，唔再用灰白，確保一眼睇清。
        val neutral = ContextCompat.getColor(context, R.color.widget_glass_text_primary)
        val primary = ContextCompat.getColor(context, R.color.widget_glass_text_primary)
        val tightColor = ContextCompat.getColor(context, R.color.widget_glass_text_primary)
        val missColor = ContextCompat.getColor(context, R.color.widget_glass_text_primary)

        if (snap == null) {
            views.setViewVisibility(R.id.commute_eta_col, View.GONE)
            setDec(views, context, context.getString(R.string.widget_commute_unset), neutral)
            views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_unset))
            return
        }

        // v2.12.4：頂部「出門教練」膠囊同「31 往 石籬（循環線）」成行刪走，直接放大顯示判斷
        val (wd, nowMin) = CommuteLogic.hkNow(nowMs)
        val etasMin = if (eta == null || eta.failed) emptyList() else CommuteLogic.etaMinutes(eta.etasAt, nowMs)
        val firstEta: Int? = etasMin.firstOrNull()

        val retEta = WidgetStore.getCommuteRetEta(context)
        val retEtasMin = if (retEta == null || retEta.failed) emptyList() else CommuteLogic.etaMinutes(retEta.etasAt, nowMs)
        val retCfgOk = snap.offWork.isNotBlank() && CommuteLogic.deadlineMin(snap.offWork) != null &&
            snap.retRouteKey.isNotBlank() && snap.retBoardStop.isNotBlank() && snap.retBoardStopId.isNotBlank()
        val retSig = listOf(
            snap.deadline, snap.offWork, snap.retRouteKey, snap.retBound, snap.retBoardStop,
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
            retWalkMin = snap.retWalkMin, firstReturnAbs = storedFirst
        )
        if (d.state == "return" && d.retFirstAbs != null && d.retFirstAbs != storedFirst) {
            WidgetStore.saveReturnFirst(context, retSig, dayKey, d.retFirstAbs)
        }
        val deadlineClock = CommuteLogic.clock(d.deadlineAbs ?: 0)

        // v2.12.6：上班中／下班第一班／休息中／讀取下班班次 — 依時鐘判斷，唔受早上 ETA 未返嚟或失敗影響
        val clockPhase = d.state == "working" || d.state == "rest" || d.state == "retloading" || d.state == "return"
        if (clockPhase) {
            when (d.state) {
                "return" -> {
                    val wait = d.retWaitMin ?: 0
                    val arr = CommuteLogic.clock(nowMin + wait)
                    views.setViewVisibility(R.id.commute_eta_col, View.VISIBLE)
                    if (wait <= 1) {
                        views.setTextViewText(R.id.commute_eta_num, context.getString(R.string.widget_eta_imminent))
                        views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                    } else {
                        views.setTextViewText(R.id.commute_eta_num, wait.toString())
                        views.setViewVisibility(R.id.commute_eta_unit, View.VISIBLE)
                    }
                    views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_eta_blue))
                    views.setViewVisibility(R.id.commute_eta_at, View.VISIBLE)
                    views.setTextViewText(R.id.commute_eta_at, context.getString(R.string.widget_commute_eta_at, arr))
                    setDec(views, context, context.getString(R.string.widget_commute_return), primary)
                    views.setTextViewText(R.id.commute_sub, if (wait <= 1)
                        context.getString(R.string.widget_commute_sub_return_soon, arr)
                    else
                        context.getString(R.string.widget_commute_sub_return, arr, wait))
                }
                "working" -> {
                    views.setViewVisibility(R.id.commute_eta_col, View.GONE)
                    setDec(views, context, context.getString(R.string.widget_commute_working), neutral)
                    val offMin = d.offWorkMin
                    views.setTextViewText(R.id.commute_sub, if (offMin != null)
                        context.getString(R.string.widget_commute_sub_working_off, deadlineClock, CommuteLogic.clock(offMin))
                    else
                        context.getString(R.string.widget_commute_sub_working, deadlineClock))
                }
                "retloading" -> {
                    views.setViewVisibility(R.id.commute_eta_col, View.GONE)
                    setDec(views, context, context.getString(R.string.widget_commute_retloading), neutral)
                    views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_retloading))
                }
                else -> {
                    views.setViewVisibility(R.id.commute_eta_col, View.GONE)
                    setDec(views, context, context.getString(R.string.widget_commute_rest), neutral)
                    val sub = when (d.reason) {
                        "ret_passed" -> context.getString(R.string.widget_commute_sub_rest_passed)
                        "ret_late" -> context.getString(R.string.widget_commute_sub_rest_late)
                        "ret_none" -> context.getString(R.string.widget_commute_sub_rest_none)
                        else -> context.getString(R.string.widget_commute_sub_rest_nocfg)
                    }
                    views.setTextViewText(R.id.commute_sub, sub)
                }
            }
            return
        }

        // 右列：下一班（同收藏行一致：<= 1 分鐘顯示「即將」；已過站嗰班會自動由下一班補上）
        views.setViewVisibility(R.id.commute_eta_col, View.VISIBLE)
        when {
            firstEta != null -> {
                if (firstEta <= 1) {
                    views.setTextViewText(R.id.commute_eta_num, context.getString(R.string.widget_eta_imminent))
                    views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                } else {
                    views.setTextViewText(R.id.commute_eta_num, firstEta.toString())
                    views.setViewVisibility(R.id.commute_eta_unit, View.VISIBLE)
                }
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_eta_blue))
                views.setViewVisibility(R.id.commute_eta_at, View.VISIBLE)
                views.setTextViewText(
                    R.id.commute_eta_at,
                    context.getString(R.string.widget_commute_eta_at, CommuteLogic.clock(nowMin + firstEta))
                )
            }
            eta == null -> {
                // 第一次更新未返嚟
                views.setTextViewText(R.id.commute_eta_num, "…")
                views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
                views.setViewVisibility(R.id.commute_eta_at, View.GONE)
            }
            eta.failed -> {
                views.setTextViewText(R.id.commute_eta_num, "—")
                views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
                views.setViewVisibility(R.id.commute_eta_at, View.VISIBLE)
                views.setTextViewText(R.id.commute_eta_at, context.getString(R.string.widget_commute_eta_failed))
            }
            else -> {
                views.setTextViewText(R.id.commute_eta_num, "—")
                views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
                if (eta.updatedAt > 0L) {
                    views.setViewVisibility(R.id.commute_eta_at, View.VISIBLE)
                    views.setTextViewText(
                        R.id.commute_eta_at,
                        context.getString(
                            R.string.widget_commute_eta_update,
                            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(eta.updatedAt))
                        )
                    )
                } else {
                    views.setViewVisibility(R.id.commute_eta_at, View.GONE)
                }
            }
        }

        // 左列：大判斷 + 小字
        if (eta == null) {
            setDec(views, context, context.getString(R.string.widget_commute_loading), neutral)
            views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_loading))
            return
        }
        if (eta.failed && etasMin.isEmpty()) {
            setDec(views, context, context.getString(R.string.widget_commute_noeta), neutral)
            views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_failed))
            return
        }

        when (d.state) {
            "go" -> {
                setDec(views, context, context.getString(R.string.widget_commute_go), primary)
                views.setTextViewText(R.id.commute_sub,
                    context.getString(R.string.widget_commute_sub_deadline, deadlineClock, target))
            }
            "wait" -> {
                val wait = d.waitMin ?: 0
                setDec(views, context, context.getString(R.string.widget_commute_wait, wait), primary)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_wait,
                    CommuteLogic.clock(nowMin + wait), deadlineClock))
            }
            "tight" -> {
                setDec(views, context, context.getString(R.string.widget_commute_tight), tightColor)
                views.setTextViewText(R.id.commute_sub,
                    context.getString(R.string.widget_commute_sub_deadline, deadlineClock, target))
            }
            "miss" -> {
                setDec(views, context, context.getString(R.string.widget_commute_miss), missColor)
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
                views.setTextViewText(R.id.commute_sub, sub)
            }
            "off" -> {
                setDec(views, context, context.getString(R.string.widget_commute_off), neutral)
                views.setTextViewText(R.id.commute_sub,
                    context.getString(R.string.widget_commute_sub_deadline, deadlineClock, target))
            }
            "noeta" -> {
                setDec(views, context, context.getString(R.string.widget_commute_noeta), neutral)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_noeta))
            }
            "nowalk" -> {
                setDec(views, context, context.getString(R.string.widget_commute_nowalk), neutral)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_nowalk))
            }
            "notime" -> {
                setDec(views, context, context.getString(R.string.widget_commute_notime), neutral)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_notime))
            }
            "nodestwalk" -> {
                setDec(views, context, context.getString(R.string.widget_commute_nodestwalk), neutral)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_nodestwalk))
            }
            else -> {
                setDec(views, context, context.getString(R.string.widget_commute_badconfig), neutral)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_badconfig))
            }
        }
    }

    /** 判斷字（上班中／而家走／偏緊／趕唔上…）用超粗字，按實際字寬自動揀最大字級，最多 44sp，唔會截字。 */
    private fun fitDecSp(context: Context, text: String): Float {
        val dm = context.resources.displayMetrics
        val maxPx = 220f * dm.density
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

    private fun setDec(views: RemoteViews, context: Context, text: String, color: Int) {
        views.setTextViewText(R.id.commute_dec, text)
        views.setTextColor(R.id.commute_dec, color)
        views.setTextViewTextSize(R.id.commute_dec, TypedValue.COMPLEX_UNIT_SP, fitDecSp(context, text))
    }

    /** v2.12.15：「次班 N 分」拆三段——label 13.5sp Medium 82% 柔藍、number 15sp Bold 等寬 #A8D4FF、unit 13.5sp Medium。 */
    private fun styledNextText(context: Context, eta: Int): CharSequence {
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
        // label「次班」：13.5sp Medium、82% 柔藍
        span(ForegroundColorSpan(labelColor), 0, start)
        span(AbsoluteSizeSpan((13.5f * x).roundToInt(), false), 0, start)
        span(TypefaceSpan("sans-serif-medium"), 0, start)
        // number「19」：15sp Bold、等寬 #A8D4FF
        span(ForegroundColorSpan(valueColor), start, end)
        span(AbsoluteSizeSpan((15f * x).roundToInt(), false), start, end)
        span(TypefaceSpan("sans-serif"), start, end)
        span(StyleSpan(Typeface.BOLD), start, end)
        // unit「分」：13.5sp Medium、等寬 #A8D4FF
        span(ForegroundColorSpan(valueColor), end, raw.length)
        span(AbsoluteSizeSpan((13.5f * x).roundToInt(), false), end, raw.length)
        span(TypefaceSpan("sans-serif-medium"), end, raw.length)
        return out
    }

    private fun bindRow(
        context: Context,
        views: RemoteViews,
        index: Int,
        fav: WidgetFavorite,
        disp: WidgetDisplay?
    ): Float {
        val rowId = ROW_IDS[index]
        views.setViewVisibility(rowId, View.VISIBLE)

        // 路線公司色牌：小巴綠、九巴紅、城巴黃、龍運橙、嶼巴青、港鐵巴士酒紅
        val chipId = CHIP_IDS[index]
        views.setTextViewText(chipId, fav.routeNo.ifBlank { "—" })
        val (chipDrawable, chipTextColor) = chipStyle(fav.co)
        views.setInt(chipId, "setBackgroundResource", chipDrawable)
        views.setTextColor(chipId, ContextCompat.getColor(context, chipTextColor))

        // 上車站名做大標題（粗體白字），方向縮細放下面
        val dest = fav.dest.ifBlank { fav.destEn }.ifBlank { "—" }
        views.setTextViewText(DEST_IDS[index], dest)
        views.setTextViewText(STOP_IDS[index], fav.stopName.ifBlank { "—" })

        // 右側到站：以絕對到站時間即時計剩餘分鐘（每分鐘 tick 會重新呼叫 bindRow）。
        // 第一班過站後把仍然有效的第二班提升為主 ETA，避免顯示「—」但錯過下一班。
        val now = System.currentTimeMillis()
        val eta1Live = WidgetLogic.liveMinutes(disp?.eta1At, disp?.eta1, now)
        val eta2Live = WidgetLogic.liveMinutes(disp?.eta2At, disp?.eta2, now)
        val (primaryEta, secondaryEta) = WidgetLogic.promoteEtas(eta1Live, eta2Live)
        var hasEtaLabel = false
        if (primaryEta != null) {
            if (primaryEta <= 1) {
                views.setTextViewText(ETA_NUM_IDS[index], context.getString(R.string.widget_eta_imminent))
                views.setViewVisibility(ETA_UNIT_IDS[index], View.GONE)
            } else {
                views.setTextViewText(ETA_NUM_IDS[index], primaryEta.toString())
                views.setViewVisibility(ETA_UNIT_IDS[index], View.VISIBLE)
            }
            views.setTextColor(ETA_NUM_IDS[index], ContextCompat.getColor(context, R.color.widget_eta_blue))
            // v2.12.2：正常有到站時間時唔再顯示「到站」兩個字，直接放大數字同「下班 N 分」
            views.setViewVisibility(ETA_LABEL_IDS[index], View.GONE)
        } else {
            views.setTextViewText(ETA_NUM_IDS[index], if (disp == null) "…" else "—")
            views.setViewVisibility(ETA_UNIT_IDS[index], View.GONE)
            views.setTextColor(ETA_NUM_IDS[index], ContextCompat.getColor(context, R.color.widget_glass_text_secondary))
            // 特殊狀態（暫無班次／未能更新等）直接寫喺原本「到站」嗰個位，保持如實
            val label = when (disp?.verdict) {
                "none" -> context.getString(R.string.widget_no_buses)
                "error" -> context.getString(R.string.widget_verdict_error)
                "unsupported" -> context.getString(R.string.widget_verdict_unsupported)
                "noloc" -> context.getString(R.string.widget_verdict_noloc)
                else -> ""
            }
            if (label.isBlank()) {
                views.setViewVisibility(ETA_LABEL_IDS[index], View.GONE)
            } else {
                hasEtaLabel = true
                views.setViewVisibility(ETA_LABEL_IDS[index], View.VISIBLE)
                views.setTextViewText(ETA_LABEL_IDS[index], label)
            }
        }

        // 下一班資訊：只寫「次班 N 分」；label／number／unit 三段字體層級，避免同主 ETA 爭
        if (secondaryEta != null) {
            views.setViewVisibility(ETA_NEXT_IDS[index], View.VISIBLE)
            views.setTextViewText(ETA_NEXT_IDS[index], styledNextText(context, secondaryEta))
            views.setTextColor(ETA_NEXT_IDS[index], ContextCompat.getColor(context, R.color.widget_eta_blue_soft))
        } else {
            views.setViewVisibility(ETA_NEXT_IDS[index], View.GONE)
        }

        views.setOnClickPendingIntent(rowId, openRouteIntent(context, fav))
        return WidgetLogic.favoriteRowHeightDp(
            fontScale = context.resources.configuration.fontScale,
            hasSecondaryEta = secondaryEta != null,
            hasEtaLabel = hasEtaLabel
        )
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


    /** 直屏用 maxHeight、橫屏用 minHeight；launcher 只其中一個有值時 fallback 另一個。 */
    private fun widgetHeightDp(context: Context, options: Bundle?): Int? {
        if (options == null) return null
        val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        val maxH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val h = WidgetLogic.widgetHeightDp(minH, maxH, landscape)
        return if (h > 0) h else null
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

    /** 將方案 A 計算出嘅額外高度平均加到收藏行上下 padding（每邊一半），內容保持垂直居中。 */
    private fun applyRowFillPadding(context: Context, views: RemoteViews, rowId: Int, extraDp: Int) {
        val half = extraDp / 2
        val topDp = 3f + half
        val bottomDp = 3f + (extraDp - half)
        val dm = context.resources.displayMetrics
        val topPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, topDp, dm).toInt()
        val bottomPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, bottomDp, dm).toInt()
        views.setViewPadding(rowId, 0, topPx, 0, bottomPx)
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
        val intent = Intent(context, BusWidgetProvider::class.java).apply {
            action = BusWidgetProvider.ACTION_REFRESH
        }
        return PendingIntent.getBroadcast(
            context,
            9001,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}