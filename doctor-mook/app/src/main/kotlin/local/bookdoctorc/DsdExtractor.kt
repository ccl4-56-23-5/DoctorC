package local.bookdoctorc

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.*
import java.io.InputStream

@androidx.annotation.OptIn(UnstableApi::class)
internal class DsdExtractor(private val floating: Boolean) : Extractor, SeekMap {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private lateinit var format: Dsd
    private lateinit var decoder: DsdDecoder
    private lateinit var data: ByteArray
    private lateinit var pcm: ParsableByteArray
    private var frame = 0L
    private var emitted = 0L
    private var discard = DsdDecoder.DELAY

    override fun sniff(input: ExtractorInput): Boolean {
        val id = ByteArray(4)
        input.peekFully(id, 0, 4)
        return String(id, Charsets.US_ASCII) in listOf("DSD ", "FRM8")
    }

    override fun init(output: ExtractorOutput) { this.output = output }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!::format.isInitialized) {
            format = Dsd.parse(object : InputStream() {
                override fun read(): Int {
                    val one = ByteArray(1)
                    return if (input.read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
                }
                override fun read(b: ByteArray, off: Int, len: Int) = input.read(b, off, len)
                override fun skip(n: Long): Long = input.skip(n.toInt()).coerceAtLeast(0).toLong()
            }, input.length)
            decoder = DsdDecoder(format, floating)
            data = ByteArray(format.block * format.channels)
            pcm = ParsableByteArray(maxOf(format.block / format.step, DsdDecoder.DELAY) * format.channels * decoder.sampleBytes)
            track = output.track(0, C.TRACK_TYPE_AUDIO)
            track.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(if (floating) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT).setChannelCount(format.channels)
                .setSampleRate(format.pcmRate).setMaxInputSize(pcm.capacity()).build())
            output.endTracks()
            output.seekMap(this)
        }
        if (emitted >= format.frames) return Extractor.RESULT_END_OF_INPUT
        if (frame >= format.frames) {
            emit(null, DsdDecoder.DELAY)
            return Extractor.RESULT_CONTINUE
        }
        val expected = format.offset + frame * format.step * format.channels
        if (input.position != expected) {
            seekPosition.position = expected
            return Extractor.RESULT_SEEK
        }
        val frames = minOf(format.frames - frame, (format.block / format.step).toLong()).toInt()
        input.readFully(data, 0, if (format.planar) data.size else frames * format.step * format.channels)
        emit(data, frames)
        frame += frames
        return Extractor.RESULT_CONTINUE
    }

    private fun emit(input: ByteArray?, frames: Int) {
        val bytes = format.channels * decoder.sampleBytes
        pcm.reset(frames * bytes)
        decoder.decode(input, frames, pcm.data)
        val skip = minOf(frames, discard)
        discard -= skip
        if (skip == frames) return
        pcm.setPosition(skip * bytes)
        val size = (frames - skip) * bytes
        track.sampleData(pcm, size)
        track.sampleMetadata(format.time(emitted), C.BUFFER_FLAG_KEY_FRAME, size, 0, null)
        emitted += frames - skip
    }

    override fun isSeekable() = true
    override fun getDurationUs() = format.durationUs
    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val block = format.blockAt(timeUs)
        return SeekMap.SeekPoints(SeekPoint(format.time(block * format.block / format.step), format.position(block)))
    }
    override fun seek(position: Long, timeUs: Long) {
        if (!::format.isInitialized) return
        frame = (position - format.offset).coerceAtLeast(0) / format.channels / format.step
        emitted = frame
        discard = DsdDecoder.DELAY
        decoder.reset()
    }
    override fun release() = Unit
}
