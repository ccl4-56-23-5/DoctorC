package local.bookdoctorc

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.*
import java.io.InputStream

@androidx.annotation.OptIn(UnstableApi::class)
internal class DsdExtractor : Extractor, SeekMap {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private lateinit var format: Dsd
    private lateinit var decoder: DsdDecoder
    private lateinit var data: ByteArray
    private lateinit var pcm: ParsableByteArray
    private var frame = 0L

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
            decoder = DsdDecoder(format)
            data = ByteArray(format.block * format.channels)
            pcm = ParsableByteArray(data.size / format.step * 2)
            track = output.track(0, C.TRACK_TYPE_AUDIO)
            track.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(format.channels)
                .setSampleRate(format.pcmRate).setMaxInputSize(pcm.capacity()).build())
            output.endTracks()
            output.seekMap(this)
        }
        if (frame >= format.frames) return Extractor.RESULT_END_OF_INPUT
        val expected = format.offset + frame * format.step * format.channels
        if (input.position != expected) {
            seekPosition.position = expected
            return Extractor.RESULT_SEEK
        }
        val frames = minOf(format.frames - frame, (format.block / format.step).toLong()).toInt()
        input.readFully(data, 0, if (format.planar) data.size else frames * format.step * format.channels)
        val size = frames * format.channels * 2
        pcm.reset(size)
        decoder.decode(data, frames, pcm.data)
        track.sampleData(pcm, size)
        track.sampleMetadata(format.time(frame), C.BUFFER_FLAG_KEY_FRAME, size, 0, null)
        frame += frames
        return Extractor.RESULT_CONTINUE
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
        decoder.reset()
    }
    override fun release() = Unit
}
