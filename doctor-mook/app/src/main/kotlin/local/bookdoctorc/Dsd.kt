package local.bookdoctorc

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.*

/** DSF is blocked by channel. DSDIFF interleaves one byte per channel. */
internal data class Dsd(val offset: Long, val channels: Int, val rate: Int, val block: Int,
                        val lsb: Boolean, val bits: Long, val planar: Boolean) {
    val pcmRate = if (rate % 88200 == 0) 88200 else 96000
    val step = rate / pcmRate / 8
    val frames = bits / (step * 8)
    val durationUs = time(frames)
    fun time(frame: Long) = frame * 1_000_000L / pcmRate
    fun blockAt(us: Long) = (us.coerceIn(0, durationUs) * pcmRate / 1_000_000)
        .coerceAtMost(frames - 1) * step / block
    fun position(index: Long) = offset + index * block * channels

    companion object {
        fun matches(name: String) = name.endsWith(".dsf", true) || name.endsWith(".dff", true)
        private fun valid(test: Boolean) {
            if (!test) throw IOException("Unsupported or damaged DSD")
        }
        fun parse(stream: InputStream, length: Long): Dsd {
            val input = DataInputStream(stream)
            var at = 0L
            fun int(): Int { at += 4; return input.readInt() }
            fun long(): Long { at += 8; return input.readLong() }
            fun le() = Integer.reverseBytes(int())
            fun le64() = java.lang.Long.reverseBytes(long())
            fun jump(end: Long) {
                valid(end in at..16_777_216L)
                val n = (end - at).toInt()
                valid(input.skipBytes(n) == n)
                at = end
            }
            fun header(ch: Int, hz: Int, block: Int, lsb: Boolean, bits: Long, planar: Boolean, size: Long): Dsd {
                valid(ch in 1..2 && hz in intArrayOf(2822400, 3072000, 5644800, 6144000,
                    11289600, 12288000, 22579200, 24576000))
                valid(block in 32..65536 && block % 32 == 0 && bits in 256..(1L shl 44))
                val needed = if (planar) ((bits + 8L * block - 1) / (8L * block)) * block * ch else bits / 8 * ch
                valid(size >= needed && (length < 0 || needed <= length - at))
                return Dsd(at, ch, hz, block, lsb, bits, planar)
            }
            val signature = int()
            if (signature == 0x44534420) { // DSD
                valid(le64() == 28L)
                jump(28)
                valid(int() == 0x666d7420) // fmt
                val end = 28 + le64()
                valid(le() == 1 && le() == 0)
                le() // channel type
                val channels = le()
                val rate = le()
                val order = le()
                valid(order == 1 || order == 8)
                val count = le64()
                val block = le()
                jump(end)
                valid(int() == 0x64617461)
                val size = le64()
                valid(size >= 12)
                return header(channels, rate, block, order == 1, count, true, size - 12)
            }
            // FRM8
            valid(signature == 0x46524d38)
            val form = long()
            valid(form in 4..(1L shl 44) && int() == 0x44534420)
            var rate = 0
            var channels = 0
            var raw = false
            while (at + 12 <= form + 12) {
                val id = int()
                val size = long()
                valid(size in 0..(form + 12 - at))
                val end = at + size
                when (id) {
                    0x50524f50 -> { // PROP / SND
                        valid(size >= 4 && int() == 0x534e4420)
                        while (at + 12 <= end) {
                            val key = int()
                            val len = long()
                            valid(len in 0..(end - at))
                            val next = at + len + len % 2
                            when (key) {
                                0x46532020 -> { valid(len == 4L); rate = int() } // FS
                                0x43484e4c -> { // CHNL
                                    valid(len >= 2)
                                    channels = input.readUnsignedShort()
                                    at += 2
                                    valid(len >= 2 + 4 * channels)
                                }
                                0x434d5052 -> { valid(len >= 4); raw = int() == 0x44534420 } // CMPR
                            }
                            jump(next)
                        }
                    }
                    0x44534420 -> {
                        valid(raw && channels in 1..2 && size % channels == 0L)
                        return header(channels, rate, 4096, false, size / channels * 8, false, size)
                    }
                }
                jump(end + size % 2)
            }
            throw IOException("Missing raw DSD chunk")
        }
    }
}

