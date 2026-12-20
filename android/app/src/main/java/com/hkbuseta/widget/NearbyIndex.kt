package com.hkbuseta.widget

import android.content.Context
import android.util.Log
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v2.12.19 附近站替代：本機離線索引。
 *
 * 索引由 tools/build_nearby_index.py 用官方資料產生：
 *  - 運輸署 PT-GTFS（網頁內嵌 RNET 的站序、座標、班次表分站行車時間）；
 *  - 九巴／龍運官方站點清單（data.etabus.gov.hk）；
 *  - 城巴／嶼巴／專線小巴官方站點資料（內嵌 CODATA／GMB_DATA）。
 *
 * 索引只有「站點座標／候選官方站 ID／路線站序／官方班次表分站行車時間」，
 * 完全冇實時 ETA；實時到站時間一律由 NearbySearch 經 EtaClient 向官方接口即時取得。
 */
internal class NearbyIndex internal constructor(
    val stops: Array<Stop>,
    val routes: Array<Route>
) {
    class Stop(
        val name: String,
        val lat: Double,
        val lon: Double,
        val ids: List<String>
    )

    class Route(
        val co: String,
        val routeNo: String,
        val dir: String,
        val gmbId: String,
        val destEn: String,
        val seq: IntArray,
        val cumTenths: IntArray,
        val pickup: String,
        val dropoff: String
    ) {
        val bound: String get() = if (dir == "2") "I" else "O"

        fun pickupAllowed(pos: Int): Boolean =
            pickup.isEmpty() || pickup.getOrNull(pos) != '0'

        fun dropoffAllowed(pos: Int): Boolean =
            dropoff.isEmpty() || dropoff.getOrNull(pos) != '0'
    }

    /** 每個站點出現喺邊啲路線、邊個站序位置：[routeIdx, pos, routeIdx, pos...]。 */
    val occurrences: Array<IntArray> by lazy { buildOccurrences() }

    private fun buildOccurrences(): Array<IntArray> {
        val counts = IntArray(stops.size)
        for (r in routes) for (s in r.seq) if (s in stops.indices) counts[s]++
        val out = Array(stops.size) { IntArray(0) }
        val fill = IntArray(stops.size)
        val buf = Array(stops.size) { IntArray(counts[it] * 2) }
        for (ri in routes.indices) {
            val r = routes[ri]
            for (pos in r.seq.indices) {
                val s = r.seq[pos]
                if (s !in stops.indices) continue
                val p = fill[s] * 2
                buf[s][p] = ri
                buf[s][p + 1] = pos
                fill[s]++
            }
        }
        for (i in out.indices) out[i] = buf[i]
        return out
    }

    companion object {
        private const val TAG = "NextBusWidget"
        private const val ASSET = "nearby_index.json.gz"

        @Volatile
        private var cached: NearbyIndex? = null

        /** AGP 合併 assets 時會自動把 .gz 解壓成 nearby_index.json；兩種格式都要讀得。 */
        internal fun decodeIndexText(bytes: ByteArray): String {
            val gz = bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
            return if (gz) {
                GZIPInputStream(java.io.ByteArrayInputStream(bytes)).bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                String(bytes, Charsets.UTF_8)
            }
        }

        private fun readAssetBytes(app: android.content.Context, vararg names: String): ByteArray {
            var last: Exception? = null
            for (name in names) {
                try {
                    return app.assets.open(name).use { it.readBytes() }
                } catch (e: Exception) {
                    last = e
                }
            }
            throw last ?: java.io.FileNotFoundException(names.first())
        }

        fun load(context: Context): NearbyIndex? {
            cached?.let { return it }
            synchronized(this) {
                cached?.let { return it }
                try {
                    val app = context.applicationContext
                    val text = decodeIndexText(readAssetBytes(app, ASSET, "nearby_index.json"))
                    val root = org.json.JSONObject(text)
                    val stopArr = root.optJSONArray("stops") ?: return null
                    val routeArr = root.optJSONArray("routes") ?: return null
                    val stops = ArrayList<Stop>(stopArr.length())
                    for (i in 0 until stopArr.length()) {
                        val a = stopArr.optJSONArray(i) ?: continue
                        val ids = ArrayList<String>()
                        val idArr = a.optJSONArray(3)
                        if (idArr != null) for (j in 0 until idArr.length()) {
                            val v = idArr.optString(j, "").trim()
                            if (v.isNotBlank()) ids.add(v)
                        }
                        stops.add(Stop(a.optString(0), a.optDouble(1, Double.NaN), a.optDouble(2, Double.NaN), ids))
                    }
                    val routes = ArrayList<Route>(routeArr.length())
                    for (i in 0 until routeArr.length()) {
                        val a = routeArr.optJSONArray(i) ?: continue
                        val seqA = a.optJSONArray(5) ?: continue
                        val cumA = a.optJSONArray(6) ?: continue
                        if (seqA.length() < 2 || cumA.length() != seqA.length()) continue
                        val seq = IntArray(seqA.length()) { seqA.optInt(it, 0) }
                        val cum = IntArray(cumA.length()) { cumA.optInt(it, 0) }
                        routes.add(Route(
                            co = a.optString(0),
                            routeNo = a.optString(1),
                            dir = a.optString(2),
                            gmbId = a.optString(3),
                            destEn = a.optString(4),
                            seq = seq,
                            cumTenths = cum,
                            pickup = a.optString(7),
                            dropoff = a.optString(8)
                        ))
                    }
                    if (stops.isEmpty() || routes.isEmpty()) return null
                    val idx = NearbyIndex(stops.toTypedArray(), routes.toTypedArray())
                    cached = idx
                    return idx
                } catch (e: Exception) {
                    Log.w(TAG, "nearby index load failed", e)
                    return null
                }
            }
        }
    }
}

