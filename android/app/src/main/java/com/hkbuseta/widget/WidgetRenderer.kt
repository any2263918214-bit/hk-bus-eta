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
 * v2：每個小工具獨立揀收藏、按高度自適應 1–5 行、顯示更新時間，並支援空狀態／配置失效提示。
 */
object WidgetRenderer {
    private const val MAX_ROWS = 5
    private val ROW_IDS = intArrayOf(
        R.id.row1, R.id.row2, R.id.row3, R.id.row4, R.id.row5
    )
    private val ROUTE_IDS = intArrayOf(
        R.id.route1, R.id.route2, R.id.route3, R.id.route4, R.id.route5
    )
    private val ETA_IDS = intArrayOf(
        R.id.eta1, R.id.eta2, R.id.eta3, R.id.eta4, R.id.eta5
    )
    private val VERDICT_IDS = intArrayOf(
        R.id.verdict1, R.id.verdict2, R.id.verdict3, R.id.verdict4, R.id.verdict5
    )
    private val WALK_IDS = intArrayOf(
        R.id.walk1, R.id.walk2, R.id.walk3, R.id.walk4, R.id.walk5
    )
    private val ETA2_IDS = intArrayOf(
        R.id.eta2v1, R.id.eta2v2, R.id.eta2v3, R.id.eta2v4, R.id.eta2v5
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
        val maxRows = rowsForWidget(config, options)

        val titleView = views
        titleView.setTextViewText(R.id.widget_title, context.getString(R.string.widget_name))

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

        val pool: List<WidgetFavorite> = if (config == null) {
            favorites
        } else {
            val selected = config.selectedKeys.toSet()
            if (selected.isEmpty()) favorites else favorites.filter { it.key in selected }
        }
        val shown = pool.take(maxRows)
        val unfilled = MAX_ROWS - shown.size

        if (favorites.isEmpty()) {
            showMessage(context, views, context.getString(R.string.widget_empty), unfilled)
        } else if (pool.isEmpty()) {
            showMessage(context, views, context.getString(R.string.widget_selection_missing), unfilled)
        } else {
            for (i in 0 until MAX_ROWS) {
                if (i < shown.size) {
                    bindRow(context, views, i, shown[i], snapshots[shown[i].key])
                } else {
                    views.setViewVisibility(ROW_IDS[i], View.GONE)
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

    /** 無收藏／配置失效時，用第一行顯示提示，其餘行隱藏。 */
    private fun showMessage(context: Context, views: RemoteViews, message: String, unfilledRows: Int) {
        views.setViewVisibility(ROW_IDS[0], View.VISIBLE)
        views.setTextViewText(ROUTE_IDS[0], message)
        views.setTextColor(ROUTE_IDS[0], ContextCompat.getColor(context, R.color.widget_sub))
        views.setTextViewText(ETA_IDS[0], "")
        views.setViewVisibility(ETA2_IDS[0], View.GONE)
        views.setTextViewText(VERDICT_IDS[0], "")
        views.setViewVisibility(VERDICT_IDS[0], View.GONE)
        views.setTextViewText(WALK_IDS[0], "")
        views.setOnClickPendingIntent(ROW_IDS[0], openAppIntent(context))
        // 訊息行唔需要預留太多高度，其他行隱藏
        for (i in 1 until MAX_ROWS) {
            views.setViewVisibility(ROW_IDS[i], View.GONE)
        }
        if (unfilledRows > 0) {
            // 保持版面唔會跳動：如果小工具好高，訊息仍然只佔第一行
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
        views.setTextColor(ROUTE_IDS[index], ContextCompat.getColor(context, R.color.widget_ink))

        val label = listOf(fav.routeNo, fav.stopName)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
            .ifBlank { "—" }
        views.setTextViewText(ROUTE_IDS[index], label)

        val eta1 = disp?.eta1
        if (eta1 != null) {
            views.setTextViewText(ETA_IDS[index], context.getString(R.string.widget_minutes_short, eta1))
            views.setTextColor(ETA_IDS[index], ContextCompat.getColor(context, R.color.widget_ink))
        } else {
            val placeholder = when {
                disp == null -> "…"
                disp.verdict == "error" -> "—"
                disp.verdict == "unsupported" -> "—"
                else -> "—"
            }
            views.setTextViewText(ETA_IDS[index], placeholder)
            views.setTextColor(ETA_IDS[index], ContextCompat.getColor(context, R.color.widget_sub))
        }

        // 步行距離／時間（由 App 前台定位計好後同步過嚟，Widget 唔會自己開 GPS）
        val walkMin = fav.walkMin
        val walkDist = fav.walkDist
        val walkText = when {
            walkMin == null -> context.getString(R.string.widget_walk_unknown)
            walkDist != null && walkDist > 0 -> formatWalk(context, walkDist, walkMin)
            else -> context.getString(R.string.widget_walk_min, walkMin)
        }
        views.setTextViewText(WALK_IDS[index], walkText)
        views.setTextColor(WALK_IDS[index], ContextCompat.getColor(context, R.color.widget_sub))

        val eta2 = disp?.eta2
        if (eta2 != null) {
            views.setViewVisibility(ETA2_IDS[index], View.VISIBLE)
            val secondVerdict = disp?.verdict2 ?: ""
            val (secondLabel, secondColor) = verdictUi(context, secondVerdict)
            if (secondLabel.isNotBlank()) {
                views.setTextViewText(
                    ETA2_IDS[index],
                    context.getString(R.string.widget_next_with_verdict, eta2, secondLabel)
                )
                views.setTextColor(ETA2_IDS[index], ContextCompat.getColor(context, secondColor))
            } else {
                views.setTextViewText(ETA2_IDS[index], context.getString(R.string.widget_next_short, eta2))
                views.setTextColor(ETA2_IDS[index], ContextCompat.getColor(context, R.color.widget_sub))
            }
        } else {
            views.setViewVisibility(ETA2_IDS[index], View.GONE)
        }

        if (disp == null) {
            views.setTextViewText(VERDICT_IDS[index], context.getString(R.string.widget_verdict_wait))
            views.setTextColor(VERDICT_IDS[index], ContextCompat.getColor(context, R.color.widget_sub))
        } else {
            val (resText, colorRes) = verdictUi(context, disp.verdict)
            if (resText.isBlank()) {
                views.setTextViewText(VERDICT_IDS[index], "")
            } else {
                views.setTextViewText(VERDICT_IDS[index], resText)
                views.setTextColor(VERDICT_IDS[index], ContextCompat.getColor(context, colorRes))
            }
        }

        views.setOnClickPendingIntent(rowId, openRouteIntent(context, fav))
    }

    private fun formatWalk(context: Context, distMeters: Int, walkMin: Int): String {
        return if (distMeters >= 1000) {
            val km = String.format(Locale.US, "%.1f", distMeters / 1000.0)
            context.getString(R.string.widget_walk_km, km, walkMin)
        } else {
            context.getString(R.string.widget_walk_m, distMeters, walkMin)
        }
    }

    private fun verdictUi(context: Context, verdict: String): Pair<String, Int> {
        return when (verdict) {
            "ok" -> context.getString(R.string.widget_verdict_ok) to R.color.badge_ok_text
            "tight" -> context.getString(R.string.widget_verdict_tight) to R.color.badge_tight_text
            "miss" -> context.getString(R.string.widget_verdict_miss) to R.color.badge_miss_text
            "noloc" -> context.getString(R.string.widget_verdict_noloc) to R.color.widget_sub
            "error" -> context.getString(R.string.widget_verdict_error) to R.color.badge_miss_text
            "unsupported" -> context.getString(R.string.widget_verdict_unsupported) to R.color.widget_sub
            "none" -> "" to R.color.widget_sub
            else -> "" to R.color.widget_sub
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
                    h < 160 -> 2
                    h < 220 -> 3
                    h < 280 -> 4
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