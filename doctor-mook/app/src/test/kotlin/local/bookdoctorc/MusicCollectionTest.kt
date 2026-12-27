package local.bookdoctorc

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class MusicCollectionTest {
    @Test fun centersEveryRowWithoutRotatingTheCollection() {
        for (count in listOf(1, 2, 3, 4, 5, 6, 105)) {
            for (limit in listOf(143, 342, 611, 800)) {
                val row = 122
                val size = CollectionWindow.measure(count, row, limit)
                val maxScroll = size.before + count * row + size.after - size.height
                assertTrue(size.height <= limit)
                for (index in 0 until count) {
                    val offset = (index * row).coerceIn(0, maxScroll)
                    assertEquals(size.height / 2, size.before + index * row + row / 2 - offset)
                }
            }
        }
    }

    @Test fun shortCollectionsAndLargeFontsDontNeedFiveRows() {
        assertEquals(CollectionWindow(0, 0, 0), CollectionWindow.measure(0, 75, 300))
        assertEquals(CollectionWindow(75, 0, 0), CollectionWindow.measure(1, 75, 300))
        assertEquals(CollectionWindow(225, 75, 75), CollectionWindow.measure(2, 75, 300))
        assertEquals(CollectionWindow(180, 52, 53), CollectionWindow.measure(8, 75, 180))
    }

    @Test fun browsingInDescendingOrderDoesNotConsumeOrReorderPlayback() {
        val groups = listOf(listOf("d", "c", "b", "a"), listOf("f", "e"))
        val index = MusicQueue.Index(groups)
        for (mode in MusicQueue.Mode.entries) {
            val queue = MusicQueue(Random(4))
            val reference = MusicQueue(Random(4))
            for (key in listOf("a", "c", "d", "f")) {
                val (group, position) = index.positions.getValue(key)
                assertEquals(key, groups[group][position])
                assertEquals(reference.next(index, key, mode, { 1 }, true),
                    queue.next(index, key, mode, { 1 }, true))
            }
        }
        assertEquals(listOf("d", "c", "b", "a"), index.lists.first())
    }
}
