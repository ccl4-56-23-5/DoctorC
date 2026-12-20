package com.wirelessalien.zipxtract.lan

import org.junit.Assert.*
import org.junit.Test

class DiscoveryPolicyTest {
    @Test fun temporaryFailureDoesNotPoisonTheCable() {
        val probe = AccessoryProbe()
        assertTrue(probe.begin(0))
        assertFalse(probe.begin(100))
        probe.finish(100, false)
        assertFalse(probe.begin(1099))
        assertTrue(probe.begin(1100))
        probe.finish(1200, true)
        assertFalse(probe.begin(7699))
        assertTrue(probe.begin(7700))
    }

    @Test fun manualRetryRestoresBudgetWithoutDuplicatingAnActiveRequest() {
        val probe = AccessoryProbe()
        repeat(4) { i ->
            val now = i * 10000L
            assertTrue(probe.begin(now))
            probe.retry()
            assertFalse(probe.begin(now))
            probe.finish(now, false)
        }
        assertTrue(probe.exhausted)
        assertFalse(probe.begin(60000))
        probe.retry()
        assertTrue(probe.begin(60000))
        assertEquals(listOf(1000L,2000L,4000L,8000L,8000L), (1..5).map(::retryDelay))
    }

    @Test fun localPeersFirstAndBothBroadcastsAreBoundToTheRoute() {
        val lan = LanSubnet(ipv4("192.168.5.6")!!, 24, null, LanLink.WIFI, "wlan0")
        val recent = listOf("192.168.5.2", "192.168.5.2", "192.168.5.6", "10.0.0.1").map { ipv4(it)!! }
        assertEquals(listOf("192.168.5.2", "192.168.5.255", "255.255.255.255"),
            lan.probeTargets(recent).map { it.hostAddress })
        assertTrue(lan.copy(prefix = 32).probeTargets(recent).isEmpty())
        assertEquals(2, lan.probeTargets(emptyList()).size)
    }

    @Test fun onlyDirectedBroadcastForUsableNetworks() {
        val route = LanSubnet(ipv4("192.168.43.67")!!, 26, null, LanLink.WIFI, "wlan0")
        assertEquals("192.168.43.127", route.broadcastAddress()?.hostAddress)
        assertEquals("192.168.255.255", route.copy(prefix=16).broadcastAddress()?.hostAddress)
        for (p in listOf(0,31,32)) assertNull(route.copy(prefix=p).broadcastAddress())
    }
}
