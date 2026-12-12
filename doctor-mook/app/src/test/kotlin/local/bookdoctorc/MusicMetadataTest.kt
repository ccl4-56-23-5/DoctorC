package local.bookdoctorc

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class MusicMetadataTest {
    @Test fun lyricTimestampParsesFractionOffsetAndMultiplePositions() {
        val lyrics = MusicMetadata.text("[offset:-150]\n[00:13.32]第二行\n[00:07][00:10.2]第一行")
        assertEquals(listOf(6850L, 10050L, 13170L), lyrics.map { it.millis })
        assertEquals(listOf("第一行", "第一行", "第二行"), lyrics.map { it.text })
    }

    @Test fun plainWordsDoNotGetInventedSeekPositions() {
        val lyrics = MusicMetadata.text("一行歌词\n再一行")
        assertEquals("一行歌词\n再一行", lyrics.single().text)
        assertNull(lyrics.single().millis)
    }

    @Test fun id3UserTextWithUsltDescriptionReadsTimedAndPlainLyrics() {
        val timed = MusicMetadata.id3Lyrics(id3UserText("USLT", "[00:08.00]第二句"))
        val plain = MusicMetadata.id3Lyrics(id3UserText("USLT", "第一行\n第二行"))
        assertEquals(listOf(MusicMetadata.Line(8000, "第二句")), timed)
        assertEquals(listOf(MusicMetadata.Line(null, "第一行\n第二行")), plain)
    }

    @Test fun id3KeepsTheLyricsLabelAndSkipsUnrelatedUserText() {
        assertEquals("一行", MusicMetadata.id3Lyrics(id3UserText("LYRICS", "一行")).single().text)
        assertTrue(MusicMetadata.id3Lyrics(id3UserText("COMMENT", "一行")).isEmpty())
    }

    private fun id3UserText(description: String, value: String): ByteArray {
        val body = byteArrayOf(1) + "\uFEFF$description\u0000\uFEFF$value\u0000".toByteArray(Charsets.UTF_16LE)
        val frame = ByteBuffer.allocate(10 + body.size)
            .put("TXXX".toByteArray(Charsets.US_ASCII)).putInt(body.size).putShort(0).put(body).array()
        val length = ByteArray(4) { index -> ((frame.size shr ((3 - index) * 7)) and 0x7f).toByte() }
        return "ID3".toByteArray(Charsets.US_ASCII) + byteArrayOf(3, 0, 0) + length + frame
    }
}
