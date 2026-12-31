package local.bookdoctorc

import androidx.media3.common.PlaybackException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class MusicPrecisionTest {
    private fun format(rate: Int, lsb: Boolean = true) =
        Dsd(92, 1, rate, 4096, lsb, 32768, true)

    @Test fun unitSpeedOnlyAndBoundedRetry() {
        for (speed in listOf(0.5f, 0.99f, 1f, 1.01f, 2f)) {
            assertEquals(speed == 1f, floatMusic(speed, false))
            assertFalse(floatMusic(speed, true))
        }
        for (code in listOf(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)) {
            assertTrue(retryMusicOutput(true, code))
            assertFalse(retryMusicOutput(false, code))
        }
        assertFalse(retryMusicOutput(true, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
    }

    private fun gain(h: DoubleArray, hz: Int, rate: Int): Double {
        val step = 2 * PI * hz / rate
        return 20 * log10(abs(2 * (0 until h.size / 2).sumOf {
            h[it] * cos(step * (it - (h.size - 1) * .5))
        }))
    }

    @Test fun passbandAndUltrasonicRejection() {
        for (rate in listOf(2822400, 3072000, 5644800, 6144000, 11289600, 12288000, 22579200, 24576000)) {
            val f = format(rate)
            val h = DsdDecoder.kernel(f)
            val ripple = (0..20000 step 100).maxOf { abs(gain(h, it, rate)) }
            val stop = (f.pcmRate / 2..180000 step 100).maxOf { gain(h, it, rate) }
            println("rate=$rate rippleDb=$ripple stopDb=$stop")
            assertTrue(ripple < .001)
            assertTrue(stop < -94)
            assertEquals(1.0, h.sum(), 1e-10)
        }
    }

    @Test fun byteTablesMatchDirectConvolutionAndRetainSub16BitDetail() {
        for (rate in listOf(2822400, 3072000, 5644800, 6144000, 11289600, 12288000, 22579200, 24576000)) {
            val f = format(rate)
            val h = DsdDecoder.kernel(f)
            val frames = 128
            val data = Random(rate).nextBytes(4096)
            val opposite = ByteArray(data.size) { (Integer.reverse(data[it].toInt()) ushr 24).toByte() }
            val pcm = ByteArray(frames * 4)
            val reversed = ByteArray(pcm.size)
            val decoder = DsdDecoder(f)
            decoder.decode(data, frames, pcm)
            DsdDecoder(format(rate, false)).decode(opposite, frames, reversed)
            assertArrayEquals(pcm, reversed)
            val buffer = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            var err = 0.0
            var rounded = 0.0
            for (i in DsdDecoder.DELAY * 2 - 1 until frames) {
                val start = (i + 1) * f.step * 8 - h.size
                val reference = h.indices.sumOf { j ->
                    val bit = start + j
                    if ((data[bit / 8].toInt() shr (bit % 8)) and 1 == 1) h[j] else -h[j]
                }
                val actual = buffer.getFloat(i * 4).toDouble()
                err += (actual - reference).pow(2)
                rounded += (round(actual * 32768) / 32768 - reference).pow(2)
            }
            println("rate=$rate rms=" + sqrt(err / 105) + " int16=" + sqrt(rounded / 105))
            assertTrue(err < rounded * 1e-5)
            decoder.decode(null, DsdDecoder.DELAY, pcm)
            decoder.reset()
            decoder.decode(data, frames, pcm)
            assertArrayEquals(reversed, pcm)
        }
    }

    @Test fun silenceAndFullScaleStayFinite() {
        val f = format(2822400)
        val pcm = ByteArray(4096)
        for ((value, level) in listOf(0x69 to 0f, 255 to 1f, 0 to -1f)) {
            DsdDecoder(f).decode(ByteArray(4096) { value.toByte() }, 1024, pcm)
            val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            for (i in 0 until 1024) {
                assertTrue(samples[i] in -1f..1f)
                if (i >= 24) assertEquals(level, samples[i], 1e-6f)
            }
        }
    }
}
