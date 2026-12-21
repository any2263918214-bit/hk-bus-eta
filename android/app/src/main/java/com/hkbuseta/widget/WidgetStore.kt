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
    val walkDist: Int?
) {
    /** 會影響官方 ETA 請求／顯示身分嘅欄位；步行分鐘只隨位置變，唔應該觸發強制 REPLACE 取消進行中 Worker。 */
    fun etaIdentity(): String = listOf(
        key, routeKey, co, routeNo, bound, stopId, routeId, routeSeq.toString(), href
    ).joinToString("|")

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
            walkDist = optIntOrNull(o, "walkDist")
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
    val updatedAt: Long,
    val eta1At: Long? = null,
    val eta2At: Long? = null,
    /** 官方班次備註（例如「原定班次」「未開出」「行車受阻」），如實顯示唔當實時。 */
    val remark1: String = "",
    val remark2: String = "",
    val scheduled1: Boolean = false,
    val scheduled2: Boolean = false,
    /** 官方無班次原因（例如港鐵巴士「停止服務」）。 */
    val note: String = ""
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("key", key)
        if (eta1 != null) o.put("eta1", eta1)
        if (eta2 != null) o.put("eta2", eta2)
        if (eta1At != null) o.put("eta1At", eta1At)
        if (eta2At != null) o.put("eta2At", eta2At)
        o.put("verdict", verdict)
        o.put("updatedAt", updatedAt)
        if (remark1.isNotBlank()) o.put("remark1", remark1)
        if (remark2.isNotBlank()) o.put("remark2", remark2)
        if (scheduled1) o.put("scheduled1", true)
        if (scheduled2) o.put("scheduled2", true)
        if (note.isNotBlank()) o.put("note", note)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): WidgetDisplay = WidgetDisplay(
            key = o.optString("key"),
            eta1 = optIntOrNull(o, "eta1"),
            eta2 = optIntOrNull(o, "eta2"),
            verdict = o.optString("verdict", "none"),
            updatedAt = o.optLong("updatedAt", 0L),
            eta1At = optLongOrNull(o, "eta1At"),
            eta2At = optLongOrNull(o, "eta2At"),
            remark1 = o.optString("remark1", ""),
            remark2 = o.optString("remark2", ""),
            scheduled1 = o.optBoolean("scheduled1", false),
            scheduled2 = o.optBoolean("scheduled2", false),
            note = o.optString("note", "")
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

/** 每個桌面小工具獨立嘅設定：揀邊幾個收藏、最多顯示幾行（0 = 跟小工具高度自動）、要唔要頂部「出門教練」嗰行。 */
data class WidgetConfig(
    val selectedKeys: List<String>,
    val maxRows: Int = 0,
    val showCommute: Boolean = false
) {
    fun toJson(): JSONObject {
        val keys = JSONArray()
        selectedKeys.forEach { keys.put(it) }
        return JSONObject()
            .put("selectedKeys", keys)
            .put("maxRows", maxRows)
            .put("showCommute", showCommute)
    }

    companion object {
        fun fromJson(o: JSONObject): WidgetConfig {
            val keys = ArrayList<String>()
            val arr = o.optJSONArray("selectedKeys") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val k = arr.optString(i)
                if (k.isNotBlank()) keys.add(k)
            }
            return WidgetConfig(
                keys,
                o.optInt("maxRows", 0).coerceIn(0, 5),
                o.optBoolean("showCommute", false)
            )
        }
    }
}

/**
 * 網頁同步過來嘅「出門教練」設定快照（v2.12）。
 * 小工具頂部嗰行「出門教練」用佢同官方 ETA 即時判斷「而家走／等幾分鐘／偏緊／趕唔上」，
 * 判斷規則同 App 內 commuteDecide 一致。
 */
