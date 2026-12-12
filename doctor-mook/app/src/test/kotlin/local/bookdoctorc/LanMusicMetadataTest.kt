package local.bookdoctorc

import java.io.IOException
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LanMusicMetadataTest {
    private val lines = listOf(MusicMetadata.Line(1250, "第一句"), MusicMetadata.Line(null, "未标时间的歌词"))

    @Test fun sharedDetailsPreserveCoverBytesAndLyricTimestamps() {
        val original = LanMusicMetadata.Payload("曲名", "歌手", 90000, byteArrayOf(1, 2, 3), lines, true)
        val decoded = LanMusicMetadata.decodePayload(LanMusicMetadata.encodePayload(original))
        assertEquals(original.title, decoded.title)
        assertEquals(original.artist, decoded.artist)
        assertEquals(original.duration, decoded.duration)
        assertArrayEquals(original.artwork, decoded.artwork)
        assertEquals(lines, decoded.lyrics)
        assertTrue(decoded.lyricsComplete)
    }

    @Test fun previewLeavesLyricsForTheDetailsRequest() {
        val info = MusicMetadata.Info("曲名", "歌手", null, 90000, lines)
        val preview = LanMusicMetadata.decodePayload(LanMusicMetadata.encode(info, detailed = false))
        val details = LanMusicMetadata.decode(LanMusicMetadata.encode(info, detailed = true), detailed = true)
        assertEquals(info.title, preview.title)
        assertTrue(preview.lyrics.isEmpty())
        assertFalse(preview.lyricsComplete)
        assertEquals(lines, details.lyrics)
        assertTrue(details.lyricsComplete)
    }

    @Test fun malformedFramesAreRejectedBeforeArtworkDecoding() {
        val info = MusicMetadata.Info("曲名", "歌手", null, 90000, lines)
        val frame = LanMusicMetadata.encode(info, detailed = true)
        assertThrows(IOException::class.java) { LanMusicMetadata.decodePayload(frame.copyOf(frame.size - 1)) }
        assertThrows(IOException::class.java) { LanMusicMetadata.decodePayload(frame + 0.toByte()) }
        val oversizedLabel = frame.copyOf()
        ByteBuffer.wrap(oversizedLabel).putInt(4097)
        assertThrows(IOException::class.java) { LanMusicMetadata.decodePayload(oversizedLabel) }
    }
}
