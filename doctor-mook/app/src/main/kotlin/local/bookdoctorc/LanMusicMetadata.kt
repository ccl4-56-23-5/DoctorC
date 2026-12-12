package local.bookdoctorc

import android.graphics.Bitmap
import android.os.Build
import com.example.clmplayer.CoverDecoder
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

internal object LanMusicMetadata {
    private const val LABEL_LIMIT = 4096
    private const val ART_LIMIT = 3 * 1024 * 1024
    private const val LYRICS_LIMIT = 8 * 1024 * 1024
    private const val MAX_LINES = 32_768
    const val FRAME_LIMIT = ART_LIMIT + LYRICS_LIMIT + 2 * LABEL_LIMIT + 32

    internal data class Payload(
        val title: String,
        val artist: String,
        val duration: Long,
        val artwork: ByteArray,
        val lyrics: List<MusicMetadata.Line>,
        val lyricsComplete: Boolean
    )

    @JvmStatic
    @Throws(IOException::class)
    fun encode(info: MusicMetadata.Info, detailed: Boolean): ByteArray = encodePayload(
        Payload(info.title, info.artist, info.duration,
            encodeArtwork(if (detailed) info.art else info.thumbnail),
            if (detailed) info.lyrics else emptyList(), detailed && info.lyricsComplete)
    )

    @JvmStatic
    @Throws(IOException::class)
    fun decode(frame: ByteArray, detailed: Boolean): MusicMetadata.Info {
        val payload = decodePayload(frame)
        val side = if (detailed) MusicMetadata.COVER_SIDE else MusicMetadata.THUMBNAIL_SIDE
        val art = if (payload.artwork.isEmpty()) null else {
            CoverDecoder.decode(payload.artwork, side)?.apply { prepareToDraw() }
                ?: throw IOException("共享音乐封面无效")
        }
        return MusicMetadata.Info(payload.title, payload.artist, art, payload.duration, payload.lyrics,
            lyricsComplete = payload.lyricsComplete)
    }

    internal fun encodePayload(payload: Payload): ByteArray {
        val lyrics = ByteArrayOutputStream()
        DataOutputStream(lyrics).use { out ->
            for (line in payload.lyrics.take(MAX_LINES)) {
                val text = line.text.toByteArray(Charsets.UTF_8)
                if (text.size > LYRICS_LIMIT - lyrics.size() - 12) break
                out.writeLong(line.millis ?: -1)
                LanWire.bytes(out, text, LYRICS_LIMIT)
            }
        }
        val frame = ByteArrayOutputStream()
        DataOutputStream(frame).use { out ->
            LanWire.text(out, label(payload.title), LABEL_LIMIT)
            LanWire.text(out, label(payload.artist), LABEL_LIMIT)
            out.writeLong(payload.duration.coerceAtLeast(0))
            out.writeBoolean(payload.lyricsComplete)
            LanWire.bytes(out, payload.artwork, ART_LIMIT)
            LanWire.bytes(out, lyrics.toByteArray(), LYRICS_LIMIT)
        }
        return frame.toByteArray()
    }

    internal fun decodePayload(frame: ByteArray): Payload {
        if (frame.size > FRAME_LIMIT) throw IOException("共享音乐信息过大")
        DataInputStream(frame.inputStream()).use { input ->
            val title = LanWire.text(input, LABEL_LIMIT)
            val artist = LanWire.text(input, LABEL_LIMIT)
            val duration = input.readLong()
            if (duration < 0) throw IOException("共享音乐时长无效")
            val complete = input.readBoolean()
            val art = LanWire.readBytes(input, ART_LIMIT)
            val lyricBytes = LanWire.readBytes(input, LYRICS_LIMIT)
            if (input.read() != -1) throw IOException("共享音乐数据末尾无效")
            val lines = buildList {
                DataInputStream(lyricBytes.inputStream()).use { lyrics ->
                    while (lyrics.available() > 0) {
                        if (size >= MAX_LINES) throw IOException("共享歌词行数过多")
                        val millis = lyrics.readLong()
                        if (millis < -1) throw IOException("共享歌词时间无效")
                        add(MusicMetadata.Line(millis.takeIf { it >= 0 }, LanWire.text(lyrics, LYRICS_LIMIT)))
                    }
                }
            }
            return Payload(title, artist, duration, art, lines, complete)
        }
    }

    private fun label(value: String) = value.take(1024).trimEnd { it.isHighSurrogate() }

    private fun encodeArtwork(art: Bitmap?): ByteArray {
        if (art == null) return ByteArray(0)
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.PNG
        val output = ByteArrayOutputStream()
        if (!art.compress(format, 70, output) || output.size() > ART_LIMIT) throw IOException("共享音乐封面过大或无法读取")
        return output.toByteArray()
    }
}
