package com.wirelessalien.zipxtract.lan

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.*
import java.util.UUID

internal data class LocalOffer(val route: LanSubnet, val port: Int, val id: String, val device: LanDevice)

internal const val DISCOVERY_PORT = 42863
private const val PREFIX = "FileDoctorC/1 "
private const val WAIT = 900
private const val LIMIT = 1200

internal fun LanSubnet.broadcastAddress(): Inet4Address? {
    if (prefix !in 1..30 || address.isLoopbackAddress || address.isAnyLocalAddress) return null
    val bytes = address.address
    for (i in prefix until 32) {
        val n = i / 8
        bytes[n] = (bytes[n].toInt() or (128 ushr (i % 8))).toByte()
    }
    return InetAddress.getByAddress(bytes) as Inet4Address
}

private fun DatagramPacket.text() = String(data, offset, length, Charsets.UTF_8)
private fun DatagramSocket.reply(data: ByteArray, address: InetAddress, port: Int) =
    send(DatagramPacket(data, data.size, address, port))

// Short-lived hints from peers that have just queried this foreground listener.
private object RecentQueries {
    private val times = linkedMapOf<Inet4Address, Long>()
    @Synchronized fun saw(ip: Inet4Address, now: Long) {
        times.remove(ip)
        if (times.size >= 12) times.remove(times.keys.first())
        times[ip] = now
    }
    @Synchronized fun on(route: LanSubnet): List<Inet4Address> {
        val now = SystemClock.elapsedRealtime()
        return times.filter { (ip, time) -> now - time < 30000L && route.contains(ip) && ip != route.address }.keys.toList()
    }
}

/** Only while the existing foreground HTTPS receiver is advertised. No files or paths. */
internal class LocalResponder(private val scope: CoroutineScope) {
    @Volatile private var offers = emptyList<LocalOffer>()
    private var worker: Job? = null

    fun update(current: List<LocalOffer>) {
        offers = current
        if (current.isEmpty() || worker?.isActive == true) return
        worker = scope.launch(Dispatchers.IO) {
            runCatching {
                DatagramSocket(DISCOVERY_PORT).use { socket ->
                    socket.soTimeout = WAIT
                    val bytes = ByteArray(80)
                    val nextReply = linkedMapOf<InetAddress,Long>()
                    while (isActive && offers.isNotEmpty()) {
                        val packet = DatagramPacket(bytes, bytes.size)
                        try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
                        val now = SystemClock.elapsedRealtime()
                        if (now < (nextReply[packet.address] ?: 0L) || packet.port < 1024) continue
                        val remote = packet.address as? Inet4Address ?: continue
                        val offer = offers.firstOrNull { it.route.contains(remote) && it.route.address != remote } ?: continue
                        val request = packet.text()
                        if (!request.startsWith(PREFIX)) continue
                        val nonce = request.removePrefix(PREFIX)
                        if (nonce.length != 36 || nonce.any { it !in "0123456789abcdef-" }) continue
                        if(nextReply.size >= 64) nextReply.clear()
                        nextReply[remote] = now + 100
                        RecentQueries.saw(remote, now)
                        val reply = JSONObject().put("nonce", nonce).put("id", offer.id).put("port", offer.port)
                            .put("model", offer.device.model.take(48)).put("brand", offer.device.brand.take(24))
                            .put("shape", offer.device.shape.name).put("link", offer.route.link.name).toString().toByteArray()
                        if (offer in offers) runCatching { socket.reply(reply, remote, packet.port) }
                    }
                }
            }
        }
    }
}

internal fun parseLocalReply(raw: String, nonce: String, route: LanSubnet, source: Inet4Address,
                             own: String?): LanPeer? = runCatching {
    if (source == route.address || !route.contains(source) || raw.length > LIMIT) return null
    val json = JSONObject(raw)
    val id = json.getString("id")
    val port = json.getInt("port")
    if (json.getString("nonce") != nonce || id == own || !LanTls.validFingerprint(id) || port !in 1..65535) return null
    fun text(key: String) = json.optString(key).filterNot {
        it.isISOControl() || it in '‪'..'‮' || it in '⁦'..'⁩'
    }.trim().take(60)
    val shape = LanShape.entries.firstOrNull { it.name == text("shape") } ?: if (text("shape") == "DESKTOP") LanShape.PC else LanShape.PHONE
    LanPeer(LanEndpoint(source, port), id, LanDevice(DeviceModels.pretty(text("model").ifBlank { "附近设备" }), text("brand"), shape), true, route)
}.getOrNull()

