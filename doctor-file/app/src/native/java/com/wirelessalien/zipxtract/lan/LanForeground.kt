package com.wirelessalien.zipxtract.lan

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import androidx.window.layout.WindowMetricsCalculator
import com.wirelessalien.zipxtract.helper.AppEvent
import com.wirelessalien.zipxtract.helper.EventBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

internal enum class LanShape(val label: String) {
    PHONE("手机"), TABLET("平板"), PC("电脑"), FOLDABLE("折叠屏")
}

internal data class LanDevice(val model: String, val brand: String, val shape: LanShape) {
    companion object {
        val localModel by lazy {
            DeviceModels.localName(Build.MODEL.ifBlank { "FileDoctorC" }) { editionHints() }
        }

        // Only queried on the 17 Ultra family, which launched after API 31.
        @android.annotation.SuppressLint("NewApi")
        private fun editionHints() = listOf(Build.SKU, Build.ODM_SKU, Build.PRODUCT, Build.DEVICE, XiaomiMarketName.read())

        fun current(activity: Activity, hasFold: Boolean = false): LanDevice {
            val metrics = WindowMetricsCalculator.getOrCreate().computeMaximumWindowMetrics(activity).bounds
            val shortDp = minOf(metrics.width(), metrics.height()) / activity.resources.displayMetrics.density
            val hinge = activity.getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) != null
            val shape = when {
                activity.packageManager.hasSystemFeature("android.hardware.type.pc") -> LanShape.PC
                hasFold || hinge -> LanShape.FOLDABLE
                shortDp >= 600f -> LanShape.TABLET
                else -> LanShape.PHONE
            }
            val name = localModel
            return LanDevice(name,
                Build.BRAND.takeUnless { it.isBlank() || it.equals("unknown", true) } ?: Build.MANUFACTURER, DeviceModels.shape(name, shape))
        }
    }
}

private object XiaomiMarketName {
    private external fun marketName(): ByteArray?

    fun read(): String = try {
        System.loadLibrary("zipdoctor_times")
        marketName()?.decodeToString().orEmpty()
    } catch (_: LinkageError) {
        ""
    } catch (_: SecurityException) {
        ""
    }
}

internal data class LanPeer(val endpoint: LanEndpoint, val fingerprint: String, val device: LanDevice,
                            val supportsTree: Boolean, val route: LanSubnet)

