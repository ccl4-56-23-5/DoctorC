package local.bookdoctorc

import org.junit.Assert.*
import org.junit.Test

class MusicResumeTest {
    @Test fun onlyLiveDecoderRetainsPosition() {
        assertEquals(0L, musicPosition(null))
        assertEquals(0L, musicPosition(-1))
        assertEquals(42000L, musicPosition(42000))
    }

    @Test fun previousIgnoresDuplicatesAndRemovedFiles() {
        val order = sequenceOf("B", "removed", "A", "C")
        assertEquals("A", previousTrack(order, "B") { it != "removed" })
        assertNull(previousTrack(sequenceOf("B"), "B") { true })
    }
}
