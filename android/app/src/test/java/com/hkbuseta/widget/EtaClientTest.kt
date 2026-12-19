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

    @Test fun cleanRemarkChoosesChineseAndTruncates() {
        assertEquals("原定班次", EtaClient.cleanRemark("原定班次", "Scheduled"))
        assertEquals("Scheduled", EtaClient.cleanRemark("", " Scheduled "))
        assertEquals(10, EtaClient.cleanRemark("123456789012345", "").length)
    }
}