/**
 * 附近站候選搜尋：
 *  1. 以目前位置搵 650 米內可步行到嘅站；
 *  2. 只保留官方班次表顯示可喺 deadline 前到目的地嘅路線／上落站組合；
 *  3. 逐個候選站向官方實時 ETA 接口取數，只有「官方實時 ETA 顯示趕得切」先會回傳；
 *  4. 按預計到達目的地時間排序，揀最早到達。
 */
internal object NearbySearch {
    private const val ORIGIN_RADIUS_M = 650.0
    private const val DEST_RADIUS_M = 650.0
    private const val WALK_DETOUR = 1.28
    private const val WALK_M_PER_MIN = 78.0
    private const val MAX_STOP_NODES_TO_FETCH = 10

    data class Outcome(
        val trip: BoardingTrip? = null,
        val reason: String = "",
        val fetchedStops: Int = 0,
        val networkFailures: Int = 0
    )

    private data class Plan(
        val routeIdx: Int,
        val route: NearbyIndex.Route,
        val boardPos: Int,
        val alightPos: Int,
        val stopRef: Int,
        val stop: NearbyIndex.Stop,
        val walkMin: Int,
        val rideMin: Int,
        val postWalkMin: Int,
        val destStopName: String,
        val alightStopRef: Int,
        val alightStopName: String,
        val lowerBoundMin: Int
    )

    private data class AlightOption(val pos: Int, val distM: Double, val name: String, val stopRef: Int)

    private fun rad(x: Double) = x * Math.PI / 180.0

    fun distanceM(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val dlat = rad(la2 - la1)
        val dlon = rad(lo2 - lo1)
        val q = sin(dlat / 2) * sin(dlat / 2) +
            cos(rad(la1)) * cos(rad(la2)) * sin(dlon / 2) * sin(dlon / 2)
        return 6371000.0 * 2 * atan2(sqrt(q), sqrt(1 - q))
    }

    fun walkMinForDistance(distM: Double): Int = max(1, (distM / WALK_M_PER_MIN).roundToInt())

    private fun normName(s: String): String =
        s.lowercase().replace(Regex("[\\s,，、.。()（）\\-–—_·・/]"), "")

