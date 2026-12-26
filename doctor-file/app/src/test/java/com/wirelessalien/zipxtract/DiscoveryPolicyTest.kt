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
        assertTrue(probe.delayed)
        assertFalse(probe.begin(44999))
        assertTrue(probe.begin(45000))
        probe.finish(45000, false)
        assertFalse(probe.begin(45001))
        probe.retry()
        assertTrue(probe.begin(45001))
        assertEquals(listOf(1000L,2000L,4000L,8000L,8000L), (1..5).map(::retryDelay))
    }

    @Test fun usbGrantWaitsAfterDenialAndIgnoresStaleCallbacks() {
        val grant = UsbGrant()
        val first = checkNotNull(grant.request(0))
        grant.retry(1)
        assertNull(grant.request(2))
        grant.result(first)
        assertTrue(grant.denied)
        assertNull(grant.request(100000))
        grant.retry(100001)
        val next = checkNotNull(grant.request(100001))
        assertNotEquals(first, next)
        grant.result(first)
        assertFalse(grant.denied)
        assertNull(grant.request(100002))
        grant.failed(100003)
        assertNull(grant.request(101002))
        assertNotNull(grant.request(101003))
        grant.clear()
        grant.result(next)
        assertFalse(grant.denied)
        assertNotNull(grant.request(101004))
    }

    @Test fun idleRefreshHasBoundedTimeoutAndRejectsLateReplies() {
        val probe = UsbIdleProbe()
        probe.reset(0)
        assertEquals(UsbIdleProbe.Step.WAIT, probe.tick(3999, false))
        assertEquals(UsbIdleProbe.Step.PROBE, probe.tick(4000, false))
        val first = checkNotNull(probe.outstanding)
        assertEquals(UsbIdleProbe.Step.WAIT, probe.tick(9999, true))
        assertEquals(UsbIdleProbe.Step.EXPIRED, probe.tick(10000, false))
        probe.reset(10001)
        assertEquals(UsbIdleProbe.Step.PROBE, probe.tick(10002, true))
        assertFalse(probe.acknowledge(first, 10003))
        assertEquals(UsbIdleProbe.Step.EXPIRED, probe.tick(13002, false))
        probe.reset(13003)
        assertEquals(UsbIdleProbe.Step.PROBE, probe.tick(13004, true))
        assertTrue(probe.acknowledge(checkNotNull(probe.outstanding), 13005))
        assertEquals(UsbIdleProbe.Step.WAIT, probe.tick(16005, false))
        assertNull(probe.outstanding)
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
