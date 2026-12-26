package com.wirelessalien.zipxtract.lan

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbRequest
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** A single waiter owns the entire IN request queue. Read buffers live until
 * consumption. A synchronous bulk OUT never takes an IN completion. */
private class AndroidInPort(
    private val connection: UsbDeviceConnection,
    private val endpoint: UsbEndpoint
) : UsbInPort {
    private val requests = mutableMapOf<Int, UsbRequest>()
    override fun submit(slot: Int, bytes: ByteBuffer): Boolean {
        // Retain the existing 256 KiB direct-read eligibility check.
        if (Build.VERSION.SDK_INT < 28) return false
        val request = requests[slot] ?: UsbRequest().also {
            if (!it.initialize(connection, endpoint)) {
                it.close()
                return false
            }
            it.clientData = slot
            requests[slot] = it
        }
        return request.queue(bytes)
    }
    override fun await(timeoutMs: Long): Int {
        if (Build.VERSION.SDK_INT < 28) throw IOException("USB 请求未排队")
        val request = connection.requestWait(timeoutMs)
            ?: throw IOException("USB 连接已断开")
        return request.clientData as? Int ?: throw IOException("无法识别 USB 读取请求")
    }
    override fun synchronousRead(bytes: ByteArray, timeoutMs: Int): Int {
        val start = System.nanoTime()
        val n = connection.bulkTransfer(endpoint, bytes, bytes.size, timeoutMs)
        if (n < 0 && System.nanoTime() - start < timeoutMs * 800_000L)
            throw IOException("USB 连接已断开")
        return n
    }
    override fun close() {
        requests.values.forEach { runCatching { it.cancel() } }
        connection.close()
        requests.values.forEach { runCatching { it.close() } }
    }
}

internal class HostPipe(
    private val connection: UsbDeviceConnection,
    receive: UsbEndpoint,
    private val send: UsbEndpoint
) : UsbPipe {
    private val closed = AtomicBoolean()
    override val host = true
    override val input = HostInput(AndroidInPort(connection, receive))
    override val output = object : OutputStream() {
        override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            var sent = 0
            while (sent < length) {
                if (closed.get()) throw IOException("USB 连接已断开")
                val amount = usbWriteSize(length - sent, send.maxPacketSize)
                val count = connection.bulkTransfer(send, buffer, offset + sent, amount, 8000)
                if (count <= 0 || count > amount) throw IOException("USB 写入超时或已断开")
                sent += count
            }
        }
    }
    override fun close() {
        if (closed.compareAndSet(false, true)) input.close()
    }
}

internal class AccessoryPipe(descriptor: ParcelFileDescriptor) : UsbPipe {
    override val host = false
    // The ParcelFileDescriptor owns both directions. Closing it signals a blocked
    // Android read/write, while closing a non-owning FileInputStream alone cannot.
    override val output = FileOutputStream(descriptor.fileDescriptor)
    override val input = AccessoryInput(FileInputStream(descriptor.fileDescriptor), descriptor::close)
    override fun close() = input.close()
}