    private fun destNameLike(a: String, b: String): Boolean = EtaClient.destNameExact(a, b)

    private fun rowMatches(route: NearbyIndex.Route, row: EtaClient.OfficialEtaRow): Boolean {
        return when (route.co.uppercase()) {
            "KMB", "LWB" -> row.route.trim().equals(route.routeNo.trim(), true) &&
                row.dir.trim().uppercase() == route.bound
            "CTB" -> row.route.trim().equals(route.routeNo.trim(), true) &&
                row.dir.trim().uppercase() == route.bound
            "NLB" -> row.route.trim().equals(route.routeNo.trim(), true) &&
                destNameLike(route.destEn, row.dest)
            "GMB" -> {
                val seq = route.dir.toIntOrNull() ?: 0
                row.routeId.trim() == route.gmbId.trim() && row.routeSeq == seq
            }
            "MTR" -> row.route.trim().equals(route.routeNo.trim(), true)
            else -> false
        }
    }

    fun findBest(
        index: NearbyIndex?,
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double,
        deadlineAt: Long,
        bufferMin: Int,
        excludeCo: String,
        excludeRouteNo: String,
        clock: () -> Long = { System.currentTimeMillis() },
        fetcher: (String, String, Long) -> List<EtaClient.OfficialEtaRow>? = { co, id, now -> EtaClient.fetchStopEtas(co, id, now) }
    ): Outcome {
        if (index == null) return Outcome(reason = "index_error")
        if (originLat.isNaN() || originLon.isNaN() || destLat.isNaN() || destLon.isNaN()) {
            return Outcome(reason = "no_location")
        }
        // v2.12.42：唔好全程沿用啟動時嘅 nowMs——網絡慢或者跨午夜時，要用當時真實時間判斷趕唔趕得切。
        val remainMin = (deadlineAt - clock()) / 60_000.0
        if (remainMin <= 0.0) return Outcome(reason = "past_deadline")

        // 1) 目的地附近可落車站
        val alightByRoute = HashMap<Int, MutableList<AlightOption>>()
        for (si in index.stops.indices) {
            val s = index.stops[si]
            if (s.lat.isNaN() || s.lon.isNaN()) continue
            val dd = distanceM(s.lat, s.lon, destLat, destLon)
            if (dd > DEST_RADIUS_M) continue
            val occ = index.occurrences[si]
            var i = 0
            while (i + 1 < occ.size) {
                val ri = occ[i]
                val pos = occ[i + 1]
                val r = index.routes[ri]
                if (r.dropoffAllowed(pos)) {
                    alightByRoute.getOrPut(ri) { ArrayList() }.add(AlightOption(pos, dd, s.name, si))
                }
                i += 2
            }
        }
        if (alightByRoute.isEmpty()) return Outcome(reason = "no_candidate")

        // 2) 目前位置附近可步行到嘅站（按距離排序，最多 60 個）
        data class NearStop(val ref: Int, val straight: Double)
        val near = ArrayList<NearStop>()
        for (si in index.stops.indices) {
            val s = index.stops[si]
            if (s.lat.isNaN() || s.lon.isNaN()) continue
            val d = distanceM(originLat, originLon, s.lat, s.lon)
            if (d <= ORIGIN_RADIUS_M) near.add(NearStop(si, d))
        }
        if (near.isEmpty()) return Outcome(reason = "no_nearby_stop")
        near.sortBy { it.straight }

        // 3) 為每個候選站找最佳「上車站→目的地附近落車站」組合
        val plans = ArrayList<Plan>()
        val exCo = excludeCo.trim().uppercase()
        val exNo = excludeRouteNo.trim().uppercase()
        val buffer = max(0, bufferMin)
        for (ns in near) {
            val s = index.stops[ns.ref]
            if (s.ids.isEmpty()) continue
            val walkDist = ns.straight * WALK_DETOUR
            val walkMin = walkMinForDistance(walkDist)
            val occ = index.occurrences[ns.ref]
            var i = 0
            while (i + 1 < occ.size) {
                val ri = occ[i]
                val boardPos = occ[i + 1]
                val r = index.routes[ri]
                if (r.co.uppercase() == exCo && r.routeNo.uppercase() == exNo) {
                    i += 2; continue
                }
                if (!r.pickupAllowed(boardPos)) { i += 2; continue }
                val alights = alightByRoute[ri]
                if (alights == null) { i += 2; continue }
                var bestAl: AlightOption? = null
                var bestRide = 0
                var bestPost = 0
                var bestScore = Int.MAX_VALUE
                var bestDestRef = ""
                for (al in alights) {
                    if (al.pos <= boardPos) continue
                    if (al.pos !in r.seq.indices || boardPos !in r.seq.indices) continue
                    val tenths = r.cumTenths.getOrNull(al.pos)?.minus(r.cumTenths.getOrNull(boardPos) ?: 0) ?: continue
                    if (tenths <= 0) continue
                    val rideMin = max(1, (tenths / 10.0).roundToInt())
                    val postMin = if (al.distM <= 20.0) 0 else walkMinForDistance(al.distM * WALK_DETOUR)
                    val score = rideMin + postMin
                    if (score < bestScore) {
                        bestScore = score
                        bestAl = al
                        bestRide = rideMin
                        bestPost = postMin
                    }
                }
                if (bestAl == null) { i += 2; continue }
                val lower = walkMin + buffer + bestRide + bestPost
                if (lower <= remainMin) {
                    // 用路線最後一站做方向顯示；呢個係官方站名，唔係自製資料
                    val lastRef = r.seq.lastOrNull()
                    val dirText = if (lastRef != null && lastRef in index.stops.indices) index.stops[lastRef].name else ""
                    plans.add(Plan(
                        routeIdx = ri, route = r, boardPos = boardPos, alightPos = bestAl.pos,
                        stopRef = ns.ref, stop = s, walkMin = walkMin, rideMin = bestRide,
                        postWalkMin = bestPost, destStopName = dirText,
                        alightStopRef = bestAl.stopRef, alightStopName = bestAl.name,
                        lowerBoundMin = lower
                    ))
                }
                i += 2
            }
        }
        if (plans.isEmpty()) return Outcome(reason = "no_candidate")

        // 同一站只需向官方取一次 ETA；先處理靜態上最早可能到達嘅站
        plans.sortWith(compareBy<Plan> { it.lowerBoundMin }.thenBy { it.walkMin })
        val byStop = LinkedHashMap<Int, MutableList<Plan>>()
        for (p in plans) {
            val list = byStop.getOrPut(p.stopRef) { ArrayList() }
            if (list.size < 8) list.add(p)
            if (byStop.size >= MAX_STOP_NODES_TO_FETCH && !byStop.containsKey(p.stopRef)) break
        }
        val chosenStops = byStop.entries.take(MAX_STOP_NODES_TO_FETCH)

        data class NodeOutcome(val rows: List<EtaClient.OfficialEtaRow>?, val usedId: String)
        fun fetchNode(entry: Map.Entry<Int, MutableList<Plan>>): NodeOutcome {
            val stop = index.stops[entry.key]
            val co = entry.value.first().route.co
            var lastRows: List<EtaClient.OfficialEtaRow>? = null
            for (id in stop.ids.take(3)) {
                val rows = fetcher(co, id, clock())
                if (rows == null) continue
                lastRows = rows
                val hit = entry.value.any { plan -> rows.any { rowMatches(plan.route, it) } }
                if (hit) return NodeOutcome(rows, id)
            }
            return NodeOutcome(lastRows, "")
        }

        val nodeResults = HashMap<Int, NodeOutcome>()
        var networkFailures = 0
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = chosenStops.map { entry ->
                entry.key to pool.submit(java.util.concurrent.Callable<NodeOutcome> { fetchNode(entry) })
            }
            for ((stopRef, fut) in futures) {
                try {
                    val res: NodeOutcome = fut.get()
                    nodeResults[stopRef] = res
                    if (res.rows == null) networkFailures++
                } catch (e: Exception) {
                    networkFailures++
                    Log.w("NextBusWidget", "nearby eta fetch failed stop=$stopRef", e)
                }
            }
        } finally {
            pool.shutdownNow()
        }

