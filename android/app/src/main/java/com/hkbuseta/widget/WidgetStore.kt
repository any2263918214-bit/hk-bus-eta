package com.hkbuseta.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class WidgetFavorite(
    val key: String,
    val routeKey: String,
    val co: String,
    val routeNo: String,
    val bound: String,
    val stopKey: String,
    val stopId: String,
    val stopName: String,
    val dest: String,
    val destEn: String,
    val routeId: String,
    val routeSeq: Int,
    val href: String,
    val walkMin: Int?,
    val walkDist: Int?,
    val webEta: Int?,
    val webEtaAt: Long
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("key", key)
        o.put("routeKey", routeKey)
        o.put("co", co)
        o.put("routeNo", routeNo)
        o.put("bound", bound)
        o.put("stopKey", stopKey)
        o.put("stopId", stopId)
        o.put("stopName", stopName)
        o.put("dest", dest)
        o.put("destEn", destEn)
        o.put("routeId", routeId)
        o.put("routeSeq", routeSeq)
        o.put("href", href)
        if (walkMin != null) o.put("walkMin", walkMin)
        if (walkDist != null) o.put("walkDist", walkDist)
        if (webEta != null) o.put("webEta", webEta)
        o.put("webEtaAt", webEtaAt)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): WidgetFavorite = WidgetFavorite(
            key = o.optString("key"),
            routeKey = o.optString("routeKey"),
            co = o.optString("co"),
            routeNo = o.optString("routeNo"),
            bound = o.optString("bound", "O").ifBlank { "O" },
            stopKey = o.optString("stopKey"),
            stopId = o.optString("stopId"),
            stopName = o.optString("stopName"),
            dest = o.optString("dest"),
            destEn = o.optString("destEn"),
            routeId = o.optString("routeId"),
            routeSeq = o.optInt("routeSeq", 0),
            href = o.optString("href"),
            walkMin = optIntOrNull(o, "walkMin"),
            walkDist = optIntOrNull(o, "walkDist"),
            webEta = optIntOrNull(o, "webEta"),
            webEtaAt = o.optLong("webEtaAt", 0L)
        )

        private fun optIntOrNull(o: JSONObject, name: String): Int? {
            if (!o.has(name) || o.isNull(name)) return null
            return try {
                o.getInt(name)
            } catch (e: Exception) {
                null
            }
        }
    }
}

data class WidgetDisplay(
    val key: String,
    val eta1: Int?,
    val eta2: Int?,
    val verdict: String,
    val verdict2: String = "",
    val updatedAt: Long,
    val eta1At: Long? = null,
    val eta2At: Long? = null
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("key", key)
        if (eta1 != null) o.put("eta1", eta1)
        if (eta2 != null) o.put("eta2", eta2)
        if (eta1At != null) o.put("eta1At", eta1At)
        if (eta2At != null) o.put("eta2At", eta2At)
        o.put("verdict", verdict)
        if (verdict2.isNotBlank()) o.put("verdict2", verdict2)
        o.put("updatedAt", updatedAt)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): WidgetDisplay = WidgetDisplay(
            key = o.optString("key"),
            eta1 = optIntOrNull(o, "eta1"),
            eta2 = optIntOrNull(o, "eta2"),
            verdict = o.optString("verdict", "none"),
            verdict2 = o.optString("verdict2", ""),
            updatedAt = o.optLong("updatedAt", 0L),
            eta1At = optLongOrNull(o, "eta1At"),
            eta2At = optLongOrNull(o, "eta2At")
        )

        private fun optIntOrNull(o: JSONObject, name: String): Int? {
            if (!o.has(name) || o.isNull(name)) return null
            return try {
                o.getInt(name)
            } catch (e: Exception) {
                null
            }
        }

        private fun optLongOrNull(o: JSONObject, name: String): Long? {
            if (!o.has(name) || o.isNull(name)) return null
            return try {
                o.getLong(name)
            } catch (e: Exception) {
                null
            }
        }
    }
}

/** 每個桌面小工具獨立嘅設定：揀邊幾個收藏、最多顯示幾行（0 = 跟小工具高度自動）。 */
data class WidgetConfig(
    val selectedKeys: List<String>,
    val maxRows: Int = 0
) {
    fun toJson(): JSONObject {
        val keys = JSONArray()
        selectedKeys.forEach { keys.put(it) }
        return JSONObject()
            .put("selectedKeys", keys)
            .put("maxRows", maxRows)
    }

    companion object {
        fun fromJson(o: JSONObject): WidgetConfig {
            val keys = ArrayList<String>()
            val arr = o.optJSONArray("selectedKeys") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val k = arr.optString(i)
                if (k.isNotBlank()) keys.add(k)
            }
            return WidgetConfig(keys, o.optInt("maxRows", 0).coerceIn(0, 5))
        }
    }
}

/**
 * 用 SharedPreferences 保存網頁同步過來嘅收藏、步行時間、小工具快照同每個小工具嘅設定。
 * 所有元件（WebView Bridge、Worker、WidgetProvider、設定頁）都經呢度讀寫，避免資料唔一致。
 */
