package com.hkbuseta.widget

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * 原生直接向運輸署／九巴／小巴／港鐵開放數據取實時 ETA。
 * 支援：KMB、LWB、CTB、NLB、GMB（綠色專線小巴）、MTR Bus（港鐵巴士）、MTR 重鐵。
 * 回傳嘅每個到站時間都附帶官方備註（例如「原定班次」「未開出」），由小工具如實標示，
 * 唔會將官方預定班次當成實時 GPS 班次。
 */
object EtaClient {
    private const val KMB_STOP_ETA = "https://data.etabus.gov.hk/v1/transport/kmb/stop-eta/"
    private const val CTB_BATCH_ETA = "https://rt.data.gov.hk/v1/transport/batch/stop-eta/ctb/"
    private const val NLB_BATCH_ETA = "https://rt.data.gov.hk/v1/transport/batch/stop-eta/nlb/"
    private const val GMB_STOP_ETA = "https://data.etagmb.gov.hk/eta/stop/"
    private const val MTR_BUS_SCHEDULE = "https://rt.data.gov.hk/v1/transport/mtr/bus/getSchedule"
    private const val MTR_NEXT_TRAIN = "https://rt.data.gov.hk/v1/transport/mtr/getSchedule.php"

    /** 單一到站時間：at = 官方 timestamp（epoch ms）；remark = 官方備註原文（已清理）；scheduled = 非實時預定班次。 */
    data class EtaArrival(
        val at: Long,
        val remark: String = "",
        val scheduled: Boolean = false
    )

    /** 一次官方查詢結果；note 用於官方無班次時的原因（例如港鐵巴士「停止服務」）。 */
    data class EtaResult(
        val arrivals: List<EtaArrival> = emptyList(),
        val note: String = ""
    )

    fun supports(co: String): Boolean {
        return co.trim().uppercase() in setOf("KMB", "LWB", "CTB", "NLB", "GMB", "MTR")
    }

    /**
     * v2.12 出門教練用：回傳最多 [limit] 班未來到站時間（已排序，epoch 毫秒）。
     * 判斷「邊一班趕得切」要睇多過兩班（例如第一班太趕、第二班先啱），所以唔可以只取 2 班。
     * 網絡／接口錯誤回傳 null；官方話冇班次回傳空 list。
     */
    fun fetchList(fav: WidgetFavorite, limit: Int = 6): List<Long>? {
        val lim = limit.coerceIn(1, 12)
        val res = fetchDetailed(fav, lim) ?: return null
        return res.arrivals.map { it.at }.sorted().take(lim)
    }

    /**
     * 小工具用：保留官方備註與預定班次標記。
     * v2.12.43：新增 [limit]（預設 2）；出門教練同收藏同站時可以一次抓 6 班共用，
     * 唔使對同一個官方站點並行打兩次而出現「一邊有班次、一邊暫無班次」嘅不一致。
     */
    fun fetchDetailed(fav: WidgetFavorite, limit: Int = 2): EtaResult? {
        val co = fav.co.trim().uppercase()
        if (!supports(co)) return null
        val stopId = fav.stopId.trim()
        if (stopId.isBlank()) return null
        val now = System.currentTimeMillis()
        val raw = when (co) {
            "KMB", "LWB" -> fetchKmb(fav, now)
            "CTB" -> fetchCtb(fav, now)
            "NLB" -> fetchNlb(fav, now)
            "GMB" -> fetchGmb(fav, now)
            "MTR" -> fetchMtrBus(fav, now)
            else -> null
        } ?: return null
        val sorted = raw.arrivals.sortedBy { it.at }.take(limit.coerceIn(1, 12))
        return EtaResult(sorted, raw.note)
    }

    /** 同站同線同方向嘅請求合併鍵；唔支援／資料不足回 null（唔會錯誤共用）。 */
    internal fun shareKey(fav: WidgetFavorite): String? {
        val co = fav.co.trim().uppercase()
        if (!supports(co)) return null
        val stopId = fav.stopId.trim()
        val routeNo = fav.routeNo.trim().uppercase()
        if (stopId.isBlank() || routeNo.isBlank()) return null
        val bound = fav.bound.trim().uppercase().ifBlank { "O" }
        return "$co|$stopId|$routeNo|$bound"
    }

