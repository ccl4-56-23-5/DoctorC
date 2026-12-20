package com.example.clmplayer

import local.bookdoctorc.DanmakuLine
import org.junit.Assert.*
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.io.IOException

class ClmCommentTest {
    private class Source(val data: ByteArray) : ClmSource {
        override val size = data.size.toLong()
        var end = 0L
        override fun readAt(position:Long, target:ByteArray, offset:Int, count:Int):Int {
            end = maxOf(end,position+count)
            data.copyInto(target,offset,position.toInt(),position.toInt()+count)
            return count
        }
        override fun close() {}
    }

    @Test fun studioFixturesReadOnDemandAndKeepChaptersSeparate() {
        for (v in 2..3) {
            val src = Source(javaClass.getResourceAsStream("/comments-v$v.clm")!!.use { it.readBytes() })
            ClmContainer(src, "fixture").use { c ->
                val book = ClmArchiveReader.readEntries(c)
                assertEquals(v,c.version)
                assertEquals(3,book.tracks.size)
                val (a, silent, b) = book.tracks
                assertNull(silent.comments)
                assertTrue(src.end <= c.payloadStart + a.entry.offset)
                fun text(t:ClmTrack) = DanmakuLine.decode(t.comments!!,book.commentStream(t),KXmlParser()).single().text
                assertEquals("last",text(b))
                assertEquals("first",text(a))
                if (v==3) {
                    val block = a.xml!!
                    assertTrue(block.length > 65536)
                    val i = (c.payloadStart + block.offset + 65536 + 16).toInt()
                    src.data[i] = (src.data[i].toInt() xor 1).toByte()
                    assertThrows(IOException::class.java) { text(a) }
                    assertEquals("last",text(b))
                    c.reader(a.entry).use { assertEquals(1,it.readAt(0,ByteArray(1),0,1)) }
                }
            }
        }
    }
    @Test fun largeSingleEpisodeStreamsPastLegacyLimits() {
        val n = 125000
        val head = "<i><chatid>12</chatid>"
        val row = "<d p='1,1,25,1'>" + "x".repeat(126) + "</d>"
        val tail = "</i>"
        val length = head.length + row.length.toLong() * n + tail.length
        assertTrue(length > 16777216L)
        val meta = org.json.JSONObject().put("format","bilibili-xml").put("encoding","xml-entry")
            .put("length",length).put("count",n).put("cid","12")
        val xml = java.io.SequenceInputStream(java.util.Collections.enumeration(
            listOf(head.byteInputStream()) + List(n){row.byteInputStream()} + tail.byteInputStream()))
        val lines = DanmakuLine.decode(meta,xml,KXmlParser())
        assertEquals(n, lines.size)
    }
}