object WidgetStore {
    private const val PREFS = "hk_widget_prefs"
    private const val KEY_FAVORITES = "favorites"
    private const val KEY_SNAPSHOTS = "snapshots"
    private const val KEY_LAST_SYNC = "lastSyncAt"
    private const val KEY_CONFIG_PREFIX = "widget_cfg_"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 回傳同步後嘅收藏數；解析失敗回傳 -1。 */
    fun saveSync(context: Context, json: String): Int {
        return try {
            val root = JSONObject(json)
            val arr = root.optJSONArray("favorites") ?: JSONArray()
            // 網頁喺定位未就緒時會送 walkMin=null；若舊收藏已经有步行時間，保留舊值，
            // 避免一次無定位同步令全部「趕得上／趕唔切」退化成「先開 App 定位」。
            val prevByKey = getFavorites(context).associateBy { it.key }
            val dedup = LinkedHashMap<String, WidgetFavorite>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                var fav = WidgetFavorite.fromJson(o)
                if (fav.key.isBlank() || fav.routeNo.isBlank() || fav.stopId.isBlank()) continue
                val prev = prevByKey[fav.key]
                if (prev != null) {
                    fav = fav.copy(
                        walkMin = fav.walkMin ?: prev.walkMin,
                        walkDist = fav.walkDist ?: prev.walkDist,
                        webEta = fav.webEta ?: prev.webEta,
                        webEtaAt = if (fav.webEta != null) fav.webEtaAt else prev.webEtaAt
                    )
                }
                dedup[fav.key] = fav
            }
            val out = JSONArray()
            dedup.values.forEach { out.put(it.toJson()) }
            prefs(context).edit()
                .putString(KEY_FAVORITES, out.toString())
                .putLong(KEY_LAST_SYNC, root.optLong("updatedAt", System.currentTimeMillis()))
                .apply()
            out.length()
        } catch (e: Exception) {
            -1
        }
    }

    fun getFavorites(context: Context): List<WidgetFavorite> {
        val raw = prefs(context).getString(KEY_FAVORITES, "[]") ?: "[]"
        val out = ArrayList<WidgetFavorite>()
        val seen = HashSet<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val fav = WidgetFavorite.fromJson(o)
                if (fav.key.isNotBlank() && seen.add(fav.key)) out.add(fav)
            }
        } catch (e: Exception) {
            // 資料損壞時當作未有收藏，下次網頁同步會再寫入
        }
        return out
    }

    /**
     * 只回傳目前各小工具真正有機會顯示的收藏（每個小工具最多前 MAX_ROWS 個），
     * 避免每分鐘向官方 API 請求未顯示的收藏。冇任何小工具時回傳空集合。
     */
    fun getDisplayedFavorites(context: Context): List<WidgetFavorite> {
        val favorites = getFavorites(context)
        if (favorites.isEmpty()) return emptyList()
        val app = context.applicationContext
        val ids = try {
            val manager = AppWidgetManager.getInstance(app)
            manager?.getAppWidgetIds(ComponentName(app, BusWidgetProvider::class.java))
        } catch (e: Exception) {
            null
        }
        if (ids == null || ids.isEmpty()) return emptyList()
        val out = LinkedHashMap<String, WidgetFavorite>()
        for (id in ids) {
            val config = getConfig(app, id)
            val pool = if (config == null) {
                favorites
            } else {
                val selected = config.selectedKeys.toSet()
                if (selected.isEmpty()) favorites else favorites.filter { it.key in selected }
            }
            // Renderer 任何高度／設定都唔會顯示超過 MAX_ROWS 行，取頭 MAX_ROWS 已覆蓋所有可能顯示的項目。
            pool.take(WidgetLogic.MAX_ROWS).forEach { out[it.key] = it }
        }
        return out.values.toList()
    }

    fun saveSnapshots(context: Context, list: List<WidgetDisplay>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(context).edit().putString(KEY_SNAPSHOTS, arr.toString()).apply()
    }

    fun getSnapshots(context: Context): Map<String, WidgetDisplay> {
        val raw = prefs(context).getString(KEY_SNAPSHOTS, "[]") ?: "[]"
        val out = HashMap<String, WidgetDisplay>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val d = WidgetDisplay.fromJson(o)
                if (d.key.isNotBlank()) out[d.key] = d
            }
        } catch (e: Exception) {
            // ignore
        }
        return out
    }

    fun lastSyncAt(context: Context): Long = prefs(context).getLong(KEY_LAST_SYNC, 0L)

    // ---------- 每個小工具獨立設定 ----------
    fun getConfig(context: Context, appWidgetId: Int): WidgetConfig? {
        if (appWidgetId <= 0 || appWidgetId == android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID) return null
        val raw = prefs(context).getString(KEY_CONFIG_PREFIX + appWidgetId, null) ?: return null
        return try {
            WidgetConfig.fromJson(JSONObject(raw))
        } catch (e: Exception) {
            null
        }
    }

    fun saveConfig(context: Context, appWidgetId: Int, config: WidgetConfig) {
        if (appWidgetId <= 0 || appWidgetId == android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID) return
        prefs(context).edit()
            .putString(KEY_CONFIG_PREFIX + appWidgetId, config.toJson().toString())
            .apply()
    }

    fun deleteConfig(context: Context, appWidgetId: Int) {
        prefs(context).edit().remove(KEY_CONFIG_PREFIX + appWidgetId).apply()
    }

    /** 桌面備份還原後 widget id 會轉新，將舊設定搬到新 id。 */
    fun restoreConfigs(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        val edit = prefs(context).edit()
        val count = minOf(oldWidgetIds.size, newWidgetIds.size)
        for (i in 0 until count) {
            val oldId = oldWidgetIds[i]
            val newId = newWidgetIds[i]
            val raw = prefs(context).getString(KEY_CONFIG_PREFIX + oldId, null) ?: continue
            edit.putString(KEY_CONFIG_PREFIX + newId, raw)
            edit.remove(KEY_CONFIG_PREFIX + oldId)
        }
        edit.apply()
    }
}