internal fun LanSubnet.probeTargets(recent: List<Inet4Address>): List<Inet4Address> {
    val directed = broadcastAddress() ?: return emptyList()
    return (recent.filter { contains(it) && it != address && !it.isLoopbackAddress && !it.isMulticastAddress && !it.isAnyLocalAddress } +
        listOf(directed, ipv4("255.255.255.255")!!)).distinct()
}

internal fun discoverLocal(route: LanSubnet, own: String?, onPeer: (LanPeer) -> Unit) {
    val destinations = route.probeTargets(RecentQueries.on(route))
    if (destinations.isEmpty()) return
    val nonce = UUID.randomUUID().toString()
    DatagramSocket(null).use { socket ->
        socket.broadcast = true
        route.network?.bindSocket(socket)
        socket.bind(InetSocketAddress(route.address, 0))
        val query = (PREFIX + nonce).toByteArray()
        // A missed directed broadcast should not hide an already active desktop.
        destinations.forEach { ip -> runCatching { socket.reply(query, ip, DISCOVERY_PORT) } }
        val end = SystemClock.elapsedRealtime() + WAIT
        val bytes = ByteArray(LIMIT + 1)
        repeat(64) {
            val left = end - SystemClock.elapsedRealtime()
            if (left <= 0) return
            socket.soTimeout = left.toInt()
            val packet = DatagramPacket(bytes, bytes.size)
            try { socket.receive(packet) } catch (_: SocketTimeoutException) { return }
            val source = packet.address as? Inet4Address ?: return@repeat
            if (packet.port == DISCOVERY_PORT && packet.length <= LIMIT)
                parseLocalReply(packet.text(), nonce, route, source, own)?.let(onPeer)
        }
    }
}

/** Scoped to one chooser. A new route or a silent system browser starts a fresh round. */
internal class LanDiscovery(private val context: Context, private val own: String?,
                            private val changed: (List<LanPeer>) -> Unit) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var round: NsdRound? = null
    private var generation = 0
    private var nsd = emptyList<LanPeer>()
    private var last = emptyList<LanPeer>()
    private val local = mutableMapOf<LanPeer, Long>()

    private fun publish() {
        val now = SystemClock.elapsedRealtime()
        local.entries.removeAll { now - it.value > 8500 }
        val peers = (local.keys.sortedByDescending { local[it] } + nsd)
            .distinctBy { it.fingerprint to it.route.link }
            .sortedWith(compareBy({ it.device.model }, { it.fingerprint }, { it.route.link }))
        if (last != peers) { last = peers; changed(peers) }
    }

    init {
        scope.launch {
            var previous: Set<LanSubnet>? = null
            var restart = 0L
            var query = 0L
            while (isActive) {
                val routes = withContext(Dispatchers.IO) { runCatching { lanSubnets(context).toSet() }.getOrDefault(emptySet()) }
                val now = SystemClock.elapsedRealtime()
                if (routes != previous || (now >= restart && nsd.isEmpty())) {
                    val token = ++generation
                    round?.close()
                    nsd = emptyList()
                    local.keys.removeAll { it.route !in routes }
                    previous = routes
                    query = 0
                    restart = now + 12000
                    round = runCatching { NsdRound(context, own) { found ->
                        if (token == generation) { nsd = found; publish() }
                    } }.getOrNull()
                }
                if (now >= query) {
                    query = now + if (local.isEmpty() && nsd.isEmpty()) 1500 else 3000
                    val token = generation
                    routes.forEach { route ->
                        launch(Dispatchers.IO) {
                            runCatching { discoverLocal(route, own) { peer ->
                                scope.launch {
                                    if (token == generation && (local.size < 64 || peer in local)) {
                                        local[peer] = SystemClock.elapsedRealtime()
                                        publish()
                                    }
                                }
                            } }
                        }
                    }
                }
                publish()
                delay(1000)
            }
        }
    }

    override fun close() {
        generation++
        scope.cancel()
        round?.close()
    }
}
