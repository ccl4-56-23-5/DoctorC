package com.wirelessalien.zipxtract.lan

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

internal const val USB_BLOCK = 16 * 1024
internal const val USB_WINDOW = 256 * 1024
private const val STALL_MS = 15_000L

/** Never end an aligned, partial gadget read without a short packet. */
internal fun usbWriteSize(remaining: Int, packet: Int): Int {
    val length = minOf(USB_WINDOW, remaining)
    return if (packet > 1 && length % USB_BLOCK != 0 && length % packet == 0) length - 1 else length
}

/** Blocks stay owned by the reader until fully consumed, including across control/payload boundaries. */
internal abstract class UsbBlockInput : InputStream() {
    protected val closed = AtomicBoolean()
    private var block = ByteBuffer.allocate(0)
    private var ended = false
    @Volatile var inPayload = false
    protected abstract fun nextBlock(): ByteBuffer?

    private fun availableBlock(): Boolean {
        if (closed.get() || ended) return false
        while (!block.hasRemaining()) block = nextBlock() ?: run { ended = true; return false }
        return true
    }
    override fun read(): Int = if (availableBlock()) block.get().toInt() and 255 else -1
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!availableBlock()) return -1
        val count = minOf(length, block.remaining())
        block.get(bytes, offset, count)
        return count
    }
}

/** Platform driver. Only the IN endpoint uses requestWait. OUT has its own blocking writer. */
internal interface UsbInPort : AutoCloseable {
    fun submit(slot: Int, bytes: ByteBuffer): Boolean
    fun await(timeoutMs: Long): Int
    fun synchronousRead(bytes: ByteArray, timeoutMs: Int): Int
}

internal class HostInput(private val port: UsbInPort, private val stallMs: Long = STALL_MS) : UsbBlockInput() {
    private val buffers = Array(3) { ByteBuffer.allocateDirect(USB_WINDOW) }
    private val completed = BooleanArray(buffers.size)
    private var head = 0
    private var pending = 0
    private var depth = buffers.size
    private var fallback: ByteBuffer? = null
    private val io = Any()

    override fun nextBlock(): ByteBuffer? {
        val started = System.nanoTime()
        while (!closed.get()) {
            if (inPayload && System.nanoTime() - started >= TimeUnit.MILLISECONDS.toNanos(stallMs))
                throw IOException("USB 接收超时，请重新搜索")
            synchronized(io) {
                if (closed.get()) return null
                while (pending < depth) {
                    val i = (head + pending) % buffers.size
                    val bytes = buffers[i]
                    bytes.clear()
                    if (!port.submit(i, bytes)) {
                        // Some controllers accept fewer outstanding requests. Do not mix
                        // synchronous reads with requests that still own bytes in flight.
                        depth = pending
                        if (depth == 0) fallback = ByteBuffer.allocate(USB_BLOCK)
                        break
                    }
                    pending++
                }
                val sync = fallback
                if (sync != null) {
                    val count = port.synchronousRead(sync.array(), 500)
                    if (count > 0) {
                        sync.clear()
                        sync.limit(count)
                        return sync
                    }
                } else {
                    if (!completed[head]) {
                        val done = try { port.await(500) } catch (_: TimeoutException) { null }
                        if (done != null) {
                            if (done !in completed.indices || completed[done] ||
                                (done - head + buffers.size) % buffers.size >= pending)
                                throw IOException("USB 读取请求异常")
                            completed[done] = true
                        }
                    }
                    if (completed[head]) {
                        val bytes = buffers[head]
                        completed[head] = false
                        head = (head + 1) % buffers.size
                        pending--
                        bytes.flip()
                        if (bytes.hasRemaining()) return bytes
                    }
                }
            }
        }
        return null
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) synchronized(io) { port.close() }
    }
}

/** One gadget reader, never concurrent reads on the accessory descriptor. A short
 * control message must become visible immediately, even if no other bytes follow. */