/** LAN tasks and the receiving socket belong to the app process, independently of page lifetimes. */
internal class LanForeground(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val _pending = MutableStateFlow<LanReceiver.Offer?>(null)
    val pending = _pending.asStateFlow()
    private val _sending = MutableStateFlow<LanTask?>(null)
    val sending = _sending.asStateFlow()
    private val _receiving = MutableStateFlow<LanTask?>(null)
    val receiving = _receiving.asStateFlow()
    private data class Sender(val send: ((LanProgress) -> Unit) -> LanBatchResult, val cancel: () -> Unit)
    private var sender: Sender? = null
    private val usb = UsbCable(context, scope, { postOffer(null, it) },
        { id, progress -> updateProgress(_receiving, id, progress) }, ::finishReceive, ::scheduleUsb)
    val usbStatus get() = usb.status
    private val desktopCable = DesktopCable(scope, { postOffer(null, it) },
        { id, progress -> updateProgress(_receiving, id, progress) }, ::finishReceive)
    val desktopPeer get() = desktopCable.peer
    private val localResponder = LocalResponder(scope)
    private var wifiLease: android.net.wifi.WifiManager.MulticastLock? = null
    private fun wifiDiscovery(enabled: Boolean) {
        if (enabled && wifiLease == null) {
            wifiLease = runCatching {
                context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                    .createMulticastLock("FileDoctorC.discovery").apply { setReferenceCounted(false); acquire() }
            }.getOrNull()
        } else if (!enabled) {
            runCatching { wifiLease?.release() }
            wifiLease = null
        }
    }
    fun retryDiscovery() {
        usb.retry()
        schedule()
    }
    private var visible = 0
    private var device: LanDevice? = null
    private var networkWatched = false
    private class Listener(val receiver: LanReceiver, val fingerprint: String) {
        var advertisement: LanAdvertisement? = null
        var advertisedDevice: LanDevice? = null
    }

    private val listeners = linkedMapOf<LanSubnet, Listener>()
    private var pendingRoute: LanSubnet? = null
    private var receivingRoute: LanSubnet? = null
    private var stopReceiving: (() -> Unit)? = null
    private val scheduled = java.util.concurrent.atomic.AtomicBoolean()
    // A slow Wi-Fi listener or TLS setup must not delay AOA re-enumeration or link recovery.
    private var usbRefreshPending = false
    private val usbPoll = object : Runnable {
        override fun run() {
            usbRefreshPending = false
            val active = _sending.value?.active == true || _receiving.value?.active == true
            runCatching { usb.reconcile(device, visible > 0, active) }
            if ((visible > 0 || active) && !usbRefreshPending) main.postDelayed(this, usb.pollDelay)
        }
    }

    private fun scheduleUsb() {
        main.removeCallbacks(usbPoll)
        usbRefreshPending = main.postDelayed(usbPoll, 80L)
    }

    private val refreshPoll = Runnable { schedule() }
    private val refresh = Runnable { scheduled.set(false); scope.launch {
        desktopCable.reconcile(device, visible > 0 && storageAllowed(), _sending.value?.active == true || _receiving.value?.active == true)
        try { reconcile() } catch (e: CancellationException) { throw e } catch (_: Exception) {
            localResponder.update(emptyList())
        }
        main.removeCallbacks(refreshPoll)
        if (needsListener() || _sending.value?.active == true) main.postDelayed(refreshPoll, 1000)
    } }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = schedule()
        override fun onLost(network: Network) = schedule()
        override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) = schedule()
    }

    fun enter(hostDevice: LanDevice) {
        visible++
        update(hostDevice)
        watchNetwork()
    }

    fun leave() {
        visible = (visible - 1).coerceAtLeast(0)
        if (visible == 0) { localResponder.update(emptyList()); wifiDiscovery(false) }
        watchNetwork()
        scheduleUsb()
        schedule()
    }

    private fun needsListener() = visible > 0 || _receiving.value?.active == true

    private fun watchNetwork() {
        if (needsListener() && !networkWatched) {
            networkWatched = runCatching {
                connectivity.registerNetworkCallback(NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).apply {
                        if (Build.VERSION.SDK_INT >= 31) addTransportType(NetworkCapabilities.TRANSPORT_USB)
                    }.build(), networkCallback)
            }.isSuccess
        } else if (!needsListener() && networkWatched) {
            runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
            networkWatched = false
        }
    }

    fun update(hostDevice: LanDevice) {
        device = hostDevice
        scheduleUsb()
        schedule()
    }

    suspend fun ownFingerprint(): String = withContext(Dispatchers.IO) { LanTls.receiver().fingerprint }

    fun send(files: List<File>, peer: LanPeer, onRelease: (() -> Unit)?, onDelivered: (() -> Unit)?): Boolean =
        sendTask(peer.device, onRelease, onDelivered, channel = if (peer.route.link == LanLink.WIRED) "有线网络" else "Wi-Fi") {
            if (peer.route !in lanSubnets(context)) throw IOException("所选连接已断开，请重新选择设备")
            val client = LanSender(peer.endpoint, peer.fingerprint, peer.route, peer.supportsTree, device?.shape ?: LanShape.PHONE, peer.device.shape == LanShape.PC)
            Sender({ progress -> client.send(files, LanDevice.localModel, progress) }, client::cancel)
        }

    fun send(files: List<File>, peer: UsbPeer, onRelease: (() -> Unit)?, onDelivered: (() -> Unit)?): Boolean =
        sendTask(peer.device, onRelease, onDelivered, channel = "USB") {
            if (usb.status.value.peer !== peer && desktopPeer.value !== peer) throw IOException("USB 连接已断开，请重新选择设备")
            Sender({ progress -> peer.session.send(files, progress) }, { peer.session.cancelSend() })
        }

    private fun sendTask(
        peer: LanDevice,
        onRelease: (() -> Unit)?,
        onDelivered: (() -> Unit)?,
        channel: String,
        prepare: () -> Sender
    ): Boolean {
        if (_sending.value?.active == true) return false
        val title = "$channel 发送到 ${peer.model}"
        val task = LanTask(UUID.randomUUID().toString(), title, LanProgress("正在连接…"), peer = peer)
        _sending.value = task
        scope.launch {
            val result = try {
                val client = withContext(Dispatchers.IO) { prepare() }
                if (_sending.value?.cancelling == true) LanBatchResult(error = "发送已取消")
                else {
                    sender = client
                    withContext(Dispatchers.IO) {
                        client.send { updateProgress(_sending, task.id, it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LanBatchResult(error = if (_sending.value?.cancelling == true) "发送已取消" else e.message ?: "发送失败")
            } finally {
                sender = null
                release(onRelease)
            }
            finishSend(task.id, result, onDelivered)
            schedule()
        }
        return true
    }

    // Main thread. A cleanup callback also runs on failure, so it cannot acknowledge delivery.
    internal fun finishSend(id: String, result: LanBatchResult, onDelivered: (() -> Unit)?) {
        val task = _sending.value?.takeIf { it.id == id && it.active } ?: return
        _sending.value = task.finish(result)
        if (result.error == null) {
            clearSuccess(_sending, id)
            if (result.countsConfirmed && !task.cancelling) onDelivered?.invoke()
        }
    }

    fun release(cleanup: (() -> Unit)?) {
        if (cleanup == null) return
        scope.launch(Dispatchers.IO) { cleanup() }
    }

    fun cancel(id: String) {
        val flow = if (_sending.value?.id == id) _sending else _receiving
        val task = flow.value?.takeIf { it.id == id && it.active && !it.cancelling } ?: return
        val cancel = if (flow === _sending) sender?.cancel else stopReceiving
        if (cancel == null && flow === _receiving) return
        flow.value = task.copy(cancelling = true, progress = LanProgress("正在取消…"))
        if (cancel != null) scope.launch(Dispatchers.IO) { cancel() }
    }

    fun accept(offer: LanReceiver.Offer, folder: File): Boolean {
        if (_pending.value !== offer || offer.decision.isDone) return false
        val previous = _receiving.value
        _receiving.value = LanTask(offer.id, (if (offer.peer == "USB 有线") "USB " else "") + "接收自 ${offer.alias}", LanProgress("正在准备接收…"), peer = LanDevice(offer.alias, "", DeviceModels.shape(offer.alias, offer.shape)))
        receivingRoute = pendingRoute
        stopReceiving = offer.cancelReceive
        if (offer.decision.complete(folder)) return true
        stopReceiving = null
        receivingRoute = null
        _receiving.value = previous
        return false
    }

    private fun clearSuccess(flow: MutableStateFlow<LanTask?>, id: String) {
        scope.launch {
            kotlinx.coroutines.delay(3200)
            flow.update { it?.afterGracePeriod(id) }
        }
    }

    fun dismiss(id: String) {
        _sending.update { if (it?.id == id && !it.active) null else it }
        _receiving.update { if (it?.id == id && !it.active) null else it }
    }

    private fun updateProgress(flow: MutableStateFlow<LanTask?>, id: String, progress: LanProgress) {
        flow.update { if (it?.id == id && it.active && !it.cancelling) it.copy(progress = progress) else it }
    }

    private fun schedule() {
        if (scheduled.compareAndSet(false, true)) main.postDelayed(refresh, 180)
    }

    private fun storageAllowed(): Boolean = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private suspend fun reconcile() = mutex.withLock {
        val details = device
        val targets = if (needsListener() && storageAllowed() && details != null) lanSubnets(context) else emptyList()
        wifiDiscovery(visible > 0 && targets.any { it.link == LanLink.WIFI })
        val removed = listeners.keys.filter { it !in targets }
        val stopped = removed.mapNotNull { route ->
            if (pendingRoute == route) _pending.value?.decision?.complete(null)
            if (receivingRoute == route) {
                receivingRoute = null
                stopReceiving = null
                _receiving.update { if (it?.active == true) {
                    it.finish(LanBatchResult(error = "接收连接已断开或存储权限已关闭", countsConfirmed = false))
                } else it }
            }
            listeners.remove(route)?.also { it.advertisement?.close() }?.receiver
        }
        if (stopped.isNotEmpty()) withContext(Dispatchers.IO) { stopped.forEach(LanReceiver::close) }
        watchNetwork()
        if (visible == 0 || details == null || targets.isEmpty()) localResponder.update(emptyList())
        if (details == null || !needsListener()) return@withLock
        for (route in targets) {
            val listener = listeners[route] ?: startListener(route)?.also { listeners[route] = it } ?: continue
            if (visible == 0) {
                listener.advertisement?.close()
                listener.advertisement = null
            } else if (listener.advertisement == null || listener.advertisement?.needsRetry() == true || listener.advertisedDevice != details) {
                listener.advertisement?.close()
                listener.advertisement = runCatching {
                    LanAdvertisement(context.getSystemService(NsdManager::class.java), listener.receiver.endpoint,
                        route, details, listener.fingerprint)
                }.getOrNull()
                listener.advertisedDevice = details
            }
        }
        localResponder.update(if (visible == 0) emptyList() else listeners.map { (route, item) ->
            LocalOffer(route, item.receiver.endpoint.port, item.fingerprint, details)
        })
    }

    private fun postOffer(route: LanSubnet?, offer: LanReceiver.Offer) {
        scope.launch {
            if ((route != null && route !in listeners) || visible == 0 || !storageAllowed() || offer.decision.isDone ||
                _pending.value?.decision?.isDone == false || _receiving.value?.active == true) {
                offer.decision.complete(null)
                return@launch
            }
            pendingRoute = route
            _pending.value = offer
            offer.decision.whenComplete { _, _ -> scope.launch {
                if (_pending.value === offer) {
                    _pending.value = null
                    pendingRoute = null
                }
            } }
        }
    }

    private fun finishReceive(id: String, result: LanBatchResult) {
        scope.launch {
            if (result.files > 0 || result.folders > 0) EventBus.emit(AppEvent.LanFilesReceived)
            if (_receiving.value?.id == id) {
                receivingRoute = null
                stopReceiving = null
                _receiving.update { if (it?.id == id && it.active) it.finish(result) else it }
                if (result.error == null) clearSuccess(_receiving, id)
                watchNetwork()
                schedule()
            }
        }
    }

    private suspend fun startListener(route: LanSubnet): Listener? = withContext(Dispatchers.IO) {
        runCatching {
            val identity = LanTls.receiver()
            val receiver = LanReceiver(route, identity,
                onOffer = { postOffer(route, it) },
                onProgress = { id, progress -> updateProgress(_receiving, id, progress) },
                onResult = ::finishReceive
            )
            try {
                receiver.start(20_000)
                Listener(receiver, identity.fingerprint)
            } catch (e: Exception) {
                receiver.close()
                throw e
            }
        }.getOrNull()
    }
}