data class CommuteSnapshot(
    val routeKey: String,
    val co: String,
    val routeNo: String,
    val bound: String,
    val routeDest: String = "",
    val destEn: String = "",
    val routeId: String = "",
    val routeSeq: Int = 0,
    val boardStop: String = "",
    val boardStopId: String,
    val boardName: String = "",
    val boardLa: Double = Double.NaN,
    val boardLo: Double = Double.NaN,
    val destLa: Double = Double.NaN,
    val destLo: Double = Double.NaN,
    val alightStop: String = "",
    val alightName: String = "",
    val alightLa: Double = Double.NaN,
    val alightLo: Double = Double.NaN,
    val destName: String = "",
    val hasDest: Boolean = false,
    val deadline: String = "",
    val offWork: String = "",
    val retRouteKey: String = "",
    val retCo: String = "",
    val retRouteNo: String = "",
    val retBound: String = "",
    val retRouteDest: String = "",
    val retDestEn: String = "",
    val retRouteId: String = "",
    val retRouteSeq: Int = 0,
    val retBoardStop: String = "",
    val retBoardStopId: String = "",
    val retBoardName: String = "",
    val retWalkMin: Int = 0,
    val days: List<Int> = emptyList(),
    val bufferMin: Int = 0,
    val walkMin: Int? = null,
    val walkEst: Boolean = false,
    val rideMin: Int? = null,
    val rideEst: Boolean = false,
    val postWalkMin: Int? = null,
    val savedAt: Long = 0L,
    val syncedAt: Long = 0L,
    /* v2.12.18：港鐵／轉乘行程（firstKind = bus/mtr；transfer 時用第一程做 ETA 起點） */
    val mode: String = "bus",
    val firstKind: String = "bus",
    val firstLine: String = "",
    val firstStation: String = "",
    val firstDests: List<String> = emptyList(),
    val retMode: String = "bus",
    val retFirstKind: String = "bus",
    val retMtrLine: String = "",
    val retMtrStation: String = "",
    val retMtrDests: List<String> = emptyList()
) {
    fun outboundConfigured(): Boolean {
        if (CommuteLogic.deadlineMin(deadline) == null) return false
        val mtr = firstKind == "mtr" && firstLine.isNotBlank() && firstStation.isNotBlank()
        val bus = firstKind != "mtr" && routeKey.isNotBlank() && routeNo.isNotBlank() && boardStopId.isNotBlank()
        return mtr || bus
    }

    fun returnConfigured(): Boolean {
        if (offWork.isBlank() || CommuteLogic.deadlineMin(offWork) == null) return false
        val mtr = retFirstKind == "mtr" && retMtrLine.isNotBlank() && retMtrStation.isNotBlank()
        val bus = retFirstKind != "mtr" && retRouteKey.isNotBlank() && retRouteNo.isNotBlank() && retBoardStopId.isNotBlank()
        return mtr || bus
    }

    fun toJson(): JSONObject {
        val d = JSONArray()
        days.forEach { d.put(it) }
        val o = JSONObject()
            .put("routeKey", routeKey)
            .put("co", co)
            .put("routeNo", routeNo)
            .put("bound", bound)
            .put("routeDest", routeDest)
            .put("destEn", destEn)
            .put("routeId", routeId)
            .put("routeSeq", routeSeq)
            .put("boardStop", boardStop)
            .put("boardStopId", boardStopId)
            .put("boardName", boardName)
        if (!boardLa.isNaN() && !boardLo.isNaN()) o.put("boardLa", boardLa).put("boardLo", boardLo)
        if (!destLa.isNaN() && !destLo.isNaN()) o.put("destLa", destLa).put("destLo", destLo)
        if (!alightLa.isNaN() && !alightLo.isNaN()) o.put("alightLa", alightLa).put("alightLo", alightLo)
        o.put("alightStop", alightStop)
            .put("alightName", alightName)
            .put("destName", destName)
            .put("hasDest", hasDest)
            .put("deadline", deadline)
            .put("offWork", offWork)
            .put("retRouteKey", retRouteKey)
            .put("retCo", retCo)
            .put("retRouteNo", retRouteNo)
            .put("retBound", retBound)
            .put("retRouteDest", retRouteDest)
            .put("retDestEn", retDestEn)
            .put("retRouteId", retRouteId)
            .put("retRouteSeq", retRouteSeq)
            .put("retBoardStop", retBoardStop)
            .put("retBoardStopId", retBoardStopId)
            .put("retBoardName", retBoardName)
            .put("retWalkMin", retWalkMin)
            .put("days", d)
            .put("bufferMin", bufferMin)
            .put("walkEst", walkEst)
            .put("rideEst", rideEst)
            .put("savedAt", savedAt)
            .put("syncedAt", syncedAt)
            .put("mode", mode)
            .put("firstKind", firstKind)
            .put("firstLine", firstLine)
            .put("firstStation", firstStation)
            .put("firstDests", JSONArray().also { arr -> firstDests.forEach { arr.put(it) } })
            .put("retMode", retMode)
            .put("retFirstKind", retFirstKind)
            .put("retMtrLine", retMtrLine)
            .put("retMtrStation", retMtrStation)
            .put("retMtrDests", JSONArray().also { arr -> retMtrDests.forEach { arr.put(it) } })
        if (walkMin != null) o.put("walkMin", walkMin)
        if (rideMin != null) o.put("rideMin", rideMin)
        if (postWalkMin != null) o.put("postWalkMin", postWalkMin)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): CommuteSnapshot {
            val days = ArrayList<Int>()
            val arr = o.optJSONArray("days") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val v = arr.optInt(i, -1)
                if (v in 0..6 && !days.contains(v)) days.add(v)
            }
            return CommuteSnapshot(
                routeKey = o.optString("routeKey"),
                co = o.optString("co"),
                routeNo = o.optString("routeNo"),
                bound = o.optString("bound", "O").ifBlank { "O" },
                routeDest = o.optString("routeDest"),
                destEn = o.optString("destEn"),
                routeId = o.optString("routeId"),
                routeSeq = o.optInt("routeSeq", 0),
                boardStop = o.optString("boardStop"),
                boardStopId = o.optString("boardStopId"),
                boardName = o.optString("boardName"),
                boardLa = o.optDouble("boardLa", Double.NaN),
                boardLo = o.optDouble("boardLo", Double.NaN),
                destLa = o.optDouble("destLa", Double.NaN),
                destLo = o.optDouble("destLo", Double.NaN),
                alightStop = o.optString("alightStop"),
                alightName = o.optString("alightName"),
                alightLa = o.optDouble("alightLa", Double.NaN),
                alightLo = o.optDouble("alightLo", Double.NaN),
                destName = o.optString("destName"),
                hasDest = o.optBoolean("hasDest", false),
                deadline = o.optString("deadline"),
                offWork = o.optString("offWork"),
                retRouteKey = o.optString("retRouteKey"),
                retCo = o.optString("retCo"),
                retRouteNo = o.optString("retRouteNo"),
                retBound = o.optString("retBound"),
                retRouteDest = o.optString("retRouteDest"),
                retDestEn = o.optString("retDestEn"),
                retRouteId = o.optString("retRouteId"),
                retRouteSeq = o.optInt("retRouteSeq", 0),
                retBoardStop = o.optString("retBoardStop"),
                retBoardStopId = o.optString("retBoardStopId"),
                retBoardName = o.optString("retBoardName"),
                retWalkMin = o.optInt("retWalkMin", 0).coerceIn(0, 60),
                days = days,
                bufferMin = o.optInt("bufferMin", 0).coerceIn(0, 30),
                walkMin = commuteIntOrNull(o, "walkMin"),
                walkEst = o.optBoolean("walkEst", false),
                rideMin = commuteIntOrNull(o, "rideMin"),
                rideEst = o.optBoolean("rideEst", false),
                postWalkMin = commuteIntOrNull(o, "postWalkMin"),
                savedAt = o.optLong("savedAt", 0L),
                syncedAt = o.optLong("syncedAt", 0L),
                mode = o.optString("mode", "bus").ifBlank { "bus" },
                firstKind = o.optString("firstKind", "bus").ifBlank { "bus" },
                firstLine = o.optString("firstLine", ""),
                firstStation = o.optString("firstStation", ""),
                firstDests = stringList(o, "firstDests"),
                retMode = o.optString("retMode", "bus").ifBlank { "bus" },
                retFirstKind = o.optString("retFirstKind", "bus").ifBlank { "bus" },
                retMtrLine = o.optString("retMtrLine", ""),
                retMtrStation = o.optString("retMtrStation", ""),
                retMtrDests = stringList(o, "retMtrDests")
            )
        }

        private fun stringList(o: JSONObject, name: String): List<String> {
            val out = ArrayList<String>()
            val arr = o.optJSONArray(name) ?: return out
            for (i in 0 until arr.length()) {
                val v = arr.optString(i, "").trim()
                if (v.isNotBlank() && !out.contains(v)) out.add(v)
            }
            return out
        }

        private fun commuteIntOrNull(o: JSONObject, name: String): Int? {
            if (!o.has(name) || o.isNull(name)) return null
            return try {
                o.getInt(name)
            } catch (e: Exception) {
                null
            }
        }
    }
}