        // 4) 只接受官方實時 ETA 顯示趕得切嘅候選；按預計到達時間排序
        data class Scored(val trip: BoardingTrip, val arrivalAt: Long, val walkMin: Int)
        val found = ArrayList<Scored>()
        var sawOfficialResponse = false
        for (entry in chosenStops) {
            val stopRef = entry.key
            val nr = nodeResults[stopRef] ?: continue
            val rows = nr.rows ?: continue
            sawOfficialResponse = true
            val usedId = nr.usedId
            for (plan in entry.value) {
                for (row in rows) {
                    if (!rowMatches(plan.route, row)) continue
                    for (t in row.etas) {
                        // 官方標明「原定／預定班次」唔係實時 GPS，唔當佢係實時可趕班次
                        if (t in row.nonRealtime) continue
                        // 幾秒前剛到站嘅官方 ETA 唔好當仲趕得切；用評估嗰刻嘅實時時間，避免跨午夜用咗過期 now
                        val evalNow = clock()
                        if (t < evalNow - 15_000L) continue
                        val ev = BoardingLogic.evaluateTrip(
                            etaAt = t, nowMs = evalNow, walkMin = plan.walkMin,
                            bufferMin = buffer, rideMin = plan.rideMin,
                            postWalkMin = plan.postWalkMin, deadlineAt = deadlineAt
                        )
                        if (!ev.catchable || !ev.onTime) continue
                        // 有官方站 ID 先用；萬一候選 ID 未對到，用索引內第一個官方候選 ID（仍經官方回應驗證）
                        val oid = usedId.ifBlank { plan.stop.ids.firstOrNull().orEmpty() }
                        val alightStop = index.stops.getOrNull(plan.alightStopRef)
                        val alightId = if (alightStop != null && alightStop.ids.size == 1) alightStop.ids[0] else ""
                        val trip = BoardingTrip(
                            kind = BoardingLogic.KIND_ALT,
                            co = plan.route.co,
                            routeNo = plan.route.routeNo,
                            bound = plan.route.bound,
                            routeDest = plan.destStopName,
                            boardStopName = plan.stop.name,
                            boardStopId = oid,
                            boardLat = plan.stop.lat,
                            boardLon = plan.stop.lon,
                            boardSeq = plan.boardPos + 1,
                            alightStopName = plan.alightStopName,
                            alightStopId = alightId,
                            alightLat = alightStop?.lat ?: Double.NaN,
                            alightLon = alightStop?.lon ?: Double.NaN,
                            alightSeq = plan.alightPos + 1,
                            gmbRouteId = plan.route.gmbId,
                            gmbRouteSeq = plan.route.dir.toIntOrNull() ?: 0,
                            destEn = plan.route.destEn,
                            href = "",
                            walkMin = plan.walkMin,
                            etaAt = t,
                            rideMin = plan.rideMin,
                            postWalkMin = plan.postWalkMin,
                            arrivalAt = ev.arrivalAt,
                            slackMin = ev.slackMin
                        )
                        found.add(Scored(trip, ev.arrivalAt, plan.walkMin))
                    }
                }
            }
        }
        if (found.isEmpty()) {
            val reason = when {
                networkFailures > 0 && !sawOfficialResponse -> "network"
                networkFailures > 0 && sawOfficialResponse -> "network_partial"
                else -> "no_candidate"
            }
            return Outcome(reason = reason, fetchedStops = chosenStops.size, networkFailures = networkFailures)
        }
        // 最早到達優先；同時間揀步行較少
        found.sortWith(compareBy<Scored> { it.arrivalAt }.thenBy { it.walkMin })
        return Outcome(trip = found.first().trip, fetchedStops = chosenStops.size, networkFailures = networkFailures)
    }
}
