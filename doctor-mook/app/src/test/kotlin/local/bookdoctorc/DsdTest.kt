package local.bookdoctorc

import android.media.AudioDeviceInfo
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class DsdTest {
    private fun dsf(hz: Int = 2822400, bits: Long = 32768, order: Int = 1): ByteArray =
        ByteBuffer.allocate(92).order(ByteOrder.LITTLE_ENDIAN)
            .put("DSD ".toByteArray()).putLong(28).putLong(8284).putLong(0)
            .put("fmt ".toByteArray()).putLong(52).putInt(1).putInt(0).putInt(2).putInt(2)
            .putInt(hz).putInt(order).putLong(bits).putInt(4096).putInt(0)
            .put("data".toByteArray()).putLong(8204).array()

    private fun dff(codec: String = "DSD "): ByteArray {
        val b = ByteBuffer.allocate(100)
        fun chunk(name: String, size: Long) = b.put(name.toByteArray()).putLong(size)
        chunk("FRM8", 8280).put("DSD ".toByteArray())
        chunk("PROP", 60).put("SND ".toByteArray())
        chunk("FS  ", 4).putInt(2822400)
        chunk("CHNL", 10).putShort(2).put("SLFTSRGT".toByteArray())
        chunk("CMPR", 5).put(codec.toByteArray()).putShort(0)
        chunk("DSD ", 8192)
        return b.array()
    }

    @Test fun headersAndPadding() {
        val f = Dsd.parse(dsf(bits = 32000).inputStream(), 8284)
        assertEquals(92L, f.offset)
        assertEquals(1000L, f.frames)
        assertEquals(11337L, f.durationUs)
        assertTrue(f.planar && f.lsb)
        assertFalse(Dsd.parse(dsf(order = 8).inputStream(), -1).lsb)
        val g = Dsd.parse(dff().inputStream(), 8292)
        assertEquals(100L, g.offset)
        assertEquals(1024L, g.frames)
        assertFalse(g.planar || g.lsb)
    }

    @Test fun unsupportedAndTruncated() {
        for (data in listOf(dsf(44100), dsf(bits = Long.MAX_VALUE), dsf(order = 2),
            dff("DST "), dsf().copyOf(33), dff().copyOf(90))) {
            assertThrows(IOException::class.java) { Dsd.parse(data.inputStream(), -1) }
        }
        assertThrows(IOException::class.java) { Dsd.parse(dsf().inputStream(), 8283) }
    }

    @Test fun formatsAndRoutes() {
        assertTrue(MusicStore.isMusic("Test.DSF") && MusicStore.isMusic("Test.dFf"))
        assertFalse(Dsd.matches("x.dsf.mp3"))
        assertTrue(wired(AudioDeviceInfo.TYPE_WIRED_HEADSET) && wired(AudioDeviceInfo.TYPE_USB_DEVICE))
        assertFalse(wired(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) || wired(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            || wired(AudioDeviceInfo.TYPE_BLE_HEADSET) || wired(AudioDeviceInfo.TYPE_UNKNOWN))
    }

    @Test fun blockSeekAndEnd() {
        val f = Dsd(92, 2, 5644800, 4096, true, 5644800L * 4000, true)
        assertEquals(4_000_000_000L, f.durationUs)
        for (t in listOf(-1L, 0L, 123456789L, f.durationUs, Long.MAX_VALUE)) {
            val block = f.blockAt(t)
            val at = f.time(block * 4096 / f.step)
            assertTrue(t.coerceIn(0, f.durationUs) - at in 0..5806)
            assertEquals(92 + block * 8192, f.position(block))
        }
    }

    @Test fun stereoBitOrderContinuityAndReset() {
        val f = Dsd.parse(dsf().inputStream(), 8284)
        val g = Dsd.parse(dff().inputStream(), 8292)
        val planar = ByteArray(8192)
        val interleaved = ByteArray(8192)
        for (ch in 0..1) {
            var residual = 0.0
            for (i in 0 until 32768) {
                residual += .45 * sin(2 * PI * (ch + 1) * 16 * i / 32768)
                val bit = if (residual >= 0) 1 else 0
                residual -= 2 * bit - 1
                val j = ch * 4096 + i / 8
                val k = i / 8 * 2 + ch
                planar[j] = (planar[j].toInt() or (bit shl (i % 8))).toByte()
                interleaved[k] = (interleaved[k].toInt() or (bit shl (7 - i % 8))).toByte()
            }
        }
        val a = DsdDecoder(f, false)
        val b = DsdDecoder(g, false)
        val x = ByteArray(4096)
        val y = ByteArray(4096)
        repeat(2) {
            a.decode(planar, 1024, x)
            b.decode(interleaved, 1024, y)
            assertArrayEquals(x, y)
        }
        val buf = ByteBuffer.wrap(x).order(ByteOrder.LITTLE_ENDIAN)
        fun amplitude(ch: Int, frequency: Int): Double {
            val samples = List(1024) { buf.getShort(4 * it + 2 * ch).toDouble() }
            val phase = 2 * PI * frequency / 1024
            return hypot(samples.indices.sumOf { samples[it] * cos(phase * it) },
                samples.indices.sumOf { samples[it] * sin(phase * it) }) / 512
        }
        for (ch in 0..1) {
            assertEquals(14745.0, amplitude(ch, 16 * (ch + 1)), 40.0)
            assertTrue(amplitude(ch, 16 * (2 - ch)) < 25)
        }
        a.reset()
        a.decode(planar, 1024, x)
        DsdDecoder(f, false).decode(planar, 1024, y)
        assertArrayEquals(x, y)
    }
}
