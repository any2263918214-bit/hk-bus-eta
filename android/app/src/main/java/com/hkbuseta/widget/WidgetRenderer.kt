package com.hkbuseta.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    private val VERDICT_IDS = intArrayOf(
        R.id.verdict1, R.id.verdict2, R.id.verdict3, R.id.verdict4, R.id.verdict5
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
        val maxRows = rowsForWidgetHeight(config, options)

        views.setTextViewText(R.id.widget_title, context.getString(R.string.widget_name))

        val pool: List<WidgetFavorite> = if (config == null) {
            favorites
        } else {
            val selected = config.selectedKeys.toSet()
            if (selected.isEmpty()) favorites else favorites.filter { it.key in selected }
        }
        // 嚴格跟返小工具實際高度顯示行數，唔再強制 2 行；否則 4×2 會裁咗第二行。
        val shown = pool.take(maxRows)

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
            }
            else -> {
                views.setViewVisibility(R.id.widget_realtime, View.VISIBLE)
                views.setTextViewText(R.id.widget_realtime, context.getString(R.string.widget_realtime))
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
            for (i in 0 until MAX_ROWS) {
                if (i < shown.size) {
                    bindRow(context, views, i, shown[i], snapshots[shown[i].key])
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

        // 4×2（約 110dp）只夠放 1 行，唔加 footer 以免底線文字被裁切。
        if (maxRows > 1 && shown.isNotEmpty() && pool.size > shown.size) {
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

        val neutral = ContextCompat.getColor(context, R.color.widget_neutral)
        val primary = ContextCompat.getColor(context, R.color.widget_primary)
        val tightColor = ContextCompat.getColor(context, R.color.badge_tight_text)
        val missColor = ContextCompat.getColor(context, R.color.badge_miss_text)

        if (snap == null) {
            views.setViewVisibility(R.id.commute_route_no, View.GONE)
            views.setViewVisibility(R.id.commute_route_dest, View.GONE)
            views.setViewVisibility(R.id.commute_meta, View.GONE)
            views.setViewVisibility(R.id.commute_eta_col, View.GONE)
            views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_unset))
            views.setTextColor(R.id.commute_dec, neutral)
            views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_unset))
            return
        }

        // 頂行：路線號 + 方向 + 「去站 · 車程 · 落車」數字
        views.setViewVisibility(R.id.commute_route_no, View.VISIBLE)
        views.setTextViewText(R.id.commute_route_no, snap.routeNo)
        if (snap.routeDest.isBlank()) {
            views.setViewVisibility(R.id.commute_route_dest, View.GONE)
        } else {
            views.setViewVisibility(R.id.commute_route_dest, View.VISIBLE)
            views.setTextViewText(R.id.commute_route_dest, context.getString(R.string.widget_commute_to, snap.routeDest))
        }
        val parts = ArrayList<String>()
        snap.walkMin?.let { parts.add(context.getString(R.string.widget_commute_meta_walk, it)) }
        snap.rideMin?.let { parts.add(context.getString(R.string.widget_commute_meta_ride, it)) }
        if (snap.hasDest) snap.postWalkMin?.let { parts.add(context.getString(R.string.widget_commute_meta_post, it)) }
        if (parts.isEmpty()) {
            views.setViewVisibility(R.id.commute_meta, View.GONE)
        } else {
            views.setViewVisibility(R.id.commute_meta, View.VISIBLE)
            views.setTextViewText(R.id.commute_meta, parts.joinToString(" · "))
        }

        val (wd, nowMin) = CommuteLogic.hkNow(nowMs)
        val etasMin = if (eta == null || eta.failed) emptyList() else CommuteLogic.etaMinutes(eta.etasAt, nowMs)
        val firstEta: Int? = etasMin.firstOrNull()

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
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_arrive))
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
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_sub))
                views.setViewVisibility(R.id.commute_eta_at, View.GONE)
            }
            eta.failed -> {
                views.setTextViewText(R.id.commute_eta_num, "—")
                views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_eta_dim))
                views.setViewVisibility(R.id.commute_eta_at, View.VISIBLE)
                views.setTextViewText(R.id.commute_eta_at, context.getString(R.string.widget_commute_eta_failed))
            }
            else -> {
                views.setTextViewText(R.id.commute_eta_num, "—")
                views.setViewVisibility(R.id.commute_eta_unit, View.GONE)
                views.setTextColor(R.id.commute_eta_num, ContextCompat.getColor(context, R.color.widget_eta_dim))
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
            views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_loading))
            views.setTextColor(R.id.commute_dec, neutral)
            views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_loading))
            return
        }
        if (eta.failed && etasMin.isEmpty()) {
            views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_noeta))
            views.setTextColor(R.id.commute_dec, neutral)
            views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_failed))
            return
        }

        val target = if (snap.hasDest && snap.destName.isNotBlank()) snap.destName else snap.alightName
        val d = CommuteLogic.decide(
            deadline = snap.deadline, days = snap.days, bufferMin = snap.bufferMin,
            wd = wd, nowMin = nowMin, etasIn = etasMin,
            walkMin = snap.walkMin, rideMin = snap.rideMin, postWalkMin = snap.postWalkMin,
            hasDest = snap.hasDest
        )
        val deadlineClock = CommuteLogic.clock(d.deadlineAbs ?: 0)
        when (d.state) {
            "go" -> {
                views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_go))
                views.setTextColor(R.id.commute_dec, primary)
                views.setTextViewText(R.id.commute_sub,
                    context.getString(R.string.widget_commute_sub_deadline, deadlineClock, target))
            }
            "wait" -> {
                val wait = d.waitMin ?: 0
                views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_wait, wait))
                views.setTextColor(R.id.commute_dec, primary)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_wait,
                    CommuteLogic.clock(nowMin + wait), deadlineClock))
            }
            "tight" -> {
                views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_tight))
                views.setTextColor(R.id.commute_dec, tightColor)
                views.setTextViewText(R.id.commute_sub,
                    context.getString(R.string.widget_commute_sub_deadline, deadlineClock, target))
            }
            "miss" -> {
                views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_miss))
                views.setTextColor(R.id.commute_dec, missColor)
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
                views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_off))
                views.setTextColor(R.id.commute_dec, neutral)
                views.setTextViewText(R.id.commute_sub,
                    context.getString(R.string.widget_commute_sub_deadline, deadlineClock, target))
            }
            "noeta" -> {
                views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_noeta))
                views.setTextColor(R.id.commute_dec, neutral)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_noeta))
            }
            "nowalk" -> {
                views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_nowalk))
                views.setTextColor(R.id.commute_dec, neutral)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_nowalk))
            }
            "notime" -> {
                views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_notime))
                views.setTextColor(R.id.commute_dec, neutral)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_notime))
            }
            "nodestwalk" -> {
                views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_nodestwalk))
                views.setTextColor(R.id.commute_dec, neutral)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_nodestwalk))
            }
            else -> {
                views.setTextViewText(R.id.commute_dec, context.getString(R.string.widget_commute_badconfig))
                views.setTextColor(R.id.commute_dec, neutral)
                views.setTextViewText(R.id.commute_sub, context.getString(R.string.widget_commute_sub_badconfig))
            }
        }
    }

    private fun bindRow(
        context: Context,
        views: RemoteViews,
        index: Int,
        fav: WidgetFavorite,
        disp: WidgetDisplay?
    ) {
        val rowId = ROW_IDS[index]
        views.setViewVisibility(rowId, View.VISIBLE)

        // 路線公司色牌：小巴綠、九巴紅、城巴黃、龍運橙、嶼巴青、港鐵巴士酒紅
        val chipId = CHIP_IDS[index]
        views.setTextViewText(chipId, fav.routeNo.ifBlank { "—" })
        val (chipDrawable, chipTextColor) = chipStyle(fav.co)
        views.setInt(chipId, "setBackgroundResource", chipDrawable)
        views.setTextColor(chipId, ContextCompat.getColor(context, chipTextColor))

        // 大號粗體方向＋灰色站名
        val dest = fav.dest.ifBlank { fav.destEn }.ifBlank { "—" }
        views.setTextViewText(DEST_IDS[index], dest)
        views.setTextViewText(STOP_IDS[index], fav.stopName.ifBlank { "—" })

        // 右側到站：以絕對到站時間即時計剩餘分鐘（每分鐘 tick 會重新呼叫 bindRow）。
        // 第一班過站後把仍然有效的第二班提升為主 ETA，避免顯示「—」但錯過下一班。
        val now = System.currentTimeMillis()
        val eta1Live = WidgetLogic.liveMinutes(disp?.eta1At, disp?.eta1, now)
        val eta2Live = WidgetLogic.liveMinutes(disp?.eta2At, disp?.eta2, now)
        val (primaryEta, secondaryEta) = WidgetLogic.promoteEtas(eta1Live, eta2Live)
        if (primaryEta != null) {
            if (primaryEta <= 1) {
                views.setTextViewText(ETA_NUM_IDS[index], context.getString(R.string.widget_eta_imminent))
                views.setViewVisibility(ETA_UNIT_IDS[index], View.GONE)
            } else {
                views.setTextViewText(ETA_NUM_IDS[index], primaryEta.toString())
                views.setViewVisibility(ETA_UNIT_IDS[index], View.VISIBLE)
            }
            views.setTextColor(ETA_NUM_IDS[index], ContextCompat.getColor(context, R.color.widget_arrive))
            views.setTextViewText(ETA_LABEL_IDS[index], context.getString(R.string.widget_arrive_label))
        } else {
            views.setTextViewText(ETA_NUM_IDS[index], if (disp == null) "…" else "—")
            views.setViewVisibility(ETA_UNIT_IDS[index], View.GONE)
            views.setTextColor(ETA_NUM_IDS[index], ContextCompat.getColor(context, R.color.widget_sub))
            val label = if (disp?.verdict == "none") {
                context.getString(R.string.widget_no_buses)
            } else {
                context.getString(R.string.widget_arrive_label)
            }
            views.setTextViewText(ETA_LABEL_IDS[index], label)
        }

        // 下一班資訊（第一班趕唔切時尤其有用）
        if (secondaryEta != null) {
            views.setViewVisibility(ETA_NEXT_IDS[index], View.VISIBLE)
            val secondVerdict = WidgetLogic.liveVerdict(fav.walkMin, secondaryEta)
            val (secondLabel, secondColor, _) = verdictUi(context, secondVerdict)
            if (secondLabel.isNotBlank()) {
                views.setTextViewText(
                    ETA_NEXT_IDS[index],
                    context.getString(R.string.widget_next_with_verdict, secondaryEta, secondLabel)
                )
                views.setTextColor(ETA_NEXT_IDS[index], ContextCompat.getColor(context, secondColor))
            } else {
                views.setTextViewText(ETA_NEXT_IDS[index], context.getString(R.string.widget_next_short, secondaryEta))
                views.setTextColor(ETA_NEXT_IDS[index], ContextCompat.getColor(context, R.color.widget_sub))
            }
        } else {
            views.setViewVisibility(ETA_NEXT_IDS[index], View.GONE)
        }

        // 趕得上／偏緊／趕唔切 膠囊：每次重畫都按最新剩餘分鐘同步行時間重算
        val verdictId = VERDICT_IDS[index]
        if (disp == null) {
            views.setViewVisibility(verdictId, View.VISIBLE)
            views.setTextViewText(verdictId, context.getString(R.string.widget_verdict_wait))
            views.setTextColor(verdictId, ContextCompat.getColor(context, R.color.badge_muted_text))
            views.setInt(verdictId, "setBackgroundResource", R.drawable.badge_muted)
        } else {
            val currentVerdict = when {
                primaryEta != null -> WidgetLogic.liveVerdict(fav.walkMin, primaryEta)
                disp.verdict == "none" -> ""
                disp.verdict == "ok" || disp.verdict == "tight" || disp.verdict == "miss" -> ""
                else -> disp.verdict
            }
            val (resText, colorRes, bgRes) = verdictUi(context, currentVerdict)
            if (resText.isBlank()) {
                views.setViewVisibility(verdictId, View.GONE)
            } else {
                views.setViewVisibility(verdictId, View.VISIBLE)
                views.setTextViewText(verdictId, resText)
                views.setTextColor(verdictId, ContextCompat.getColor(context, colorRes))
                views.setInt(verdictId, "setBackgroundResource", bgRes)
            }
        }

        views.setOnClickPendingIntent(rowId, openRouteIntent(context, fav))
    }

    private fun chipStyle(co: String): Pair<Int, Int> {
        return when (co.uppercase(Locale.US)) {
            "KMB" -> R.drawable.chip_kmb to android.R.color.white
            "CTB" -> R.drawable.chip_ctb to R.color.widget_chip_dark
            "LWB" -> R.drawable.chip_lwb to android.R.color.white
            "NLB" -> R.drawable.chip_nlb to android.R.color.white
            "GMB" -> R.drawable.chip_gmb to android.R.color.white
            "MTR" -> R.drawable.chip_mtr to android.R.color.white
            else -> R.drawable.chip_default to android.R.color.white
        }
    }

    private fun verdictUi(context: Context, verdict: String): Triple<String, Int, Int> {
        return when (verdict) {
            "ok" -> Triple(context.getString(R.string.widget_verdict_ok), R.color.badge_ok_text, R.drawable.badge_ok)
            "tight" -> Triple(context.getString(R.string.widget_verdict_tight), R.color.badge_tight_text, R.drawable.badge_tight)
            "miss" -> Triple(context.getString(R.string.widget_verdict_miss), R.color.badge_miss_text, R.drawable.badge_miss)
            "noloc" -> Triple(context.getString(R.string.widget_verdict_noloc), R.color.widget_sub, R.drawable.badge_muted)
            "error" -> Triple(context.getString(R.string.widget_verdict_error), R.color.badge_miss_text, R.drawable.badge_miss)
            "unsupported" -> Triple(context.getString(R.string.widget_verdict_unsupported), R.color.widget_sub, R.drawable.badge_muted)
            else -> Triple("", R.color.widget_sub, R.drawable.badge_muted)
        }
    }

    private fun rowsForWidgetHeight(config: WidgetConfig?, options: Bundle?): Int {
        val height = if (options != null) {
            val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            val maxH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
            if (minH > 0) minH else maxH
        } else 0
        // 開咗出門教練（Pro）就扣返頂部嗰行高度，免得收藏行被裁切
        return WidgetLogic.rowsForWidget(
            config?.maxRows,
            if (height > 0) height else null,
            config?.showCommute == true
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