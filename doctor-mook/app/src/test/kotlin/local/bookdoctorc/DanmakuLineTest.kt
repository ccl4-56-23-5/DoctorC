package local.bookdoctorc

import org.junit.Assert.*
import org.junit.Test

class DanmakuLineTest {
    @Test fun timeWeightAndColor(){
        val line=DanmakuLine.parse("391.62300,1,25,16711680,0,0,abc,123,8","测试")!!
        assertEquals(391623L,line.at)
        assertEquals(8,line.weight)
        assertEquals(0xffff0000.toInt(),line.color)
    }
    @Test fun rejectsInvalidOrScripted(){
        for(p in listOf("NaN,1","Infinity,1","-1.0,1","2,7","3,8","3,9","broken"))
            assertNull(DanmakuLine.parse(p,"text"))
        assertNull(DanmakuLine.parse("0,1","   "))
    }
    @Test fun supportsOrdinaryAndReverse(){
        for(mode in 1..6){
            val line=DanmakuLine.parse("1.5,$mode,25,16777215","x")!!
            assertEquals(mode,line.mode)
            assertEquals(1500L,line.at)
            assertEquals(0,line.weight)
        }
    }
}
