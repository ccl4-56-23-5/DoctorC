package com.wirelessalien.zipxtract

import com.wirelessalien.zipxtract.lan.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class UsbBufferTest {
    private class Port(val depth: Int, vararg val order: Int) : UsbInPort {
        val owned = mutableMapOf<Int, ByteBuffer>()
        var queued = 0
        var waited = 0
        var maxDepth = 0
        var released = 0
        override fun submit(slot: Int, bytes: ByteBuffer): Boolean {
            assertTrue(bytes.isDirect)
            assertEquals(USB_WINDOW, bytes.remaining())
            if (owned.size >= depth) return false
            assertNull(owned.put(slot, bytes))
            maxDepth = maxOf(maxDepth, owned.size)
            if (queued++ != 1) bytes.put(byteArrayOf(queued.toByte(), 0, -1))
            return true
        }
        override fun await(timeoutMs: Long): Int {
            if (waited >= order.size) throw TimeoutException()
            return order[waited++].also { assertNotNull(owned.remove(it)) }
        }
        override fun synchronousRead(bytes: ByteArray, timeoutMs: Int): Int {
            assertTrue(owned.isEmpty())
            assertEquals(USB_BLOCK, bytes.size)
            bytes[0] = (++queued).toByte()
            return 1
        }
        override fun close() { released++ }
    }

    @Test fun directReceiveRetainsWireOrderAcrossShortReadsZeroPacketsAndRingWrap() {
        val port = Port(3, 2, 0, 1, 1, 0)
        val input = HostInput(port)
        DataInputStream(input).use { data ->
            assertEquals(1, data.read())
            assertEquals(3, port.maxDepth)
            val bytes = ByteArray(11)
            data.readFully(bytes)
            assertArrayEquals(byteArrayOf(0, -1, 3, 0, -1, 4, 0, -1, 5, 0, -1), bytes)
        }
        input.close()
        assertEquals(-1, input.read())
        assertEquals(1, port.released)
    }

    @Test fun smallerControllerQueueDrainsInOrderOrFallsBackWithoutMixingReads() {
        HostInput(Port(1, 0, 1, 2)).use {
            assertEquals(1, it.read())
            assertEquals(0, it.read())
            assertEquals(255, it.read())
            assertEquals(3, it.read())
        }
        HostInput(Port(0)).use {
            assertEquals(1, it.read())
            assertEquals(2, it.read())
        }
    }

    @Test fun receiveStallCannotKeepPayloadAlive() {
        HostInput(Port(3), 20).use {
            it.inPayload = true
            assertThrows(IOException::class.java) { it.read() }
        }
        val stop = CountDownLatch(1)
        val stream = object : InputStream() {
            override fun read(): Int { stop.await(3, TimeUnit.SECONDS); return -1 }
        }
        AccessoryInput(stream, { stop.countDown() }, 25).use {
            it.inPayload = true
            assertThrows(IOException::class.java) { it.read() }
        }
        assertEquals(0L, stop.count)
    }

    @Test(timeout = 5000) fun accessoryPreservesShortFinalFrameAndRepeatedEof() {
        val bytes = ByteArray(2 * 1024 * 1024 + 1) { (it % 239).toByte() }
        var released = 0
        val reader = AccessoryInput(ByteArrayInputStream(bytes), { released++ })
        reader.use {
            assertArrayEquals(bytes, it.readBytes())
            assertEquals(-1, it.read())
        }
        reader.close()
        assertEquals(1, released)
    }

    @Test fun alignedHostTailsCannotLeaveTheAccessoryWaitingForAnotherPacket() {
        for (packet in listOf(64, 512, 1024)) {
            for (total in listOf(1, packet, USB_BLOCK, USB_BLOCK + packet, USB_WINDOW - 1,
                    USB_WINDOW, USB_WINDOW + packet, 3 * USB_WINDOW + 1)) {
                var remaining = total
                while (remaining > 0) {
                    val n = usbWriteSize(remaining, packet)
                    assertTrue(n in 1..minOf(USB_WINDOW, remaining))
                    assertTrue(n % USB_BLOCK == 0 || n % packet != 0)
                    remaining -= n
                }
            }
        }
    }

    @Test(timeout = 5000) fun writerOverlapsWorkButFlushWaitsForTheFinalSlabAndAbortMarker() {
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val sink = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, off: Int, len: Int) {
                if (len == USB_WINDOW) {
                    started.countDown()
                    check(resume.await(3, TimeUnit.SECONDS))
                }
                super.write(bytes, off, len)
            }
        }
        val out = UsbOutputBuffer(sink, true)
        val src = ByteArray(5 * USB_WINDOW + 37) { (it % 251).toByte() }
        try {
            out.write(42)
            out.flush()
            assertEquals(1, sink.size())
            out.write(src, 0, 2 * USB_WINDOW + 2)
            assertTrue(started.await(1, TimeUnit.SECONDS))
            resume.countDown()
            out.write(src, 2 * USB_WINDOW + 2, src.size - 2 * USB_WINDOW - 2)
            out.write(-1)
            out.flush()
            assertArrayEquals(byteArrayOf(42) + src + byteArrayOf(-1), sink.toByteArray())
        } finally { resume.countDown(); out.shutdown() }
    }

    @Test fun failureIsTerminalAndNeverReplaysBytesOnFlush() {
        for (pipeline in listOf(true, false)) {
            var writes = 0
            val out = UsbOutputBuffer(object : ByteArrayOutputStream() {
                override fun write(bytes: ByteArray, off: Int, len: Int) {
                    writes++
                    throw IOException("detached")
                }
            }, pipeline)
            try {
                out.write(123)
                assertThrows(PipeWriteFailed::class.java) { out.flush() }
                assertThrows(PipeWriteFailed::class.java) { out.flush() }
                assertEquals(1, writes)
            } finally { out.shutdown() }
        }
    }
}
