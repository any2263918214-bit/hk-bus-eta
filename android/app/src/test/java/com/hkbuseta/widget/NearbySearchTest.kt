package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbySearchTest {
    private val min = 60_000L
    private val now = 1_000_000_000_000L
    private val deadline = now + 45 * min

    private fun stop(name: String, lat: Double, lon: Double, vararg ids: String) =
        NearbyIndex.Stop(name, lat, lon, ids.toList())

    private fun route(no: String, seq: IntArray, cum: IntArray) =
        NearbyIndex.Route("KMB", no, "1", "", "", seq, cum, "11", "11")

    private fun index(vararg routes: NearbyIndex.Route): NearbyIndex {
        // stop0 = 起點（用戶位置）, stop1 = 目的地附近
        val stops = arrayOf(
            stop("起點站", 22.3000, 114.1700, "S0"),
            stop("目的地站", 22.3200, 114.1700, "S1"),
            stop("第二街上車站", 22.3010, 114.1700, "S2")
        )
        return NearbyIndex(stops, Array(routes.size) { routes[it] })
    }

    @Test fun picksEarliestOfficialArrivalAmongCatchableRoutes() {
        val idx = index(
            route("1", intArrayOf(0, 1), intArrayOf(0, 150)),
            route("2", intArrayOf(2, 1), intArrayOf(0, 100))
        )
        // 路線 1：官方 ETA 10 分後，車程 15 分 → 預計 25 分後到
        // 路線 2：官方 ETA 8 分後，車程 10 分 → 預計 18 分後到（最早）
        val rows = mapOf(
            "1" to listOf(EtaClient.OfficialEtaRow("1", "O", "", "", 0, listOf(now + 10 * min))),
            "2" to listOf(EtaClient.OfficialEtaRow("2", "O", "", "", 0, listOf(now + 8 * min)))
        )
        val out = NearbySearch.findBest(idx, 22.3000, 114.1700, 22.3200, 114.1700, deadline, 2, "KMB", "99", clock = { now }) { _, id, _ ->
            if (id == "S2") rows["2"] else rows["1"]
        }
        val trip = out.trip
        assertNotNull(trip)
        assertEquals("2", trip!!.routeNo)
        assertEquals("第二街上車站", trip.boardStopName)
        assertEquals(now + 18 * min, trip.arrivalAt)
        assertEquals(BoardingLogic.KIND_ALT, trip.kind)
        assertTrue(trip.slackMin >= 0)
        // 落車站一定要係真正目的地附近嗰站，唔好填路線終點站名；座標同官方站序都要齊
        assertEquals("目的地站", trip.alightStopName)
        assertEquals(22.3200, trip.alightLat, 1e-9)
        assertEquals(114.1700, trip.alightLon, 1e-9)
        assertEquals(1, trip.boardSeq)
        assertEquals(2, trip.alightSeq)
    }

    @Test fun rejectsOfficialEtaThatIsTooSoonToWalkThere() {
        val idx = index(route("1", intArrayOf(0, 1), intArrayOf(0, 150)))
        // 起點距上車站約 111 米，估算步行 2 分；buffer 2 → 要最少 4 分；官方 2 分後到站 → 趕唔切
        val out = NearbySearch.findBest(idx, 22.3000, 114.1700, 22.3200, 114.1700, deadline, 2, "KMB", "99", clock = { now }) { _, _, _ ->
            listOf(EtaClient.OfficialEtaRow("1", "O", "", "", 0, listOf(now + 2 * min)))
        }
        assertNull(out.trip)
        assertEquals("no_candidate", out.reason)
    }

    @Test fun neverInventsTripWhenOfficialEndpointFailsOrReturnsNothing() {
        val idx = index(route("1", intArrayOf(0, 1), intArrayOf(0, 150)))
        val failed = NearbySearch.findBest(idx, 22.3000, 114.1700, 22.3200, 114.1700, deadline, 2, "KMB", "99", clock = { now }) { _, _, _ -> null }
        assertNull(failed.trip)
        assertEquals("network", failed.reason)

        val empty = NearbySearch.findBest(idx, 22.3000, 114.1700, 22.3200, 114.1700, deadline, 2, "KMB", "99", clock = { now }) { _, _, _ -> emptyList() }
        assertNull(empty.trip)
        assertEquals("no_candidate", empty.reason)
    }

    @Test fun excludesOriginalRouteAndRespectsDeadline() {
        val idx = index(route("1", intArrayOf(0, 1), intArrayOf(0, 150)))
        val excluded = NearbySearch.findBest(idx, 22.3000, 114.1700, 22.3200, 114.1700, deadline, 2, "KMB", "1", clock = { now }) { _, _, _ ->
            listOf(EtaClient.OfficialEtaRow("1", "O", "", "", 0, listOf(now + 5 * min)))
        }
        assertNull(excluded.trip)

        // deadline 只剩 10 分鐘，車程 15 分 → 靜態已經唔夠時間，唔會浪費官方請求
        var calls = 0
        val tight = NearbySearch.findBest(idx, 22.3000, 114.1700, 22.3200, 114.1700, now + 10 * min, 2, "KMB", "99", clock = { now }) { _, _, _ ->
            calls++; emptyList()
        }
        assertNull(tight.trip)
        assertEquals(0, calls)
    }

    @Test fun noLocationIsReportedHonestly() {
        val idx = index(route("1", intArrayOf(0, 1), intArrayOf(0, 150)))
        val out = NearbySearch.findBest(idx, Double.NaN, Double.NaN, 22.32, 114.17, deadline, 2, "KMB", "99", clock = { now }) { _, _, _ -> emptyList() }
        assertNull(out.trip)
        assertEquals("no_location", out.reason)
    }

    @Test fun usesFreshClockWhenNetworkFetchRunsSlow() {
        val idx = index(route("1", intArrayOf(0, 1), intArrayOf(0, 150)))
        // 搜尋開始時係 now；網絡期間真實時間過咗 5 分鐘，官方 ETA now+3 分（評估時已過站 2 分鐘）唔可以再當趕得切
        var tick = now
        val seenFetchNow = java.util.concurrent.atomic.AtomicLong(-1L)
        val stale = NearbySearch.findBest(
            idx, 22.3000, 114.1700, 22.3200, 114.1700, deadline, 2, "KMB", "99",
            clock = { tick }
        ) { _, _, fetchNow ->
            seenFetchNow.set(fetchNow)
            tick = now + 5 * min
            listOf(EtaClient.OfficialEtaRow("1", "O", "", "", 0, listOf(now + 3 * min)))
        }
        assertEquals(now, seenFetchNow.get())
        assertNull(stale.trip)
        assertEquals("no_candidate", stale.reason)

        // 同一慢網絡情況下 ETA 係 now+12 分、評估時 now+5 分（仲有 7 分鐘）→ 要接受
        tick = now
        val fresh = NearbySearch.findBest(
            idx, 22.3000, 114.1700, 22.3200, 114.1700, deadline, 2, "KMB", "99",
            clock = { tick }
        ) { _, _, _ ->
            tick = now + 5 * min
            listOf(EtaClient.OfficialEtaRow("1", "O", "", "", 0, listOf(now + 12 * min)))
        }
        val trip = fresh.trip
        assertNotNull(trip)
        assertEquals(now + 27 * min, trip!!.arrivalAt)
        assertEquals(BoardingLogic.KIND_ALT, trip.kind)
    }

    @Test fun decodesBothGzipAssetAndAgpDecompressedJson() {
        val json = "{\"stops\":[],\"routes\":[]}"
        assertEquals(json, NearbyIndex.decodeIndexText(json.toByteArray(Charsets.UTF_8)))
        val bos = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(bos).use { it.write(json.toByteArray(Charsets.UTF_8)) }
        assertEquals(json, NearbyIndex.decodeIndexText(bos.toByteArray()))
    }
}
