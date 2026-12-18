package com.wirelessalien.zipxtract

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wirelessalien.zipxtract.lan.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class DiscoveryDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = "A".repeat(64)
    private val device = LanDevice("FD peer", "Test", LanShape.PHONE)

    @Test fun probeReplyRequiresSameSubnetCorrectChallengeAndOtherIdentity() {
        val route = LanSubnet(ipv4("192.168.50.1")!!, 24, null, LanLink.WIRED, "usb0")
        val raw = """{"id":"$id","nonce":"abc","port":8123,"shape":"PHONE","model":"Peer"}"""
        fun read(ip: String, nonce: String = "abc", own: String? = null) =
            parseLocalReply(raw, nonce, route, ipv4(ip)!!, own)
        assertEquals(LanLink.WIRED, read("192.168.50.2")?.route?.link)
        assertNull(read("192.168.50.1"))
        assertNull(read("192.168.51.2"))
        assertNull(read("192.168.50.2","old"))
        assertNull(read("192.168.50.2",own=id))
    }

    @Test fun actualUdpListenerAnswersAndStopsAdvertisingWhenHidden() {
        val route = lanSubnets(context).first { it.broadcastAddress() != null }
        val address = route.address
        val bytes = address.address
        bytes[3] = (bytes[3].toInt() xor 1).toByte()
        val testRoute = route.copy(address = InetAddress.getByAddress(bytes) as java.net.Inet4Address)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val responder = LocalResponder(scope)
        try {
            responder.update(listOf(LocalOffer(testRoute, 8123, id, device)))
            Thread.sleep(350)
            DatagramSocket(0,address).use { socket ->
                socket.soTimeout = 1800
                val nonce = UUID.randomUUID().toString()
                val data = ("FileDoctorC/1 " + nonce).toByteArray()
                val request = DatagramPacket(data,data.size,address,DISCOVERY_PORT)
                val answer = DatagramPacket(ByteArray(1400),1400)
                socket.send(request)
                socket.receive(answer)
                val peer = parseLocalReply(String(answer.data,0,answer.length),nonce,testRoute,address,null)
                assertEquals(8123,peer?.endpoint?.port)
                assertEquals(device,peer?.device)
                responder.update(emptyList())
                Thread.sleep(200)
                socket.send(request)
                try { socket.receive(answer); fail("Background advertisement") }
                catch (_: java.net.SocketTimeoutException) {}
            }
        } finally { scope.cancel() }
    }

    @Test fun browserSeesServiceAnnouncedAfterOpeningAndIgnoresOwnIdentity() {
        val route = lanSubnets(context).first { it.network != null && it.prefix in 1..29 }
        val bytes = route.address.address
        bytes[3] = (bytes[3].toInt() xor 2).toByte()
        val endpoint = LanEndpoint(InetAddress.getByAddress(bytes) as java.net.Inet4Address, 8123)
        val found = CountDownLatch(1)
        val ins = InstrumentationRegistry.getInstrumentation()
        lateinit var browser: LanDiscovery
        ins.runOnMainSync { browser = LanDiscovery(context, "B".repeat(64)) { list ->
            if (list.any { it.fingerprint == id && it.endpoint == endpoint }) found.countDown()
        } }
        try {
            Thread.sleep(700)
            LanAdvertisement(context.getSystemService(android.net.nsd.NsdManager::class.java),
                endpoint,route,device,id).use {
                assertTrue("Late service discovery",found.await(24, TimeUnit.SECONDS))
            }
        } finally { ins.runOnMainSync { browser.close() } }
    }
}