    /**
     * v2.12.18 港鐵重鐵出門教練：抓指定綫／站官方下一班，只保留 valid!='N' 同指定終點站方向，
     * 回傳絕對到站 epoch 毫秒（ttnt 分鐘，同網頁 mtrNext 一致，唔做估算）。
     * 網絡／接口錯誤（包括官方 status != 1）回傳 null；官方成功但冇班次回傳空 list。
     */
    fun fetchMtrList(line: String, sta: String, dests: List<String>, limit: Int = 6): List<Long>? {
        val arrivals = fetchMtrDetailed(line, sta, dests, limit) ?: return null
        return arrivals.map { it.at }.sorted().take(limit.coerceIn(1, 12))
    }

    /** 同 fetchMtrList，但保留官方備註／預定班次標記，供出門教練同小工具如實標示。 */
    fun fetchMtrResult(line: String, sta: String, dests: List<String>, limit: Int = 6): EtaResult? {
        val arrivals = fetchMtrDetailed(line, sta, dests, limit) ?: return null
        return EtaResult(arrivals.sortedBy { it.at }.take(limit.coerceIn(1, 12)))
    }

    internal fun mtrAllowedDestinations(dests: List<String>): Set<String> =
        dests.map { it.trim().uppercase() }.filter { it.isNotBlank() }.toSet()

