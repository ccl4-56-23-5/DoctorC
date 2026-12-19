package local.bookdoctorc

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class RecordCloudTest {
    private val day=LocalDate.of(2026,12,17)
    @Test fun noAccount() = assertFalse(RecordCloud.due(false,"",day))
    @Test fun firstLaunchOrFailed() = assertTrue(RecordCloud.due(true,"",day))
    @Test fun skipSecondLaunch() = assertFalse(RecordCloud.due(true,day.toString(),day))
    @Test fun rollover() = assertTrue(RecordCloud.due(true,day.toString(),day.plusDays(1)))
    @Test fun directoryPaths(){
        assertEquals("https://dav.jianguoyun.com/dav/mook/",RecordCloud.directory("mook"))
        assertTrue(RecordCloud.directory("书 #1").endsWith("/%E4%B9%A6%20%231/"))
        listOf("",".","..","a/b","a:b","a\\b").forEach{assertFalse(RecordCloud.validFolder(it))}
    }
    @Test fun stageAndStatus(){
        assertTrue(RecordCloud.failure("上传记录",404).message!!.contains("上传记录 HTTP 404"))
        assertNotEquals(RecordCloud.failure("读取",401).message,RecordCloud.failure("读取",403).message)
    }
    @Test fun arcAndReversal(){
        val arc=CardTravel()
        assertEquals(1f,arc.offset(.5f),.001f)
        assertEquals(0f,arc.offset(1f),.001f)
        assertEquals(-1f,arc.offset(.5f),.001f)
        assertEquals(-1f,arc.offset(.50001f),.001f)
        assertEquals(0f,arc.offset(0f),.001f)
        assertEquals(0f,CardTravel.opacity(0f),0f)
        assertEquals(.5f,CardTravel.opacity(.12f),.001f)
        assertEquals(1f,CardTravel.opacity(1f),0f)
    }
}
