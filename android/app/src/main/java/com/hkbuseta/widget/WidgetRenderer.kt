package com.hkbuseta.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
    private const val MAX_ROWS = 5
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
        val updatedAt = snapshots.values.maxOfOrNull { it.updatedAt } ?: 0L
        for (id in ids) {
            try {
                val views = buildViews(context, id, favorites, snapshots, updatedAt, refreshing, manager)
                manager.updateAppWidget(id, views)
            } catch (e: Exception) {
                // 單一小工具出錯唔影響其他
            }
        }
    }

    fun renderWidget(context: Context, appWidgetId: Int) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val favorites = WidgetStore.getFavorites(context)
        val snapshots = WidgetStore.getSnapshots(context)
        val updatedAt = snapshots.values.maxOfOrNull { it.updatedAt } ?: 0L
        try {
            val views = buildViews(context, appWidgetId, favorites, snapshots, updatedAt, false, manager)
            manager.updateAppWidget(appWidgetId, views)
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun buildViews(
        context: Context,
        appWidgetId: Int,
        favorites: List<WidgetFavorite>,
        snapshots: Map<String, WidgetDisplay>,
        updatedAt: Long,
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
        val autoRows = config == null || config.maxRows == 0
        var maxRows = rowsForWidget(config, options)

        views.setTextViewText(R.id.widget_title, context.getString(R.string.widget_name))

        val statusText = when {
            refreshing -> context.getString(R.string.widget_updating)
            updatedAt > 0L -> {
                val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(updatedAt))
                val ageMin = (System.currentTimeMillis() - updatedAt) / 60_000L
                if (ageMin >= 20) {
                    context.getString(R.string.widget_updated_stale, time)
                } else {
                    context.getString(R.string.widget_updated_at, time)
                }
            }
            else -> context.getString(R.string.widget_waiting)
        }
        views.setTextViewText(R.id.widget_status, statusText)

        // 紅點同「實時」只在資料夠新時顯示；超過 15 分鐘就明示已延遲，唔好扮實時
        val ageMin = if (updatedAt > 0L) (System.currentTimeMillis() - updatedAt) / 60_000L else Long.MAX_VALUE
        val fresh = updatedAt > 0L && ageMin < 15L
        views.setViewVisibility(R.id.widget_live_dot, if (fresh) View.VISIBLE else View.GONE)
        val realtimeText = if (updatedAt > 0L && !fresh) {
            context.getString(R.string.widget_delayed)
        } else {
            context.getString(R.string.widget_realtime)
        }
        views.setTextViewText(R.id.widget_realtime, realtimeText)

        val pool: List<WidgetFavorite> = if (config == null) {
            favorites
        } else {
            val selected = config.selectedKeys.toSet()
            if (selected.isEmpty()) favorites else favorites.filter { it.key in selected }
        }
        // 自動行數模式下，只要有 2 個收藏就至少顯示 2 行，避免高度估算過低只顯示 1 個
        if (autoRows && pool.size >= 2) {
            maxRows = maxOf(maxRows, 2)
        }
        val shown = pool.take(maxRows)

        if (favorites.isEmpty()) {
            showMessage(context, views, context.getString(R.string.widget_empty))
        } else if (pool.isEmpty()) {
            showMessage(context, views, context.getString(R.string.widget_selection_missing))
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

        if (shown.isNotEmpty() && pool.size > shown.size) {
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
    private fun showMessage(context: Context, views: RemoteViews, message: String) {
        views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
        views.setTextViewText(R.id.widget_empty, message)
        for (row in ROW_IDS) views.setViewVisibility(row, View.GONE)
        for (divider in DIVIDER_IDS) views.setViewVisibility(divider, View.GONE)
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

        // 右側到站：以絕對到站時間即時計剩餘分鐘（每分鐘 tick 會重新呼叫 bindRow）
        val now = System.currentTimeMillis()
        val eta1 = liveMinutes(disp?.eta1At, disp?.eta1, now)
        val eta2 = liveMinutes(disp?.eta2At, disp?.eta2, now)
        if (eta1 != null) {
            if (eta1 <= 1) {
                views.setTextViewText(ETA_NUM_IDS[index], context.getString(R.string.widget_eta_imminent))
                views.setViewVisibility(ETA_UNIT_IDS[index], View.GONE)
            } else {
                views.setTextViewText(ETA_NUM_IDS[index], eta1.toString())
                views.setViewVisibility(ETA_UNIT_IDS[index], View.VISIBLE)
            }
            views.setTextColor(ETA_NUM_IDS[index], ContextCompat.getColor(context, R.color.widget_arrive))
        } else {
            views.setTextViewText(ETA_NUM_IDS[index], if (disp == null) "…" else "—")
            views.setViewVisibility(ETA_UNIT_IDS[index], View.GONE)
            views.setTextColor(ETA_NUM_IDS[index], ContextCompat.getColor(context, R.color.widget_sub))
        }

        // 下一班資訊（第一班趕唔切時尤其有用）
        if (eta2 != null) {
            views.setViewVisibility(ETA_NEXT_IDS[index], View.VISIBLE)
            val secondVerdict = liveVerdict(fav, eta2)
            val (secondLabel, secondColor, _) = verdictUi(context, secondVerdict)
            if (secondLabel.isNotBlank()) {
                views.setTextViewText(
                    ETA_NEXT_IDS[index],
                    context.getString(R.string.widget_next_with_verdict, eta2, secondLabel)
                )
                views.setTextColor(ETA_NEXT_IDS[index], ContextCompat.getColor(context, secondColor))
            } else {
                views.setTextViewText(ETA_NEXT_IDS[index], context.getString(R.string.widget_next_short, eta2))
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
                eta1 != null -> liveVerdict(fav, eta1)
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

    /** 有絕對到站時間就用它計；已過站超過 1 分鐘就當作冇班次；舊版快照先回退到儲存嘅分鐘數。 */
    private fun liveMinutes(etaAt: Long?, fallback: Int?, now: Long): Int? {
        if (etaAt != null) {
            if (now > etaAt + 60_000L) return null
            val m = ((etaAt - now) / 60_000L).toInt()
            return if (m < 0) 0 else m
        }
        return fallback
    }

    private fun liveVerdict(fav: WidgetFavorite, etaMin: Int): String {
        val walk = fav.walkMin ?: return "noloc"
        val margin = etaMin - walk
        return when {
            margin >= 2 -> "ok"
            margin >= 0 -> "tight"
            else -> "miss"
        }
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

    private fun rowsForWidget(config: WidgetConfig?, options: Bundle?): Int {
        if (options != null) {
            val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            val maxH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
            val h = if (minH > 0) minH else maxH
            if (h > 0) {
                val byHeight = when {
                    h < 120 -> 1
                    h < 205 -> 2
                    h < 275 -> 3
                    h < 345 -> 4
                    else -> 5
                }
                val limit = config?.maxRows ?: 0
                return if (limit in 1..MAX_ROWS) minOf(byHeight, limit) else byHeight
            }
        }
        val limit = config?.maxRows ?: 0
        return if (limit in 1..MAX_ROWS) limit else minOf(3, MAX_ROWS)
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
        val requestCode = 9100 + (fav.key.hashCode() and 0x3ff)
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