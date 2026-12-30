package com.sonnyapp.camera

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiDiscoveryTest {
    @Test fun ipv6BeforeIpv4() {
        val gateway = wifiGateway(listOf(InetAddress.getByName("fe80::2"), InetAddress.getByName("10.0.2.2")))
        assertEquals(listOf("http://10.0.2.2:64321/dd.xml"), cameraDescriptionUrls("10.0.2.16", gateway, true))
    }

    @Test fun missingGatewayOrHiddenSsid() {
        assertEquals(listOf("http://192.168.122.1:64321/dd.xml"),
            cameraDescriptionUrls("192.168.122.14", null, false))
        val gw = wifiGateway(listOf(InetAddress.getByName("192.168.122.1")))
        assertEquals(1, cameraDescriptionUrls(null, gw, true).size)
    }

    @Test fun ordinaryWifiDoesNotTriggerAutomaticDirectRequest() {
        val gw = wifiGateway(listOf(InetAddress.getByName("192.168.1.1")))
        assertTrue(cameraDescriptionUrls("192.168.1.8", gw, false).isEmpty())
        assertTrue(cameraDescriptionUrls("192.168.1.8", gw, true).isNotEmpty())
        assertTrue(cameraDescriptionUrls(null, null, true).isEmpty())
        val public = wifiGateway(listOf(InetAddress.getByName("203.0.113.1")))
        assertTrue(cameraDescriptionUrls(null, public, true).isEmpty())
    }
}
