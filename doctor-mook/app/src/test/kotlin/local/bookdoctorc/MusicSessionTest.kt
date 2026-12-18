package local.bookdoctorc

import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test

class MusicSessionTest {
    @Test fun tapCurrentPlayingPausedOrBufferingKeepsSession() {
        for (state in listOf(Player.STATE_READY, Player.STATE_BUFFERING))
            assertTrue(reuseMusicSession("a",true,"a","a",state))
    }
    @Test fun otherTrackStaleEnginePodcastAndEndedDoNotHijackOpen() {
        assertFalse(reuseMusicSession("b",true,"a","a",Player.STATE_READY))
        assertFalse(reuseMusicSession("a",true,"a","b",Player.STATE_READY))
        assertFalse(reuseMusicSession("a",false,"a","a",Player.STATE_READY))
        assertFalse(reuseMusicSession("a",true,"a",null,Player.STATE_READY))
        for (state in listOf(Player.STATE_ENDED, Player.STATE_IDLE))
            assertFalse(reuseMusicSession("a",true,"a","a",state))
    }
}
