package com.wirelessalien.zipxtract.lan

import android.net.LocalServerSocket
import android.net.LocalSocket
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A local abstract socket, reachable through an already authorised adb transport.
 * Only adbd (shell uid) can negotiate. No external TCP listener or storage access here. */
internal interface DesktopPipe : UsbPipe { fun ready() }

internal class DesktopCable(
    private val scope: CoroutineScope,
    private val offer: (LanReceiver.Offer) -> Unit,
    private val progress: (String, LanProgress) -> Unit,
    private val result: (String, LanBatchResult) -> Unit
) {
    private val current = MutableStateFlow<UsbPeer?>(null)
    val peer = current.asStateFlow()
    @Volatile private var local: LanDevice? = null
    @Volatile private var active: LocalSocket? = null
    private var worker: Job? = null

    fun reconcile(device: LanDevice?, foreground: Boolean, busy: Boolean) {
        local = device.takeIf { foreground }
        if (!foreground && !busy) {
            active?.let { socket -> scope.launch(Dispatchers.IO) { disconnect(socket) } }
        }
        if (!foreground || device == null || worker?.isActive == true) return
        worker = scope.launch(Dispatchers.IO) {
            runCatching {
                val server = LocalServerSocket("filedoctorc.usb.v1")
                try {
                    while (isActive) {
                        val socket = server.accept()
                        try {
                            if (socket.peerCredentials.uid != 2000) continue
                            active = socket
                            val self = local ?: continue
                            socket.soTimeout = 6000
                            val pipe = object : DesktopPipe {
                                override fun ready() { socket.soTimeout = 0 }
                                override val host = false
                                override val input = socket.inputStream
                                override val output = socket.outputStream
                                override fun close() = disconnect(socket)
                            }
                            val tx = UsbTransfer(pipe, { work -> scope.launch(Dispatchers.IO) { work() } },
                                offer, progress, result)
                            tx.listen(self) { remote ->
                                socket.soTimeout = 0
                                if (local == null) tx.close() else current.value = remote
                            }
                        } catch (_: Exception) {
                            // A lost USB link must not stop later connections.
                        } finally {
                            current.value = null
                            active = null
                            disconnect(socket)
                        }
                    }
                } finally { server.close() }
            }
        }
    }

    private fun disconnect(socket: LocalSocket) {
        runCatching { socket.shutdownInput() }
        runCatching { socket.shutdownOutput() }
        runCatching { socket.close() }
    }
}