/**
 * 出門教練嘅官方 ETA 快照：最多 6 班嘅絕對到站時間（epoch 毫秒），同 WidgetDisplay 一樣本地即時倒數。
 * scheduledAt 保留官方標明「預定／原定／未開出／Scheduled」嘅班次，避免小工具將佢當成實時 GPS。
 */
data class CommuteEta(
    val etasAt: List<Long> = emptyList(),
    val updatedAt: Long = 0L,
    val failed: Boolean = false,
    val scheduledAt: Set<Long> = emptySet()
) {
    fun isScheduled(at: Long): Boolean = scheduledAt.contains(at)

    fun liveEtas(nowMs: Long): List<Long> =
        etasAt.filter { Math.floorDiv(it - nowMs, 60_000L) >= -1L }.sorted()

    fun firstLiveAt(nowMs: Long): Long? = liveEtas(nowMs).firstOrNull()

    fun allLiveScheduled(nowMs: Long): Boolean {
        val live = liveEtas(nowMs)
        return live.isNotEmpty() && live.all { it in scheduledAt }
    }

    fun anyLiveScheduled(nowMs: Long): Boolean = liveEtas(nowMs).any { it in scheduledAt }

    fun toJson(): JSONObject {
        val arr = JSONArray()
        etasAt.forEach { arr.put(it) }
        val sched = JSONArray()
        scheduledAt.sorted().forEach { sched.put(it) }
        return JSONObject()
            .put("etasAt", arr)
            .put("updatedAt", updatedAt)
            .put("failed", failed)
            .put("scheduledAt", sched)
    }

    companion object {
        fun fromResult(result: EtaClient.EtaResult, updatedAt: Long, limit: Int = 6): CommuteEta {
            val sorted = result.arrivals.sortedBy { it.at }.take(limit.coerceIn(1, 12))
            return CommuteEta(
                etasAt = sorted.map { it.at },
                updatedAt = updatedAt,
                failed = false,
                scheduledAt = sorted.filter { it.scheduled }.map { it.at }.toSet()
            )
        }

        fun fromJson(o: JSONObject): CommuteEta {
            val out = ArrayList<Long>()
            val arr = o.optJSONArray("etasAt") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val v = arr.optLong(i, -1L)
                if (v > 0L) out.add(v)
            }
            val sched = HashSet<Long>()
            val sa = o.optJSONArray("scheduledAt")
            if (sa != null) {
                for (i in 0 until sa.length()) {
                    val v = sa.optLong(i, -1L)
                    if (v > 0L) sched.add(v)
                }
            }
            return CommuteEta(out, o.optLong("updatedAt", 0L), o.optBoolean("failed", false), sched)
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
    private const val KEY_COMMUTE = "commute"
    private const val KEY_COMMUTE_ETA = "commuteEta"
    private const val KEY_COMMUTE_RET_ETA = "commuteRetEta"
    private const val KEY_COMMUTE_RET_FIRST = "commuteRetFirst"
    private const val KEY_BOARDING_EVENT = "boardingEvent"
    private const val KEY_TRACKING_SESSION = "trackingSession"
    private const val KEY_LAST_LOCATION = "lastLocation"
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
                        walkDist = fav.walkDist ?: prev.walkDist
                    )
                }
                dedup[fav.key] = fav
            }
            val out = JSONArray()
            dedup.values.forEach { out.put(it.toJson()) }
            val edit = prefs(context).edit()
            edit.putString(KEY_FAVORITES, out.toString())
                .putLong(KEY_LAST_SYNC, root.optLong("updatedAt", System.currentTimeMillis()))

            /* 出門教練快照：payload 有 "commute" 欄位先更新；
               JSON null = 用戶已喺 App 移除通勤設定，要清走小工具嗰行；
               冇呢個欄位（舊版網頁／路線資料未載入）就保留原本快照。 */
            if (root.has("commute")) {
                val c = root.optJSONObject("commute")
                if (c == null) {
                    edit.remove(KEY_COMMUTE)
                    edit.remove(KEY_COMMUTE_ETA)
                    edit.remove(KEY_COMMUTE_RET_ETA)
                    edit.remove(KEY_COMMUTE_RET_FIRST)
                    edit.remove(KEY_BOARDING_EVENT)
                    edit.remove(KEY_TRACKING_SESSION)
                } else {
                    val snap = CommuteSnapshot.fromJson(c)
                    if (!snap.outboundConfigured()) {
                        edit.remove(KEY_COMMUTE)
                        edit.remove(KEY_COMMUTE_ETA)
                        edit.remove(KEY_COMMUTE_RET_ETA)
                        edit.remove(KEY_COMMUTE_RET_FIRST)
                        edit.remove(KEY_BOARDING_EVENT)
                        edit.remove(KEY_TRACKING_SESSION)
                    } else {
                        var merged = snap
                        val prev = getCommute(context)
                        val same = prev != null && prev.mode == snap.mode &&
                            prev.firstKind == snap.firstKind && prev.firstLine == snap.firstLine &&
                            prev.firstStation == snap.firstStation && prev.firstDests == snap.firstDests &&
                            prev.routeKey == snap.routeKey && prev.bound == snap.bound &&
                            prev.boardStop == snap.boardStop && prev.boardStopId == snap.boardStopId
                        if (!same) {
                            // 改咗路線／方向／上車站：舊路線嘅官方 ETA 同進行中嘅上車事件一齊作廢
                            edit.remove(KEY_COMMUTE_ETA)
                            edit.remove(KEY_BOARDING_EVENT)
                            edit.remove(KEY_TRACKING_SESSION)
                        }
                        val sameRet = prev != null && prev.offWork == snap.offWork &&
                            prev.retMode == snap.retMode && prev.retFirstKind == snap.retFirstKind &&
                            prev.retMtrLine == snap.retMtrLine && prev.retMtrStation == snap.retMtrStation &&
                            prev.retMtrDests == snap.retMtrDests &&
                            prev.retRouteKey == snap.retRouteKey && prev.retBound == snap.retBound &&
                            prev.retBoardStop == snap.retBoardStop && prev.retBoardStopId == snap.retBoardStopId &&
                            prev.retWalkMin == snap.retWalkMin
                        if (!sameRet) {
                            // 返程設定一改，舊返程 ETA 同「第一班」紀錄即作廢
                            edit.remove(KEY_COMMUTE_RET_ETA)
                            edit.remove(KEY_COMMUTE_RET_FIRST)
                        }
                        if (same && prev != null) {
                            // 一次半次攞唔到定位／行車時間，唔好將舊有有效數值洗成 null
                            merged = merged.copy(
                                walkMin = merged.walkMin ?: prev.walkMin,
                                walkEst = if (merged.walkMin != null) merged.walkEst else prev.walkEst,
                                rideMin = merged.rideMin ?: prev.rideMin,
                                rideEst = if (merged.rideMin != null) merged.rideEst else prev.rideEst,
                                postWalkMin = merged.postWalkMin
                                    ?: if (merged.hasDest && prev.destName == merged.destName) prev.postWalkMin else null
                            )
                        }
                        edit.putString(KEY_COMMUTE, merged.toJson().toString())
                    }
                }
            }
            // 網頁同步過來嘅位置（payload.location = {lat,lng,at,acc}）：
            // 只信任位置自己嘅 fix 時間（15 分鐘內），唔可以用同步／頁面 updatedAt 冒充現在定位。
            val loc = root.optJSONObject("location")
            val locNow = System.currentTimeMillis()
            if (loc != null) {
                val la = loc.optDouble("lat", Double.NaN)
                val lo = loc.optDouble("lng", Double.NaN)
                val at = loc.optLong("at", 0L)
                val acc = loc.optDouble("acc", 0.0).let { if (it.isFinite() && it >= 0.0) it else 0.0 }
                val fresh = at > 0L && at <= locNow + 5 * 60_000L && locNow - at <= 15 * 60_000L
                if (fresh && !la.isNaN() && !lo.isNaN() && la in 22.0..22.6 && lo in 113.7..114.5) {
                    edit.putString(KEY_LAST_LOCATION, JSONObject()
                        .put("la", la).put("lo", lo).put("at", at).put("acc", acc).put("src", "web").toString())
                }
            } else {
                // 網頁而家冇有效位置（例如定位權限被撤銷／已超過 15 分鐘）：清走舊嘅 web 位置，
                // 但保留原生 LocationHelper 自己攞到嘅 last-known。
                val cur = getLocation(context)
                if (cur != null && cur.src == "web") edit.remove(KEY_LAST_LOCATION)
            }
            edit.apply()
            out.length()
        } catch (e: Exception) {
            -1
        }
    }

    // ---------- 上車確認事件（v2.12.19） ----------
    fun getBoardingEvent(context: Context): BoardingEvent? {
        val raw = prefs(context).getString(KEY_BOARDING_EVENT, null) ?: return null
        return try {
            BoardingEvent.fromJson(JSONObject(raw))
        } catch (e: Exception) {
            null
        }
    }

    fun saveBoardingEvent(context: Context, event: BoardingEvent?) {
        val edit = prefs(context).edit()
        if (event == null) edit.remove(KEY_BOARDING_EVENT) else edit.putString(KEY_BOARDING_EVENT, event.toJson().toString())
        edit.apply()
    }

    // ---------- 手動追蹤詳情工作階段（v2.12.21） ----------
    fun getTracking(context: Context): TrackingSession? {
        val raw = prefs(context).getString(KEY_TRACKING_SESSION, null) ?: return null
        return try {
            TrackingSession.fromJson(JSONObject(raw))
        } catch (e: Exception) {
            null
        }
    }

    fun saveTracking(context: Context, session: TrackingSession?) {
        val edit = prefs(context).edit()
        if (session == null) edit.remove(KEY_TRACKING_SESSION)
        else edit.putString(KEY_TRACKING_SESSION, session.toJson().toString())
        edit.apply()
    }

    // ---------- 最近位置（只用作估算步行前往附近站） ----------
    data class StoredLocation(
        val lat: Double,
        val lon: Double,
        val at: Long,
        val src: String,
        val acc: Double = 0.0
    )

    fun saveLocation(context: Context, lat: Double, lon: Double, at: Long, src: String, acc: Double = 0.0) {
        if (lat.isNaN() || lon.isNaN() || lat !in 22.0..22.6 || lon !in 113.7..114.5) return
        val cleanAcc = if (acc.isFinite() && acc >= 0.0) acc else 0.0
        try {
            prefs(context).edit().putString(KEY_LAST_LOCATION,
                JSONObject().put("la", lat).put("lo", lon).put("at", at).put("acc", cleanAcc).put("src", src).toString()).apply()
        } catch (e: Exception) {
            // ignore
        }
    }

    fun getLocation(context: Context): StoredLocation? {
        val raw = prefs(context).getString(KEY_LAST_LOCATION, null) ?: return null
        return try {
            val o = JSONObject(raw)
            val la = o.optDouble("la", Double.NaN)
            val lo = o.optDouble("lo", Double.NaN)
            if (la.isNaN() || lo.isNaN()) null
            else StoredLocation(la, lo, o.optLong("at", 0L), o.optString("src", ""), o.optDouble("acc", 0.0))
        } catch (e: Exception) {
            null
        }
    }

    fun getCommute(context: Context): CommuteSnapshot? {
        val raw = prefs(context).getString(KEY_COMMUTE, null) ?: return null
        return try {
            CommuteSnapshot.fromJson(JSONObject(raw))
        } catch (e: Exception) {
            null
        }
    }

    fun saveCommuteEta(context: Context, eta: CommuteEta) {
        prefs(context).edit().putString(KEY_COMMUTE_ETA, eta.toJson().toString()).apply()
    }

    fun getCommuteEta(context: Context): CommuteEta? {
        val raw = prefs(context).getString(KEY_COMMUTE_ETA, null) ?: return null
        return try {
            CommuteEta.fromJson(JSONObject(raw))
        } catch (e: Exception) {
            null
        }
    }

    fun saveCommuteRetEta(context: Context, eta: CommuteEta) {
        prefs(context).edit().putString(KEY_COMMUTE_RET_ETA, eta.toJson().toString()).apply()
    }

    fun getCommuteRetEta(context: Context): CommuteEta? {
        val raw = prefs(context).getString(KEY_COMMUTE_RET_ETA, null) ?: return null
        return try {
            CommuteEta.fromJson(JSONObject(raw))
        } catch (e: Exception) {
            null
        }
    }

    /** 讀取今日已確認嘅「下班第一班」絕對分鐘；設定簽名或日期一變就當冇紀錄。 */
    fun getReturnFirst(context: Context, sig: String, day: String): Int? {
        val raw = prefs(context).getString(KEY_COMMUTE_RET_FIRST, null) ?: return null
        return try {
            val o = JSONObject(raw)
            if (o.optString("sig") != sig || o.optString("day") != day) return null
            if (!o.has("abs")) return null
            o.getInt("abs")
        } catch (e: Exception) {
            null
        }
    }

    fun saveReturnFirst(context: Context, sig: String, day: String, abs: Int) {
        try {
            val o = JSONObject().put("sig", sig).put("day", day).put("abs", abs)
            prefs(context).edit().putString(KEY_COMMUTE_RET_FIRST, o.toString()).apply()
        } catch (e: Exception) {
            // ignore
        }
    }

    /** 有冇任何一個桌面小工具開咗「顯示出門教練」；冇就唔使額外抓通勤路線 ETA。 */
    fun anyWidgetShowsCommute(context: Context): Boolean {
        val app = context.applicationContext
        val ids = try {
            val manager = AppWidgetManager.getInstance(app)
            manager?.getAppWidgetIds(ComponentName(app, BusWidgetProvider::class.java))
        } catch (e: Exception) {
            null
        }
        if (ids == null || ids.isEmpty()) return false
        for (id in ids) {
            if (getConfig(app, id)?.showCommute == true) return true
        }
        return false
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
            // 資料損壞時當作沒有收藏，下次網頁同步會再寫入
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
            // 按呢個小工具實際高度／設定計真正顯示行數（同時考慮到站詢問事件模式），
            // 只抓會顯示嘅收藏，避免每分鐘向官方 API 請求隱藏收藏。
            val options = try { AppWidgetManager.getInstance(app)?.getAppWidgetOptions(id) } catch (e: Exception) { null }
            val heightDp = if (options != null) {
                val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
                val maxH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
                val landscape = app.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                WidgetLogic.widgetHeightDp(minH, maxH, landscape).takeIf { it > 0 }
            } else null
            val fontScale = WidgetLogic.widgetFontScale(app.resources.configuration.fontScale)
            var rows = WidgetLogic.rowsForWidget(config?.maxRows, heightDp, config?.showCommute == true, fontScale)
            if (config?.showCommute == true && heightDp != null) {
                // 只有真有活躍上車事件卡先需要按事件版式多抓一行；平時唔好無故多抓隱藏收藏。
                val commute = getCommute(app)
                val nowMs = System.currentTimeMillis()
                val event = if (commute != null && BoardingManager.isOutboundWindow(commute, nowMs)) {
                    BoardingManager.visibleEvent(app, commute, nowMs)
                } else null
                if (event != null) {
                    rows = maxOf(
                        rows,
                        BoardingLogic.rowsForEventHeight(heightDp, config.maxRows, fontScale, event.phase)
                    )
                }
            }
            pool.take(rows.coerceIn(0, WidgetLogic.MAX_ROWS)).forEach { out[it.key] = it }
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