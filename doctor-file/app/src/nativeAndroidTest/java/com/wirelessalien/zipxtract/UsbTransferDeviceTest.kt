package com.wirelessalien.zipxtract

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wirelessalien.zipxtract.lan.AccessoryInput
import com.wirelessalien.zipxtract.lan.LanDevice
import com.wirelessalien.zipxtract.lan.LanPreview
import com.wirelessalien.zipxtract.lan.LanReceiver
import com.wirelessalien.zipxtract.lan.LanTreeOffer
import com.wirelessalien.zipxtract.lan.LanShape
import com.wirelessalien.zipxtract.lan.UsbPeer
import com.wirelessalien.zipxtract.lan.UsbPipe
import com.wirelessalien.zipxtract.lan.UsbTransfer
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class UsbTransferDeviceTest {
    @Test fun bothUsbRolesSendFilesAndEmptyDirectoriesOnTheSameLink() {
        linked { root, host, accessory, hostFolder, accessoryFolder, _, _ ->
            val source = File(root, "example.bin").apply { writeBytes(ByteArray(664_000) { (it % 251).toByte() }) }
            val empty = File(root, "empty").apply { check(mkdir()) }
            val forward = host.send(listOf(source, empty)) {}
            assertNull(forward.error)
            assertEquals(1L, forward.files)
            assertEquals(1L, forward.folders)
            assertTrue(File(accessoryFolder, empty.name).isDirectory)
            assertTrue(source.readBytes().contentEquals(File(accessoryFolder, source.name).readBytes()))

            val backward = accessory.send(listOf(File(accessoryFolder, source.name))) {}
            assertNull(backward.error)
            assertEquals(1L, backward.files)
            assertTrue(source.readBytes().contentEquals(File(hostFolder, source.name).readBytes()))
        }
    }

    @Test fun smallFileFramesAllowImmediateReplyOnTheSameLink() {
        linked { root, host, accessory, hostFolder, accessoryFolder, _, _ ->
            val files = List(51) { index ->
                File(root, "piece-$index").apply {
                    writeBytes(ByteArray(index * 89) { (it + index).toByte() })
                    check(setLastModified(1525034112345L + index))
                }
            }
            val forward = host.send(files) {}
            assertNull(forward.error)
            assertEquals(files.size.toLong(), forward.files)
            val copies = files.map { File(accessoryFolder, it.name) }
            val reply = accessory.send(copies) {}
            assertNull(reply.error)
            assertEquals(files.size.toLong(), reply.files)
            for (file in files) {
                val returned = File(hostFolder, file.name)
                assertEquals(file.lastModified(), returned.lastModified())
                assertTrue(file.readBytes().contentEquals(returned.readBytes()))
            }
        }
    }

    @Test fun cancellingAnUnapprovedUsbOfferAllowsAnotherTransfer() {
        linked { root, host, accessory, _, accessoryFolder, automaticallyAccept, pending ->
            val file = File(root, "example.txt").apply { writeText("USB fixture") }
            automaticallyAccept.set(false)
            val waiting = Executors.newSingleThreadExecutor()
            try {
                val transfer = waiting.submit<com.wirelessalien.zipxtract.lan.LanBatchResult> { host.send(listOf(file)) {} }
                val offer = awaitOffer(pending)
                assertTrue(host.checkIdle(HOST, true))
                assertTrue(accessory.checkIdle(ACCESSORY, true))
                assertFalse(File(accessoryFolder, file.name).exists())
                host.cancelSend()
                assertEquals("发送已取消", transfer.get(5, TimeUnit.SECONDS).error)
                assertNull(offer.decision.get(5, TimeUnit.SECONDS))
                automaticallyAccept.set(true)
                val next = host.send(listOf(file)) {}
                assertNull(next.error)
                assertEquals(file.readText(), File(accessoryFolder, file.name).readText())
            } finally {
                waiting.shutdownNow()
            }
        }
    }

    @Test fun receiverCanCancelPayloadAndSendAgainOnTheSameCable() {
        val dataInFlight = CountDownLatch(1)
        val continueWriting = CountDownLatch(1)
        val holdOnce = AtomicBoolean(true)
        linked(onHostChunk = {
            if (holdOnce.compareAndSet(true, false)) {
                dataInFlight.countDown()
                check(continueWriting.await(5, TimeUnit.SECONDS))
            }
        }) { root, host, accessory, _, accessoryFolder, auto, pending ->
            val file = File(root, "payload.bin").apply {
                outputStream().use { sink -> repeat(32) { sink.write(ByteArray(256 * 1024)) } }
            }
            auto.set(false)
            val worker = Executors.newSingleThreadExecutor()
            try {
                val sending = worker.submit<com.wirelessalien.zipxtract.lan.LanBatchResult> { host.send(listOf(file)) {} }
                val offer = awaitOffer(pending)
                assertTrue(offer.decision.complete(accessoryFolder))
                assertTrue(dataInFlight.await(5, TimeUnit.SECONDS))
                assertTrue(host.checkIdle(HOST, true))
                assertTrue(accessory.checkIdle(ACCESSORY, true))
                offer.cancelReceive()
                continueWriting.countDown()
                assertEquals("接收端已取消", sending.get(8, TimeUnit.SECONDS).error)
                assertTrue(accessoryFolder.listFiles().orEmpty().isEmpty())
                auto.set(true)
                assertNull(host.send(listOf(file)) {}.error)
                assertEquals(file.length(), File(accessoryFolder, file.name).length())
            } finally {
                continueWriting.countDown()
                worker.shutdownNow()
            }
        }
    }

    @Test fun restartedAccessoryCompletesIdleRefreshOnTheExistingLink() {
        scripted(true) { session, read, write, ready ->
            val initial = read().getString("probe")
            write(hello().put("session", "accessoryA").put("reply", initial))
            assertNotNull(ready.poll(3, TimeUnit.SECONDS))
            assertTrue(session.checkIdle(HOST, true))
            val refresh = read().getString("probe")
            write(hello().put("session", "accessoryB").put("reply", initial))
            write(hello().put("session", "accessoryB").put("reply", refresh))
            assertNotNull(ready.poll(3, TimeUnit.SECONDS))
            write(hello().put("session", "accessoryB").put("probe", "second"))
            assertEquals("second", read().getString("reply"))
            assertNull(ready.poll(100, TimeUnit.MILLISECONDS))
        }
    }

    @Test fun restartedHostRenegotiatesWithoutReopeningAccessory() {
        scripted(false) { session, read, write, ready ->
            for (host in listOf("hostA", "hostB")) {
                write(hello().put("session", host).put("probe", host))
                assertEquals(host, read().getString("reply"))
                assertNotNull(ready.poll(3, TimeUnit.SECONDS))
            }
            assertTrue(session.checkIdle(ACCESSORY, true))
            val challenge = read().getString("probe")
            write(hello().put("session", "hostB").put("reply", challenge))
            write(hello().put("session", "hostB").put("probe", "final"))
            assertEquals("final", read().getString("reply"))
            assertNull(ready.poll(100, TimeUnit.MILLISECONDS))
        }
    }

    @Test fun restartWhileAwaitingApprovalFailsOldOfferWithoutReplayingIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("usb-restart", ".txt", checkNotNull(context.getExternalFilesDir(null)))
        val worker = Executors.newSingleThreadExecutor()
        try {
            source.writeText("USB restart fixture")
            scripted(true) { session, read, write, ready ->
                write(hello().put("session", "first").put("reply", read().getString("probe")))
                assertNotNull(ready.poll(3, TimeUnit.SECONDS))
                val sending = worker.submit<com.wirelessalien.zipxtract.lan.LanBatchResult> {
                    session.send(listOf(source)) {}
                }
                assertEquals("offer", read().getString("type"))
                write(hello().put("session", "next").put("probe", "reopened"))
                assertNotNull(sending.get(3, TimeUnit.SECONDS).error)
                assertFalse(session.checkIdle(HOST, true))
                assertNull(ready.poll(100, TimeUnit.MILLISECONDS))
                assertEquals("USB restart fixture", source.readText())
            }
        } finally {
            worker.shutdownNow()
            source.delete()
        }
    }

    @Test fun missingDataTimesOutOnlyAfterUserAccepts() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = checkNotNull(context.getExternalFilesDir(null))
        val pending = AtomicReference<LanReceiver.Offer?>()
        scripted(false, pending::set) { session, read, write, ready ->
            write(hello().put("session", "host").put("probe", "first"))
            assertEquals("first", read().getString("reply"))
            assertNotNull(ready.poll(3, TimeUnit.SECONDS))
            val tree = LanTreeOffer(1, 0, 1, 0, 64, listOf(LanPreview("empty.txt", 0)))
            write(JSONObject().put("type", "offer").put("id", "waiting").put("tree", tree.json()))
            val offer = awaitOffer(pending)
            assertTrue(session.checkIdle(ACCESSORY, true, Long.MAX_VALUE))
            assertTrue(offer.decision.complete(folder))
            assertTrue(read().getBoolean("accepted"))
            assertTrue(session.checkIdle(ACCESSORY, true))
            assertFalse(session.checkIdle(ACCESSORY, false, Long.MAX_VALUE))
        }
    }

    @Test fun failedFirstOfferRetiresTheConnectionEvenOnLegacyPeers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("first-offer", ".txt", checkNotNull(context.getExternalFilesDir(null)))
        val failed = AtomicBoolean()
        try {
            source.writeText("original")
            scripted(true, failWrites = failed) { session, read, write, ready ->
                read()
                write(hello())
                assertNotNull(ready.poll(3, TimeUnit.SECONDS))
                failed.set(true)
                assertNotNull(session.send(listOf(source)) {}.error)
                assertFalse(session.checkIdle(HOST, false))
                assertEquals("original", source.readText())
            }
        } finally { source.delete() }
    }

    @Test fun legacyUsbHandshakeDoesNotEnableUnnegotiatedHeartbeats() {
        scripted(true) { session, read, write, ready ->
            read()
            write(hello())
            assertNotNull(ready.poll(3, TimeUnit.SECONDS))
            assertTrue(session.checkIdle(HOST, false))
            assertFalse(session.checkIdle(HOST, true))
        }
    }

    private fun hello() = JSONObject().put("type", "FileDoctorC.USB.1").put("model", "Same phone")

    private fun scripted(
        host: Boolean,
        onOffer: (LanReceiver.Offer) -> Unit = { it.decision.complete(null) },
        failWrites: AtomicBoolean = AtomicBoolean(),
        exercise: (UsbTransfer, () -> JSONObject, (JSONObject) -> Unit, LinkedBlockingQueue<UsbPeer>) -> Unit
    ) {
        val tasks = Executors.newCachedThreadPool()
        val ready = LinkedBlockingQueue<UsbPeer>()
        val loopback = InetAddress.getLoopbackAddress()
        try {
            ServerSocket(0, 1, loopback).use { server ->
                Socket(loopback, server.localPort).use { socket ->
                    server.accept().use { remote ->
                        remote.soTimeout = 3000
                        val pipe = object : UsbPipe {
                            override val host = host
                            override val input = socket.getInputStream()
                            override val output = object : FilterOutputStream(socket.getOutputStream()) {
                                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                                    if (failWrites.get()) throw java.io.IOException("USB test disconnected")
                                    out.write(bytes, offset, length)
                                }
                            }
                            override fun close() = socket.close()
                        }
                        val source = DataInputStream(remote.getInputStream())
                        val target = DataOutputStream(remote.getOutputStream())
                        fun read(): JSONObject {
                            val size = source.readInt()
                            require(size in 1..4096)
                            return JSONObject(ByteArray(size).also(source::readFully).toString(Charsets.UTF_8))
                        }
                        fun write(frame: JSONObject) {
                            val data = frame.toString().toByteArray()
                            target.writeInt(data.size)
                            target.write(data)
                            target.flush()
                        }
                        UsbTransfer(pipe, { action -> tasks.execute { action() } }, onOffer,
                            { _, _ -> }, { _, _ -> }).use { session ->
                            tasks.execute {
                                runCatching { session.listen(if (host) HOST else ACCESSORY) { ready.offer(it) } }
                            }
                            exercise(session, ::read, ::write, ready)
                        }
                    }
                }
            }
        } finally {
            tasks.shutdownNow()
            tasks.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    private fun awaitOffer(pending: AtomicReference<LanReceiver.Offer?>): LanReceiver.Offer {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            pending.get()?.let { return it }
            Thread.sleep(15)
        }
        throw AssertionError("USB offer missing")
    }

    private fun linked(
        onHostChunk: () -> Unit = {},
        exercise: (File, UsbTransfer, UsbTransfer, File, File, AtomicBoolean, AtomicReference<LanReceiver.Offer?>) -> Unit
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(checkNotNull(context.getExternalFilesDir(null)), "usb-device-test-${System.nanoTime()}")
            .apply { check(mkdir()) }
        val hostFolder = File(root, "host").apply { check(mkdir()) }
        val accessoryFolder = File(root, "accessory").apply { check(mkdir()) }
        val tasks = Executors.newCachedThreadPool()
        val ready = CountDownLatch(2)
        val accept = AtomicBoolean(true)
        val pending = AtomicReference<LanReceiver.Offer?>()
        val loopback = InetAddress.getLoopbackAddress()
        try {
            ServerSocket(0, 1, loopback).use { server ->
                Socket(loopback, server.localPort).use { a ->
                    server.accept().use { b ->
                        fun session(socket: Socket, host: Boolean, folder: File): UsbTransfer {
                            val pipe = object : UsbPipe {
                                override val host = host
                                // Use the real bounded reader and pipelined writer in both directions.
                                override val input = AccessoryInput(socket.getInputStream(), socket::close)
                                override val output = object : FilterOutputStream(socket.getOutputStream()) {
                                    override fun write(bytes: ByteArray, offset: Int, count: Int) {
                                        out.write(bytes, offset, count)
                                        if (host && count >= 256 * 1024) onHostChunk()
                                    }
                                }
                                override fun close() = input.close()
                            }
                            return UsbTransfer(pipe, { action -> tasks.execute { action() } }, {
                                if (accept.get()) it.decision.complete(folder) else pending.set(it)
                            }, { _, _ -> }, { _, _ -> })
                        }
                        session(a, true, hostFolder).use { host ->
                            session(b, false, accessoryFolder).use { accessory ->
                                tasks.execute { runCatching { host.listen(HOST) { ready.countDown() } } }
                                tasks.execute { runCatching { accessory.listen(ACCESSORY) { ready.countDown() } } }
                                assertTrue("Both USB roles completed handshake", ready.await(5, TimeUnit.SECONDS))
                                exercise(root, host, accessory, hostFolder, accessoryFolder, accept, pending)
                            }
                        }
                    }
                }
            }
        } finally {
            tasks.shutdownNow()
            tasks.awaitTermination(5, TimeUnit.SECONDS)
            root.deleteRecursively()
        }
    }

    private companion object {
        val HOST = LanDevice("Test Host", "", LanShape.PHONE)
        val ACCESSORY = LanDevice("Test Accessory", "", LanShape.PHONE)
    }
}