internal class AccessoryInput(
    private val stream: InputStream,
    private val release: () -> Unit,
    private val stallMs: Long = STALL_MS
) : UsbBlockInput() {
    private val free = ArrayBlockingQueue<ByteBuffer>(24)
    private val ready = ArrayBlockingQueue<ByteBuffer>(25)
    private val end = ByteBuffer.allocate(0)
    @Volatile private var failure: IOException? = null
    private var current: ByteBuffer? = null
    private val worker = Thread({
        try {
            while (!closed.get()) {
                val bytes = free.take()
                val count = stream.read(bytes.array(), 0, USB_BLOCK)
                if (count < 0) break
                bytes.clear()
                bytes.limit(count)
                ready.put(bytes)
            }
        } catch (e: Exception) {
            if (!closed.get()) failure = IOException("USB 配件读取失败", e)
        } finally {
            ready.offer(end)
        }
    }, "FileDoctorC-USB-in").apply { isDaemon = true }

    init {
        repeat(24) { free.add(ByteBuffer.allocate(USB_BLOCK)) }
        worker.start()
    }

    override fun nextBlock(): ByteBuffer? {
        current?.let { free.add(it) }
        current = null
        val bytes = if (inPayload) ready.poll(stallMs, TimeUnit.MILLISECONDS)
            ?: throw IOException("USB 接收超时，请重新搜索") else ready.take()
        if (bytes === end || closed.get()) {
            failure?.let { throw it }
            return null
        }
        current = bytes
        return bytes
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        ready.offer(end)
        worker.interrupt()
        release()
    }
}

internal class PipeWriteFailed(cause: IOException) : IOException(cause.message, cause)

/** Single ordered writer with two outstanding slabs at most. flush is a barrier for
 * every control message, abort marker, and end-of-batch marker. No idle worker. */
internal class UsbOutputBuffer(
    private val stream: OutputStream,
    pipelined: Boolean,
    private val stallMs: Long = STALL_MS
) : OutputStream() {
    private val worker = if (!pipelined) null else ThreadPoolExecutor(
        0, 1, 2L, TimeUnit.SECONDS, LinkedBlockingQueue()
    ) { action -> Thread(action, "FileDoctorC-USB-out").apply { isDaemon = true } }
    private class Slab {
        val bytes = ByteArray(USB_WINDOW)
        var sent: Future<*>? = null
    }
    private val free = ArrayDeque<Slab>()
    private val pending = ArrayDeque<Slab>()
    private var current = Slab()
    private var used = 0
    private var lastSubmission = System.nanoTime()
    @Volatile private var closed = false
    @Volatile private var failure: IOException? = null

    override fun write(value: Int) {
        if (used == USB_WINDOW) submit()
        current.bytes[used++] = value.toByte()
    }
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        var copied = 0
        while (copied < length) {
            if (used == USB_WINDOW) submit()
            val count = minOf(USB_WINDOW - used, length - copied)
            bytes.copyInto(current.bytes, used, offset + copied, offset + copied + count)
            used += count
            copied += count
        }
        // Many small files on slow storage may take longer than the idle timeout
        // to fill a slab. Make actual progress visible without flushing per file.
        if (worker != null && used > 0 && System.nanoTime() - lastSubmission >= 2_000_000_000L) submit()
    }
    private fun fail(e: Exception): Nothing {
        val error = e as? IOException ?: IOException("USB 写入失败，请重新搜索", e)
        failure = error
        throw PipeWriteFailed(error)
    }

    private fun reclaim() {
        val slab = pending.removeFirst()
        try {
            slab.sent!!.get(stallMs, TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            fail(e.cause as? Exception ?: e)
        } catch (e: Exception) {
            fail(e)
        }
        slab.sent = null
        free.addLast(slab)
    }

    private fun submit() {
        failure?.let { throw PipeWriteFailed(it) }
        if (closed) fail(IOException("USB 连接已断开"))
        val size = used
        if (size == 0) return
        used = 0
        val slab = current
        if (worker == null) {
            try { stream.write(slab.bytes, 0, size) } catch (e: IOException) { fail(e) }
            return
        }
        lastSubmission = System.nanoTime()
        if (pending.size == 2) reclaim()
        try {
            slab.sent = worker.submit {
                failure?.let { throw it }
                if (closed) throw IOException("USB 连接已断开")
                try { stream.write(slab.bytes, 0, size) }
                catch (e: Exception) {
                    failure = e as? IOException ?: IOException(e)
                    throw e
                }
            }
        } catch (e: Exception) {
            fail(e)
        }
        pending.addLast(slab)
        current = free.removeFirstOrNull() ?: Slab()
    }

    override fun flush() {
        submit()
        while (pending.isNotEmpty()) reclaim()
        try { stream.flush() } catch (e: IOException) { fail(e) }
    }

    fun shutdown() {
        closed = true
        worker?.shutdown()
    }
}
