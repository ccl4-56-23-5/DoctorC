package local.bookdoctorc
import org.junit.Assert.*
import org.junit.Test

class PodcastLayoutTest {
    @Test fun posterWidthsAndLanes(){
        val bottom=IntArray(3)
        val lanes=listOf(.5f,1f,1.5f,.75f,2f).map {
            val lane=PosterLayout.shortest(bottom)
            bottom[lane]+=PosterLayout.height(120,it)
            lane
        }
        assertEquals(listOf(0,1,2,0,1),lanes)
        assertArrayEquals(intArrayOf(150,360,180),bottom)
        assertEquals(1,PosterLayout.height(1,.01f))
    }
    @Test fun lockToDominantAxis(){
        assertEquals(SwipeScale.Mode.WAIT, SwipeScale.direction(5f,6f,20f,800,8))
        assertEquals(SwipeScale.Mode.LIGHT,SwipeScale.direction(2f,-40f,190f,800,8))
        assertEquals(SwipeScale.Mode.VOLUME,SwipeScale.direction(-3f,50f,650f,800,8))
        assertEquals(SwipeScale.Mode.SEEK,SwipeScale.direction(-33f,15f,500f,800,8))
    }
    @Test fun seekAndLevelLimits(){
        assertEquals(0L,SwipeScale.time(5000,12000,-1f))
        assertEquals(12000L,SwipeScale.time(5000,12000,1f))
        assertEquals(75000L,SwipeScale.time(15000,600000,.5f))
        assertEquals(1f,SwipeScale.level(.6f,-500f,500),0f)
        assertEquals(0f,SwipeScale.level(.4f,500f,500),0f)
    }
}