/** Linear phase, 24 output periods. The centre is halfway between two one-bit samples. */
internal class DsdDecoder(private val format: Dsd, private val floating: Boolean = true) {
    companion object {
        const val DELAY = 12
        private const val SCALE = 1 shl 30
        private val reverse = IntArray(256) { Integer.reverse(it) ushr 24 }

        // Modified Bessel I0, used only when building the Kaiser window.
        private fun i0(x: Double): Double {
            var term = 1.0
            var sum = 1.0
            for (n in 1..32) {
                term *= x * x / (4.0 * n * n)
                sum += term
                if (term < 1e-16 * sum) break
            }
            return sum
        }

        internal fun kernel(format: Dsd): DoubleArray {
            val count = format.step * 8 * DELAY * 2
            val cutoff = (if (format.pcmRate == 88200) 31800.0 else 33500.0) / format.rate
            val taps = DoubleArray(count) { i ->
                val x = i - (count - 1) * 0.5
                val r = x * 2 / (count - 1)
                sin(2 * PI * cutoff * x) / (PI * x) * i0(9.7 * sqrt(1 - r * r))
            }
            val dc = taps.sum()
            for (i in taps.indices) taps[i] /= dc
            return taps
        }
    }

    val sampleBytes = if (floating) 4 else 2
    private val stride = format.step
    private val half = stride * DELAY
    private val bytes = half * 2
    private val history = Array(format.channels) { IntArray(bytes * 2) }
    private val mirrored = Array(format.channels) { IntArray(bytes * 2) }
    private var cursor = 0
    private val weights = IntArray(half * 256)

    init {
        // Symmetry halves the table. Round once per byte, never once per bit.
        val taps = kernel(format)
        var bound = 0L
        for (i in 0 until half) {
            var peak = 0
            for (value in 0..255) {
                var sum = 0.0
                for (bit in 0..7) {
                    val tap = taps[8 * i + bit]
                    sum += if (value and (1 shl bit) != 0) tap else -tap
                }
                val weight = (sum * SCALE).roundToInt()
                weights[i * 256 + value] = weight
                peak = max(peak, abs(weight))
            }
            bound += 2L * peak
        }
        check(bound <= Int.MAX_VALUE)
        reset()
    }

    fun reset() {
        cursor = 0
        history.forEach { it.fill(0x69) }
        mirrored.forEach { it.fill(0x96) }
    }

    // A null input drains the tail using alternating DSD silence.
    fun decode(data: ByteArray?, frames: Int, pcm: ByteArray) {
        var out = 0
        val channels = format.channels
        val jump = if (format.planar) 1 else channels
        for (frame in 0 until frames) {
            for (ch in 0 until channels) {
                val ring = history[ch]
                val mirror = mirrored[ch]
                var p = frame * stride * jump + if (format.planar) ch * format.block else ch
                for (i in cursor until cursor + stride) {
                    val raw = if (data == null) 0x69 else data[p].toInt() and 255
                    val value = if (format.lsb || data == null) raw else reverse[raw]
                    ring[i] = value
                    ring[i + bytes] = value
                    mirror[i] = reverse[value]
                    mirror[i + bytes] = mirror[i]
                    p += jump
                }
                var sum = 0
                var left = cursor + stride
                var right = left + bytes - 1
                for (i in 0 until half) {
                    val base = i shl 8
                    sum += weights[base + ring[left++]] + weights[base + mirror[right--]]
                }
                val sample = if (floating) {
                    (sum.toFloat() / SCALE).coerceIn(-1f, 1f).toRawBits()
                } else {
                    ((sum + (1 shl 14)) shr 15).coerceIn(-32768, 32767)
                }
                pcm[out++] = sample.toByte()
                pcm[out++] = (sample shr 8).toByte()
                if (floating) {
                    pcm[out++] = (sample shr 16).toByte()
                    pcm[out++] = (sample shr 24).toByte()
                }
            }
            cursor += stride
            if (cursor == bytes) cursor = 0
        }
    }
}
