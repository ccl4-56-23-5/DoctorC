package local.bookdoctorc

import com.example.clmplayer.PlaybackWindow
import org.junit.Assert.*
import org.junit.Test

class ClmBookmarkTest {
    private val album = "a".repeat(32)
    private val store = mutableMapOf<String, String>()
    private fun save(i: Int, ms: Long?, id: String = album) =
        ClmBookmark(i, ms).write(id) { k, v -> if (v == null) store.remove(k) else store[k] = v }
    private fun read(i: Int) = ClmBookmark.parse(store[ClmBookmark.key(album, i)])?.offset

    @Test fun legacyPositionSurvivesNextAndBackEvenDuringLoading() {
        val old = ClmBookmark.parse("3|1654321|saved")!!
        save(old.index, old.offset)
        save(4, null)
        assertEquals(1654321L, read(3))
        save(4, 6420)
        save(3, read(3))
        assertEquals("3|1654321|saved", store[album])
        assertEquals(6420L, read(4))
    }

    @Test fun reverseSeekAndZeroAreRealPositionsAndAlbumsAreIndependent() {
        save(0, 35000)
        save(0, 5100)
        save(0, 7000, "b".repeat(32))
        assertEquals(5100L, read(0))
        save(0, 0)
        assertEquals(0L, read(0))
        assertEquals(0L, PlaybackWindow.create(100000, 15000, 0).resumeStart(read(0)))
    }

    @Test fun completionRetiresOnlyFinishedChapter() {
        save(2, 21000)
        save(3, 5500)
        save(2, null)
        assertNull(read(2))
        assertFalse(store.containsKey("$album:2"))
        assertEquals(5500L, read(3))
        assertEquals("2|0|fresh", store[album])
    }

    @Test fun oldEmptyKeysCanBePrunedWithoutDroppingZeroOrAlbumCursor() {
        assertTrue(ClmBookmark.obsoleteChapter("$album:3", "3|0|fresh"))
        assertFalse(ClmBookmark.obsoleteChapter("$album:3", "3|0|saved"))
        assertFalse(ClmBookmark.obsoleteChapter(album, "3|0|fresh"))
        assertFalse(ClmBookmark.canImport("$album:3", "3|0|fresh"))
        assertTrue(ClmBookmark.canImport(album, "3|0|fresh"))
        repeat(1000) { save(it, 10); save(it, null) }
        assertEquals(mapOf(album to "999|0|fresh"), store)
    }

    @Test fun staleEndAndChangedOutroCannotAutoSkipOnReturn() {
        val w = PlaybackWindow.create(100000, 15000, 10000)
        assertEquals(89999L, w.resumeStart(89999))
        assertEquals(15000L, w.resumeStart(90000))
        assertEquals(15000L, w.resumeStart(null))
        assertEquals(15000L, PlaybackWindow.create(100000, 15000, 0).resumeStart(100000))
        assertEquals(0L, PlaybackWindow.create(100000, 0, 0).resumeStart(150000))
    }

    @Test fun migrationAcceptsOldAndNewKeysButRejectsMismatchedChapters() {
        save(0, 5500)
        save(1, null)
        assertEquals(2, store.size)
        store.forEach { (key, value) -> assertTrue(ClmBookmark.canImport(key, value)) }
        assertFalse(ClmBookmark.canImport("$album:1", "2|8000|saved"))
        assertFalse(ClmBookmark.canImport("$album:1:2", "1|8000|saved"))
        assertFalse(ClmBookmark.canImport(album, "1|-3|saved"))
        assertFalse(ClmBookmark.canImport(album, "1|0|unknown"))
    }
}