    /** 港鐵重鐵：保留官方 valid 狀態；接口 status != 1 一律當失敗，唔會假裝「暫無班次」。 */
    fun fetchMtrDetailed(line: String, sta: String, dests: List<String>, limit: Int = 6): List<EtaArrival>? {
        val ln = line.trim().uppercase()
        val st = sta.trim().uppercase()
        if (ln.isBlank() || st.isBlank()) return null
        val url = MTR_NEXT_TRAIN + "?line=" + URLEncoder.encode(ln, "UTF-8") +
            "&sta=" + URLEncoder.encode(st, "UTF-8")
        val raw = getJson(url) ?: return null
        val root = raw as? JSONObject ?: return null
        val status = parseLong(root.opt("status"))
        if (status != 1L) return null
        val data = root.optJSONObject("data") ?: return null
        val box = data.optJSONObject(ln + "-" + st) ?: return emptyList()
        val allowed = mtrAllowedDestinations(dests)
        // 同 Web 版 commuteMtrEtas 一致：未設定／無法解析終點站方向時唔可以當成雙向全收，
        // 否則會顯示唔屬於呢個行程方向嘅列車。官方成功但無匹配方向 → 空 list。
        if (allowed.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val out = ArrayList<EtaArrival>()
        for (dir in listOf("UP", "DOWN")) {
            val arr = box.optJSONArray(dir) ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("valid").trim() == "N") continue
                val dest = o.optString("dest").trim().uppercase()
                if (!allowed.contains(dest)) continue
                val ttnt = parseLong(o.opt("ttnt")) ?: continue
                if (ttnt < 0) continue
                val rawRemark = rawRemark(o)
                val remark = displayRemark(o)
                out.add(EtaArrival(now + ttnt * 60_000L, remark, isScheduledRemark(rawRemark)))
            }
        }
        return out.sortedBy { it.at }.take(limit.coerceIn(1, 12))
    }

    /** 一個官方 stop-eta 回應內、某條路線／方向嘅實時到站時間（全部係官方 timestamp）。 */
    data class OfficialEtaRow(
        val route: String,
        val dir: String,
        val dest: String,
        val routeId: String,
        val routeSeq: Int,
        val etas: List<Long>,
        /** 官方標明係預定／未開出班次嘅 timestamp：附近替代唔會當佢係實時可趕班次。 */
        val nonRealtime: Set<Long> = emptySet(),
        /** 官方停駛／備註（例如港鐵巴士 isSuspended=1 →「暫停服務」）。 */
        val note: String = ""
    )

    /**
     * v2.12.19 附近站替代用：用一個官方 stop ID 取該站所有路線嘅實時 ETA。
     * KMB/LWB 用九巴 stop-eta；CTB/NLB 用運輸署 batch stop-eta；GMB 用小巴 eta/stop；
     * MTR 港鐵巴士用官方 getSchedule（stopId 格式例如 506-D010，前綴為路線號）。
     * 網絡／接口錯誤回傳 null；官方成功但冇資料回傳空 list。
     */
    fun fetchStopEtas(co: String, stopId: String, nowMs: Long): List<OfficialEtaRow>? {
        val c = co.trim().uppercase()
        val sid = stopId.trim()
        if (sid.isBlank()) return null
        if (c == "MTR") return fetchMtrBusStopEtas(sid, nowMs)
        val url = when (c) {
            "KMB", "LWB" -> KMB_STOP_ETA + URLEncoder.encode(sid, "UTF-8")
            "CTB" -> CTB_BATCH_ETA + URLEncoder.encode(sid, "UTF-8")
            "NLB" -> NLB_BATCH_ETA + URLEncoder.encode(sid, "UTF-8")
            "GMB" -> GMB_STOP_ETA + URLEncoder.encode(sid, "UTF-8")
            else -> return null
        }
        val raw = getJson(url) ?: return null
        return parseStopEta(c, raw, nowMs)
    }

    /** 港鐵巴士單站 ETA：官方 getSchedule 係整線班次，這裡抽出指定 busStopId 嘅班次。 */
    private fun fetchMtrBusStopEtas(stopId: String, nowMs: Long): List<OfficialEtaRow>? {
        val routeNo = if (stopId.contains("-")) stopId.substringBefore("-").trim() else ""
        if (routeNo.isBlank()) return null
        val raw = postJson(MTR_BUS_SCHEDULE, JSONObject()
            .put("language", "zh")
            .put("routeName", routeNo)
            .toString()) ?: return null
        val root = raw as? JSONObject ?: return null
        val stops = root.optJSONArray("busStop") ?: return emptyList()
        var target: JSONObject? = null
        for (i in 0 until stops.length()) {
            val s = stops.optJSONObject(i) ?: continue
            if (s.optString("busStopId").trim() == stopId) {
                target = s
                break
            }
        }
        if (target == null) return emptyList()
        if (target.optString("isSuspended").trim() == "1") {
            return listOf(OfficialEtaRow(routeNo, "", "", routeNo, 0, emptyList(), emptySet(), "暫停服務"))
        }
        val buses = target.optJSONArray("bus") ?: return emptyList()
        val arrivals = parseMtrBusArrivals(buses, nowMs)
        if (arrivals.isEmpty()) return emptyList()
        val etas = arrivals.map { it.at }.distinct().sorted()
        val nonRealtime = arrivals.filter { it.scheduled }.map { it.at }.toSet()
        return listOf(OfficialEtaRow(routeNo, "", "", routeNo, 0, etas, nonRealtime))
    }

    /**
     * 港鐵巴士車輛級 ETA：在目的站的 bus[] 內找回上車時鎖定的同一輛車（busId）。
     * 只作 GPS 中斷時的輔助提示；找不到該車（已過站或調車）回傳 null，不猜測其他車輛。
     */
    fun fetchMtrBusVehicleEta(routeNo: String, stopId: String, busId: String, nowMs: Long): EtaArrival? {
        val rn = routeNo.trim()
        val sid = stopId.trim()
        val bid = busId.trim()
        if (rn.isBlank() || sid.isBlank() || bid.isBlank()) return null
        val raw = postJson(MTR_BUS_SCHEDULE, JSONObject()
            .put("language", "zh")
            .put("routeName", rn)
            .toString()) ?: return null
        val root = raw as? JSONObject ?: return null
        val stops = root.optJSONArray("busStop") ?: return null
        for (i in 0 until stops.length()) {
            val s = stops.optJSONObject(i) ?: continue
            if (s.optString("busStopId").trim() != sid) continue
            if (s.optString("isSuspended").trim() == "1") return null
            return parseMtrBusVehicleEta(s.optJSONArray("bus"), bid, nowMs)
        }
        return null
    }

    /** 純邏輯：由港鐵巴士 bus[] 找出指定 busId 的下一班到站（JVM 可測）。 */
    internal fun parseMtrBusVehicleEta(buses: JSONArray?, busId: String, nowMs: Long): EtaArrival? {
        if (buses == null || busId.isBlank()) return null
        for (i in 0 until buses.length()) {
            val b = buses.optJSONObject(i) ?: continue
            if (b.optString("busId").trim() != busId.trim()) continue
            val a = parseLong(b.opt("arrivalTimeInSecond"))
            val d = parseLong(b.opt("departureTimeInSecond"))
            var sec: Long? = null
            if (a != null && a in 1..107_999L) sec = a
            if (d != null && d in 1..107_999L && (sec == null || d < sec)) sec = d
            if (sec == null) return null
            return mtrBusArrival(sec, b.opt("isScheduled"), str(b, "busRemark"), nowMs)
        }
        return null
    }

    /** 純邏輯：官方備註（英文／中文）或 NLB noGPS 旗標任一成立即非實時預定班次。 */
    internal fun scheduledMeta(rawRemarks: String?, noGps: Boolean = false): Boolean =
        noGps || isScheduledRemark(rawRemarks)

    /** 純邏輯：港鐵巴士單一班次嘅預定班次判定（方便 JVM 單測，唔使依賴 org.json）。 */
    internal fun mtrBusArrival(sec: Long, isScheduledRaw: Any?, busRemark: String?, nowMs: Long): EtaArrival {
        val raw = (busRemark ?: "").trim()
        val scheduled = flag(isScheduledRaw) || isScheduledRemark(raw)
        return EtaArrival(nowMs + sec * 1000L, cleanRemark(raw, ""), scheduled)
    }

    /**
     * 港鐵巴士 getSchedule 的 bus[] → EtaArrival[]。
     * 官方 isScheduled="1"（以及含預定字眼的 busRemark）代表非實時班次；唔可以當 GPS 實時車。
     */
    internal fun parseMtrBusArrivals(buses: JSONArray?, nowMs: Long): List<EtaArrival> {
        if (buses == null) return emptyList()
        val out = ArrayList<EtaArrival>()
        for (i in 0 until buses.length()) {
            val b = buses.optJSONObject(i) ?: continue
            val a = parseLong(b.opt("arrivalTimeInSecond"))
            val d = parseLong(b.opt("departureTimeInSecond"))
            var sec: Long? = null
            if (a != null && a in 1..107_999L) sec = a
            if (d != null && d in 1..107_999L && (sec == null || d < sec)) sec = d
            if (sec == null) continue
            out.add(mtrBusArrival(sec, b.opt("isScheduled"), str(b, "busRemark"), nowMs))
        }
        return out.sortedBy { it.at }
    }

    /** 公開畀 JVM 單元測試用官方回應格式驗證解析（唔需要連網）。 */
    internal fun parseStopEta(co: String, raw: Any?, nowMs: Long): List<OfficialEtaRow> {
        val c = co.trim().uppercase()
        val out = LinkedHashMap<String, OfficialEtaRow>()
        fun add(row: OfficialEtaRow) {
            val key = listOf(row.route, row.dir, row.dest, row.routeId, row.routeSeq.toString()).joinToString("|")
            val keep = row.etas.filter { it >= nowMs - 120_000L }
            val prev = out[key]
            if (prev == null) {
                out[key] = row.copy(
                    etas = keep.distinct().sorted(),
                    nonRealtime = row.nonRealtime.filter { it in keep }.toSet()
                )
            } else {
                val merged = (prev.etas + keep).distinct().sorted()
                out[key] = prev.copy(
                    etas = merged,
                    nonRealtime = (prev.nonRealtime + row.nonRealtime).filter { it in merged }.toSet()
                )
            }
        }
        if (c == "GMB") {
            val arr = extractArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.has("enabled") && !o.optBoolean("enabled", true)) continue
                val rid = o.optString("route_id").trim()
                val seq = o.optInt("route_seq", 0)
                val times = ArrayList<Long>()
                val nonReal = HashSet<Long>()
                val etas = o.optJSONArray("eta") ?: continue
                for (j in 0 until etas.length()) {
                    val x = etas.optJSONObject(j) ?: continue
                    val t = parseTime(x.optString("timestamp").trim()) ?: continue
                    times.add(t)
                    val raw = rawRemark(x)
                    if (isScheduledRemark(raw)) nonReal.add(t)
                }
                if (times.isEmpty()) continue
                add(OfficialEtaRow(rid, seq.toString(), "", rid, seq, times, nonReal))
            }
            return out.values.toList()
        }
        val arr = extractArray(raw)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val route = o.optString("route").trim()
            if (route.isBlank()) continue
            val t = parseEtaField(o) ?: continue
            val dir = if (c == "NLB") "" else normalizeDir(o.optString("dir"))
            val dest = o.optString("dest").trim()
            // CTB/NLB batch API 用單一 rmk 欄位（冇 rmk_tc/rmk_en）；NLB noGPS=1 代表由時間表推算。
            val scheduled = scheduledMeta(rawRemark(o), c == "NLB" && flag(o.opt("noGPS")))
            val nonReal = if (scheduled) setOf(t) else emptySet()
            add(OfficialEtaRow(route, dir, dest, "", 0, listOf(t), nonReal))
        }
        return out.values.toList()
    }

    private fun fetchKmb(fav: WidgetFavorite, now: Long): EtaResult? {
        val raw = getJson(KMB_STOP_ETA + URLEncoder.encode(fav.stopId.trim(), "UTF-8")) ?: return null
        val arr = extractArray(raw)
        val out = ArrayList<EtaArrival>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("route").trim() != fav.routeNo.trim()) continue
            val dir = normalizeDir(o.optString("dir"))
            if (dir.isNotBlank() && fav.bound.isNotBlank() && dir != fav.bound) continue
            val t = parseEtaField(o) ?: continue
            if (t < now - 60_000L) continue
            val raw = rawRemark(o)
            out.add(EtaArrival(t, displayRemark(o), isScheduledRemark(raw)))
        }
        return EtaResult(out)
    }

    private fun fetchCtb(fav: WidgetFavorite, now: Long): EtaResult? {
        val raw = getJson(CTB_BATCH_ETA + URLEncoder.encode(fav.stopId.trim(), "UTF-8")) ?: return null
        val arr = extractArray(raw)
        val out = ArrayList<EtaArrival>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("route").trim() != fav.routeNo.trim()) continue
            val dir = normalizeDir(o.optString("dir"))
            if (dir.isNotBlank() && fav.bound.isNotBlank() && dir != fav.bound) continue
            val t = parseEtaField(o) ?: continue
            if (t < now - 60_000L) continue
            val raw = rawRemark(o)
            out.add(EtaArrival(t, displayRemark(o), isScheduledRemark(raw)))
        }
        return EtaResult(out)
    }

    private fun fetchNlb(fav: WidgetFavorite, now: Long): EtaResult? {
        val raw = getJson(NLB_BATCH_ETA + URLEncoder.encode(fav.stopId.trim(), "UTF-8")) ?: return null
        val arr = extractArray(raw)
        val out = ArrayList<EtaArrival>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("route").trim() != fav.routeNo.trim()) continue
            // NLB 冇 dir 欄位；用英文終點精確分辨走法，唔用前綴（避免 Tong Fuk 與 Tong Fuk (to Shui Hau) 混在一起）
            if (fav.destEn.isNotBlank() && !destNameExact(fav.destEn, o.optString("dest"))) continue
            val t = parseEtaField(o) ?: continue
            if (t < now - 60_000L) continue
            val raw = rawRemark(o)
            val scheduled = scheduledMeta(raw, flag(o.opt("noGPS")))
            out.add(EtaArrival(t, displayRemark(o), scheduled))
        }
        return EtaResult(out)
    }

    private fun fetchGmb(fav: WidgetFavorite, now: Long): EtaResult? {
        val routeId = fav.routeId.trim()
        if (routeId.isBlank()) return null
        val raw = getJson(GMB_STOP_ETA + URLEncoder.encode(fav.stopId.trim(), "UTF-8")) ?: return null
        val arr = extractArray(raw)
        val out = ArrayList<EtaArrival>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("route_id").trim() != routeId) continue
            val seq = o.optInt("route_seq", 0)
            if (fav.routeSeq > 0 && seq > 0 && seq != fav.routeSeq) continue
            if (o.has("enabled") && !o.optBoolean("enabled", true)) continue
            val etas = o.optJSONArray("eta") ?: continue
            for (j in 0 until etas.length()) {
                val x = etas.optJSONObject(j) ?: continue
                val t = parseTime(x.optString("timestamp").trim()) ?: continue
                if (t < now - 60_000L) continue
                val raw = rawRemark(x)
                out.add(EtaArrival(t, displayRemark(x), isScheduledRemark(raw)))
            }
        }
        return EtaResult(out)
    }

    private fun fetchMtrBus(fav: WidgetFavorite, now: Long): EtaResult? {
        val routeNo = fav.routeNo.trim()
        if (routeNo.isBlank()) return null
        val body = JSONObject()
            .put("language", "zh")
            .put("routeName", routeNo)
            .toString()
        val raw = postJson(MTR_BUS_SCHEDULE, body) ?: return null
        val root = raw as? JSONObject ?: return null
        val routeNote = cleanRemark(root.optString("routeStatusRemarkTitle"), root.optString("routeStatusRemarkContent"))
            .ifBlank { cleanRemark(root.optString("routeStatusRemarkContent"), "") }
        val stops = root.optJSONArray("busStop") ?: return EtaResult(emptyList(), routeNote)
        var target: JSONObject? = null
        for (i in 0 until stops.length()) {
            val s = stops.optJSONObject(i) ?: continue
            if (s.optString("busStopId").trim() == fav.stopId.trim()) {
                target = s
                break
            }
        }
        if (target == null) return EtaResult(emptyList(), routeNote)
        if (target.optString("isSuspended").trim() == "1") return EtaResult(emptyList(), "暫停服務")
        val buses = target.optJSONArray("bus") ?: return EtaResult(emptyList(), routeNote)
        // 官方 arrivalTimeInSecond 係「由收到資料起計嘅秒數」；換算成絕對時間並保留 isScheduled / busRemark。
        return EtaResult(parseMtrBusArrivals(buses, now), routeNote)
    }

    private fun parseEtaField(o: JSONObject): Long? {
        val s = o.optString("eta").trim()
        if (s.isBlank()) return null
        return parseTime(s)
    }

    private fun parseTime(s: String): Long? {
        if (s.isBlank()) return null
        return try {
            OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli()
        } catch (e: Exception) {
            try {
                Instant.parse(s).toEpochMilli()
            } catch (e2: Exception) {
                null
            }
        }
    }

    private fun normalizeDir(raw: String): String {
        return when (raw.trim().lowercase()) {
            "i", "inbound" -> "I"
            "o", "outbound" -> "O"
            "" -> ""
            else -> raw.trim().uppercase()
        }
    }

    private fun normName(s: String): String {
        return s.lowercase().replace(Regex("[\\s,，、.。()（）\\-–—_·・/]"), "")
    }

    /** NLB 終點精確匹配（正規化後全等），避免前缀匹配把同路線號唔同走法合併。 */
    internal fun destNameExact(a: String, b: String): Boolean {
        val x = normName(a)
        val y = normName(b)
        return x.isNotBlank() && x == y
    }

    private fun str(o: JSONObject, name: String): String {
        val v = o.opt(name) ?: return ""
        return if (v == JSONObject.NULL) "" else v.toString().trim()
    }

    /** 所有官方可能裝備註嘅欄位合併，用嚟判斷係咪預定／未開出（唔用截短後字串）。 */
    private fun rawRemark(o: JSONObject): String = listOf(
        "rmk_tc", "rmk_en", "rmk", "remarks_tc", "remarks_en", "busRemark", "remark"
    ).map { str(o, it) }.filter { it.isNotBlank() }.joinToString(" ")

    /** 展示用備註：優先中文欄位，兼容 CTB/NLB 單一 rmk 同 MTR Bus busRemark。 */
    private fun displayRemark(o: JSONObject): String {
        val tc = str(o, "rmk_tc").ifBlank { str(o, "remarks_tc") }
        val en = str(o, "rmk_en").ifBlank { str(o, "remarks_en") }
        if (tc.isNotBlank() || en.isNotBlank()) return cleanRemark(tc, en)
        val single = str(o, "rmk").ifBlank { str(o, "busRemark").ifBlank { str(o, "remark") } }
        return cleanRemark(single, "")
    }

    private fun flag(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> v.trim().lowercase() in setOf("1", "true", "yes")
        else -> false
    }

    internal fun cleanRemark(tc: String?, en: String?): String {
        val a = (tc ?: "").trim()
        val b = (en ?: "").trim()
        val raw = if (a.isNotBlank()) a else b
        val clean = raw.replace(Regex("\\s+"), " ")
        return if (clean.length > 10) clean.take(9) + "…" else clean
    }

    /** 官方文字標明「預定／原定／未開出／Scheduled」= 非實時班次；「行車受阻」等實時調整唔算。 */
    internal fun isScheduledRemark(remark: String?): Boolean {
        val r = (remark ?: "").trim().lowercase()
        if (r.isBlank()) return false
        val keys = listOf("原定", "預定", "未開出", "scheduled", "not yet departed", "預定班次")
        return keys.any { r.contains(it) }
    }

    private fun parseLong(v: Any?): Long? {
        return when (v) {
            null -> null
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull()
            else -> null
        }
    }

    private fun extractArray(value: Any?): JSONArray {
        if (value is JSONArray) return value
        if (value is JSONObject) {
            val data = value.opt("data")
            if (data is JSONArray) return data
            if (data is JSONObject) {
                val keys = data.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = data.opt(k)
                    if (v is JSONArray) return v
                }
            }
            val stops = value.optJSONArray("stops")
            if (stops != null) return stops
            val stop = value.optJSONArray("stop")
            if (stop != null) return stop
        }
        return JSONArray()
    }

    private fun getJson(urlText: String): Any? {
        var conn: HttpURLConnection? = null
        return try {
            val connection = URL(urlText).openConnection() as HttpURLConnection
            conn = connection
            connection.requestMethod = "GET"
            connection.connectTimeout = 6000
            connection.readTimeout = 7000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "HKNextBusWidget/2.0 (Android)")
            connection.useCaches = false
            if (connection.responseCode !in 200..299) return null
            val body = BufferedReader(connection.inputStream.bufferedReader(Charsets.UTF_8)).use { it.readText() }
            if (body.isBlank()) null else JSONTokener(body).nextValue()
        } catch (e: Exception) {
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    private fun postJson(urlText: String, body: String): Any? {
        var conn: HttpURLConnection? = null
        return try {
            val connection = URL(urlText).openConnection() as HttpURLConnection
            conn = connection
            connection.requestMethod = "POST"
            connection.connectTimeout = 6000
            connection.readTimeout = 7000
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connection.setRequestProperty("User-Agent", "HKNextBusWidget/2.0 (Android)")
            connection.useCaches = false
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (connection.responseCode !in 200..299) return null
            val text = BufferedReader(connection.inputStream.bufferedReader(Charsets.UTF_8)).use { it.readText() }
            if (text.isBlank()) null else JSONTokener(text).nextValue()
        } catch (e: Exception) {
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (e: Exception) {
                // ignore
            }
        }
    }
}