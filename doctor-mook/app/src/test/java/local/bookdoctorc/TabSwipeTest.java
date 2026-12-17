package local.bookdoctorc;

import org.junit.Test;
import static org.junit.Assert.*;

public class TabSwipeTest {
    @Test public void adjacentInEveryEnabledOrder() {
        for (int mask = 1; mask <= 7; mask++) {
            int enabled = mask;
            int[] dock = java.util.stream.IntStream.range(0, 5)
                    .filter(i -> i >= 3 || (enabled & (1 << i)) != 0).toArray();
            for (int i = 0; i < dock.length; i++) {
                assertEquals(dock[Math.max(0, i - 1)], TabSwipe.neighbor(dock, dock[i], 4));
                assertEquals(dock[Math.min(i + 1, dock.length - 1)], TabSwipe.neighbor(dock, dock[i], -4));
                assertEquals(dock[i], TabSwipe.neighbor(dock, dock[i], 0));
            }
        }
    }

    @Test public void slopAndDirectionProtectTapsAndScrolling() {
        assertEquals(TabSwipe.Axis.WAIT, TabSwipe.axis(8, -7, 8));
        assertEquals(TabSwipe.Axis.CHILD, TabSwipe.axis(-30, -26, 8));
        assertEquals(TabSwipe.Axis.CHILD, TabSwipe.axis(2, 16, 8));
        assertEquals(TabSwipe.Axis.PAGE, TabSwipe.axis(-24, 6, 8));
    }

    @Test public void releaseOrReverseInBothDirections() {
        for (int sign : new int[]{-1, 1}) {
            assertTrue(TabSwipe.commit(sign * 350, 0, 1000, 520, 8));
            assertFalse(TabSwipe.commit(sign * 150, 0, 1000, 520, 8));
            assertTrue(TabSwipe.commit(sign * 65, sign * 850, 1000, 520, 8));
            assertFalse(TabSwipe.commit(sign * 8, sign * 850, 1000, 520, 8));
            assertFalse(TabSwipe.commit(sign * 500, -sign * 850, 1000, 520, 8));
        }
    }

    @Test public void releaseUsesRemainingDistanceAndSpeed() {
        int slow = TabSwipe.settleMillis(540, 1080, 0);
        assertTrue(TabSwipe.settleMillis(32, 1080, 0) < slow);
        assertTrue(TabSwipe.settleMillis(540, 1080, -6000) < slow);
        assertEquals(slow, TabSwipe.settleMillis(540, 1080, 6000));
    }
}
