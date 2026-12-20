package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EtaClientTest {

    @Test fun scheduledRemarkDetection() {
        assertTrue(EtaClient.isScheduledRemark("原定班次"))
        assertTrue(EtaClient.isScheduledRemark("未開出"))
        assertTrue(EtaClient.isScheduledRemark("Scheduled"))
        assertFalse(EtaClient.isScheduledRemark("行車受阻"))
        assertFalse(EtaClient.isScheduledRemark(""))
    }

    @Test fun nlbDestinationMustMatchExactly() {
        assertTrue(EtaClient.destNameExact("Tong Fuk", "Tong Fuk"))
        assertFalse(EtaClient.destNameExact("Tong Fuk", "Tong Fuk (to Shui Hau)"))
        assertFalse(EtaClient.destNameExact("Tong Fuk (to Shui Hau)", "Tong Fuk"))
    }

    @Test fun scheduledMetaCoversEnglishCtbRemarkAndNlbNoGps() {
        assertTrue(EtaClient.scheduledMeta("Not Yet Departed"))
        assertTrue(EtaClient.scheduledMeta("Scheduled Bus"))
        assertTrue(EtaClient.scheduledMeta("", noGps = true))
        assertFalse(EtaClient.scheduledMeta("行車受阻", noGps = false))
    }

    @Test fun mtrAllowedDestinationsRequiresExplicitDirection() {
        assertEquals(setOf("CENTRAL", "ADMIRALTY"), EtaClient.mtrAllowedDestinations(listOf(" central ", "Admiralty", "")))
        assertTrue(EtaClient.mtrAllowedDestinations(emptyList()).isEmpty())
        assertTrue(EtaClient.mtrAllowedDestinations(listOf(" ", "")).isEmpty())
    }

    @Test fun mtrBusScheduledAndRemarkAreParsed() {
        val a = EtaClient.mtrBusArrival(60, "1", null, 1000L)
        assertTrue(a.scheduled)
        assertEquals(61_000L, a.at)
        val b = EtaClient.mtrBusArrival(120, "0", "行車受阻", 1000L)
        assertFalse(b.scheduled)
        assertEquals("行車受阻", b.remark)
    }

    @Test fun commuteEtaKeepsScheduledFlagFromResult() {
        val now = 2_000_000_000_000L
        val res = EtaClient.EtaResult(listOf(
            EtaClient.EtaArrival(now + 60_000L, "預定班次", scheduled = true),
            EtaClient.EtaArrival(now + 120_000L, "", scheduled = false)
        ))
        val ce = CommuteEta.fromResult(res, now, 6)
        assertTrue(ce.isScheduled(now + 60_000L))
        assertFalse(ce.isScheduled(now + 120_000L))
        assertTrue(ce.anyLiveScheduled(now))
        assertFalse(ce.allLiveScheduled(now))
        assertEquals(now + 60_000L, ce.firstLiveAt(now))
    }

    @Test fun cleanRemarkChoosesChineseAndTruncates() {
        assertEquals("原定班次", EtaClient.cleanRemark("原定班次", "Scheduled"))
        assertEquals("Scheduled", EtaClient.cleanRemark("", " Scheduled "))
        val cut = EtaClient.cleanRemark("123456789012345", "")
        assertEquals(10, cut.length)
        assertTrue(cut.endsWith("…"))
    }


    @Test fun shareKeyMergesCoachAndFavoriteOnlyForSameStopRouteDirection() {
        fun fav(co: String, stopId: String, routeNo: String, bound: String) = WidgetFavorite(
            key = "k", routeKey = "r", co = co, routeNo = routeNo, bound = bound,
            stopKey = "", stopId = stopId, stopName = "", dest = "", destEn = "",
            routeId = "", routeSeq = 0, href = "", walkMin = null, walkDist = null
        )
        // 出門教練同收藏同一站、同一線、同一方向 → 同一合併鍵，只打一次官方 ETA
        assertEquals(
            EtaClient.shareKey(fav("KMB", "S1", "31", "O")),
            EtaClient.shareKey(fav("kmb", " S1 ", "31", "o"))
        )
        // 方向唔同／路線唔同／站唔同／唔支援營辦商 → 唔可以合併
        assertFalse(EtaClient.shareKey(fav("KMB", "S1", "31", "O")) == EtaClient.shareKey(fav("KMB", "S1", "31", "I")))
        assertFalse(EtaClient.shareKey(fav("KMB", "S1", "31", "O")) == EtaClient.shareKey(fav("KMB", "S1", "31A", "O")))
        assertFalse(EtaClient.shareKey(fav("KMB", "S1", "31", "O")) == EtaClient.shareKey(fav("KMB", "S2", "31", "O")))
        assertEquals(null, EtaClient.shareKey(fav("FOO", "S1", "31", "O")))
        assertEquals(null, EtaClient.shareKey(fav("KMB", " ", "31", "O")))
        assertEquals(null, EtaClient.shareKey(fav("KMB", "S1", " ", "O")))
    }
}
