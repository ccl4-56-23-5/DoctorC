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
}
