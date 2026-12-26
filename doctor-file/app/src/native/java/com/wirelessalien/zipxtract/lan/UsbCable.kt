package com.wirelessalien.zipxtract.lan

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Maps Android USB roles to a single direct, non-IP FileDoctorC link. */
internal class UsbCable(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onOffer: (LanReceiver.Offer) -> Unit,
    private val onProgress: (String, LanProgress) -> Unit,
    private val onResult: (String, LanBatchResult) -> Unit,
    private val refresh: () -> Unit
) {
    data class Status(val peer: UsbPeer? = null, val hint: String? = null)

    private val usb = context.getSystemService(UsbManager::class.java)
    private val permissionAction = context.packageName + ".USB_PERMISSION"
    private val _status = MutableStateFlow(Status())
    val status = _status.asStateFlow()
    private val grant = UsbGrant()
    private var grantKey: String? = null
    private var probe = AccessoryProbe()
    private var verifyPeer = false
    private var wakeSent = false
    private var closing = 0
    private var closingSince = 0L
    private var lastSeen = 0L
    private var switchingUntil = 0L

    val pollDelay: Long get() = when {
        _status.value.peer != null -> 1000L
        attachedKey != null || SystemClock.elapsedRealtime() < switchingUntil -> 350L
        else -> 1000L
    }

    fun retry() {
        val now = SystemClock.elapsedRealtime()
        if (_status.value.peer != null) {
            verifyPeer = true
        } else if ((opening || link != null) && now - startTime >= 3000) {
            reset(attachedKey)
        }
        grant.retry(now)
        probe.retry()
        retryAt = 0
        switchingUntil = now + 5000
        refresh()
    }
    private var link: UsbTransfer? = null
    private var attachedKey: String? = null
    private var startTime = 0L
    private var retryAt = 0L
    private var generation = 0
    private var opening = false

    init {
        if (usb != null) ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val removed = when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> IntentCompat.getParcelableExtra(
                        intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)?.let(::hostKey)
                    UsbManager.ACTION_USB_ACCESSORY_DETACHED -> IntentCompat.getParcelableExtra(
                        intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
                        ?.takeIf(::ourAccessory)?.let { ACCESSORY_KEY }
                    else -> null
                }
                if (removed != null) {
                    if (removed == grantKey) { grant.clear(); grantKey = null }
                    if (removed == attachedKey) reset()
                }
                if (intent.action == permissionAction) grant.result(intent.getIntExtra("request", -1))
                refresh()
            }
        }, IntentFilter(permissionAction).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbManager.ACTION_USB_ACCESSORY_ATTACHED)
            addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun reconcile(device: LanDevice?, visible: Boolean, active: Boolean) {
        if (usb == null) return
        if (device == null || (!visible && !active)) {
            reset()
            return
        }
        val now = SystemClock.elapsedRealtime()
        val devices = usb.deviceList.values
        // Do not replace a connected cable if another device appears on the same hub.
        val existing = devices.firstOrNull { hostKey(it) == attachedKey && isAccessoryMode(it) }
        val accessory = if (existing == null) usb.accessoryList.orEmpty().firstOrNull(::ourAccessory) else null
        val host = existing ?: devices.firstOrNull(::isAccessoryMode) ?: devices.firstOrNull(::isAndroidUsbCandidate)
        val key = if (accessory != null) ACCESSORY_KEY else host?.let(::hostKey)
        // Some OS enumerations briefly report an empty list. A real detach clears
        // the matching generation immediately via the receiver above.
        if (key == null && link != null && now - lastSeen < 1500L) return
        if (key != null) lastSeen = now
        if (key != grantKey) { grant.clear(); grantKey = key }
        if (key != attachedKey) reset(key)
        if (key == null) {
            _status.value = if (now < switchingUntil) Status(hint = "请解锁两台设备，在 USB 设置里选择文件传输，并确认配件授权")
                else Status()
            return
        }
        val current = link
        if (opening || current != null) {
            val elapsed = now - startTime
            if (_status.value.peer != null && current != null) {
                val force = verifyPeer
                verifyPeer = false
                if (!current.checkIdle(device, force)) failed()
            } else if (elapsed > 8500L) {
                failed()
            } else if (!wakeSent && current != null && accessory != null && elapsed >= 2500L) {
                wakeSent = true
                current.wakeHost(device)
            }
            return
        }
        if (!visible || now < retryAt || (closing > 0 && now - closingSince < 1800L)) return
        val permitted = if (accessory != null) usb.hasPermission(accessory) else usb.hasPermission(checkNotNull(host))
        if (!permitted) {
            request(now) { intent ->
                if (accessory != null) usb.requestPermission(accessory, intent)
                else usb.requestPermission(checkNotNull(host), intent)
            }
            return
        }
        grant.clear()
        if (accessory != null) {
            open(device) { accessoryPipe(accessory) }
        } else if (host != null) {
            if (isAccessoryMode(host)) {
                open(device) { hostPipe(host) }
            } else if (probe.begin(now)) {
                switchingUntil = now + 8000L
                val round = generation
                _status.value = Status(hint = "正在协商 USB 直连，请在另一台设备确认配件授权")
                scope.launch(Dispatchers.IO) {
                    val supported = runCatching { startAccessoryMode(host) }.getOrDefault(false)
                    scope.launch(Dispatchers.Main.immediate) {
                        if (round == generation) {
                            probe.finish(SystemClock.elapsedRealtime(), supported)
                            _status.value = Status(hint = when {
                                supported -> "等待对端切换 USB 配件模式并授权"
                                probe.delayed -> "请解锁对端并选择 USB 文件传输，稍后自动重试或点重新搜索"
                                else -> "正在重试 USB 直连，请保持两端应用打开"
                            })
                            refresh()
                        }
                    }
                }
            }
        }
    }

    private fun request(now: Long, ask: (PendingIntent) -> Unit) {
        if (grant.denied) {
            _status.value = Status(hint = "尚未授权 USB，点重新搜索可再次申请")
            return
        }
        val id = grant.request(now) ?: return
        _status.value = Status(hint = "请完成系统 USB 授权，并保持两端 FileDoctorC 打开")
        runCatching {
            val callback = Intent(permissionAction).setPackage(context.packageName).putExtra("request", id)
            ask(PendingIntent.getBroadcast(context, id, callback,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE))
        }.onFailure {
            grant.failed(now)
            _status.value = Status(hint = "暂时无法打开 USB 授权，稍后自动重试")
        }
    }

    private fun open(local: LanDevice, makePipe: () -> UsbPipe?) {
        val round = ++generation
        opening = true
        wakeSent = false
        startTime = SystemClock.elapsedRealtime()
        _status.value = Status(hint = "正在连接 USB 对端…")
        scope.launch(Dispatchers.IO) {
            val pipe = runCatching(makePipe).getOrNull()
            scope.launch(Dispatchers.Main.immediate) opening@ {
                if (round != generation || pipe == null) {
                    if (pipe != null) scope.launch(Dispatchers.IO) { pipe.close() }
                    if (round == generation) failed()
                    return@opening
                }
                opening = false
                val session = UsbTransfer(pipe, { action -> scope.launch(Dispatchers.IO) { action() } },
                    onOffer, onProgress, onResult)
                link = session
                scope.launch(Dispatchers.IO) {
                    try {
                        session.listen(local) { peer ->
                            scope.launch(Dispatchers.Main.immediate) {
                                if (round == generation) _status.value = Status(peer)
                            }
                        }
                    } catch (_: Exception) {
                        session.close()
                    } finally {
                        scope.launch(Dispatchers.Main.immediate) {
                            if (round == generation) failed()
                        }
                    }
                }
            }
        }
    }

    private fun failed() {
        reset(attachedKey)
        retryAt = SystemClock.elapsedRealtime() + 450L
        _status.value = Status(hint = "等待另一台设备开启 FileDoctorC 并完成 USB 授权")
        refresh()
    }

    private fun reset(key: String? = null) {
        if (attachedKey == key && link == null && !opening) return
        val previous = link
        generation++
        attachedKey = key
        probe = AccessoryProbe()
        link = null
        opening = false
        retryAt = 0
        _status.value = Status()
        verifyPeer = false
        if (previous != null) {
            closing++
            closingSince = SystemClock.elapsedRealtime()
            scope.launch(Dispatchers.IO) {
                try { previous.close() } finally {
                    scope.launch(Dispatchers.Main.immediate) { closing--; refresh() }
                }
            }
        }
    }

    private fun startAccessoryMode(device: UsbDevice): Boolean {
        val connection = usb.openDevice(device) ?: return false
        try {
            val protocol = ByteArray(2)
            val vendorIn = UsbConstants.USB_TYPE_VENDOR or UsbConstants.USB_DIR_IN
            val vendorOut = UsbConstants.USB_TYPE_VENDOR or UsbConstants.USB_DIR_OUT
            if (connection.controlTransfer(vendorIn, 51, 0, 0, protocol, 2, 1800) != 2) return false
            val version = (protocol[0].toInt() and 0xff) or ((protocol[1].toInt() and 0xff) shl 8)
            if (version !in 1..2) return false
            listOf(MANUFACTURER, MODEL, "FileDoctorC USB Transfer", "1").forEachIndexed { index, value ->
                val bytes = (value + '\u0000').toByteArray(Charsets.UTF_8)
                if (connection.controlTransfer(vendorOut, 52, 0, index, bytes, bytes.size, 1800) != bytes.size) {
                    return false
                }
            }
            return connection.controlTransfer(vendorOut, 53, 0, 0, null, 0, 1800) == 0
        } finally {
            connection.close()
        }
    }

    private fun hostPipe(device: UsbDevice): UsbPipe? {
        val iface = (0 until device.interfaceCount).map(device::getInterface).firstOrNull {
            !(it.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC && it.interfaceSubclass == 0x42 &&
                it.interfaceProtocol == 1) && (0 until it.endpointCount).map(it::getEndpoint)
                    .filter { ep -> ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
                    .map { ep -> ep.direction }.toSet().containsAll(listOf(UsbConstants.USB_DIR_IN, UsbConstants.USB_DIR_OUT))
        } ?: return null
        val endpoints = (0 until iface.endpointCount).map(iface::getEndpoint)
            .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        val receive = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: return null
        val send = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: return null
        val connection = usb.openDevice(device) ?: return null
        try {
            if (connection.claimInterface(iface, false)) return HostPipe(connection, receive, send)
        } catch (failure: Exception) {
            connection.close()
            throw failure
        }
        connection.close()
        return null
    }

    private fun accessoryPipe(accessory: UsbAccessory): UsbPipe? =
        usb.openAccessory(accessory)?.let(::AccessoryPipe)

    private fun hostKey(device: UsbDevice) = "host:${device.deviceName}:${device.vendorId}:${device.productId}"

    private fun ourAccessory(accessory: UsbAccessory) =
        accessory.manufacturer == MANUFACTURER && accessory.model == MODEL

    private fun isAccessoryMode(device: UsbDevice) =
        device.vendorId == 0x18d1 && device.productId in setOf(0x2d00, 0x2d01, 0x2d04, 0x2d05)

    private fun isAndroidUsbCandidate(device: UsbDevice) = (0 until device.interfaceCount).any { index ->
        val iface = device.getInterface(index)
        val mtp = iface.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE &&
            iface.interfaceSubclass == 1 && iface.interfaceProtocol == 1 &&
            iface.name?.contains("PTP", ignoreCase = true) != true
        val adb = iface.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
            iface.interfaceSubclass == 0x42 && iface.interfaceProtocol == 1
        val namedMtp = iface.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
            iface.name?.trim()?.equals("MTP", ignoreCase = true) == true
        mtp || adb || namedMtp
    }

    private companion object {
        const val MANUFACTURER = "DoctorC"
        const val MODEL = "FileDoctorC"
        const val ACCESSORY_KEY = "accessory:$MANUFACTURER:$MODEL"
    }
}
