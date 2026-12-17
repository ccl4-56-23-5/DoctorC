package local.bookdoctorc

import org.junit.Assert.*
import org.junit.Test

class PosterWallTest {
    @Test fun phoneAndSplitScreen(){
        for(width in listOf(320,359,360,411,599))assertEquals(3,AudiobookShelf.episodeColumns(width))
    }
    @Test fun tablet(){
        for(width in listOf(600,720,839,840,1099))assertEquals(4,AudiobookShelf.episodeColumns(width))
        assertEquals(5,AudiobookShelf.episodeColumns(1100))
        assertEquals(5,AudiobookShelf.episodeColumns(1440))
    }
    @Test fun boundedDrag(){
        for(density in listOf(1f,2.75f,4f)){
            val limit=4*density
            assertEquals(limit,GentleEdge.pull(0f,10000f,limit),0f)
            assertEquals(-limit,GentleEdge.pull(0f,-10000f,limit),0f)
            assertEquals(.45f,GentleEdge.pull(0f,10f,limit),.001f)
        }
    }
}
