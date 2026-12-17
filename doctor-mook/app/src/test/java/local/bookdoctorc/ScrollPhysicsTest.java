package local.bookdoctorc;

import org.junit.Test;
import static org.junit.Assert.*;

public class ScrollPhysicsTest {
    @Test public void clampBothEndsWithoutDrawingAnOffset() {
        assertEquals(0, GentleEdge.bounded(-2500, 1000));
        assertEquals(1000, GentleEdge.bounded(7300, 1000));
        assertEquals(0, GentleEdge.bounded(20, -10));
        assertEquals(420, GentleEdge.bounded(420, 1000));
    }

    @Test public void aMovingBottomCannotPullBackToTheFormerBoundary() {
        int previous = 800;
        for (int position : new int[]{920, 1000, 1130, 1320, 1190, 1050, 1000}) {
            int y = GentleEdge.advance(previous, position, 1640, 1);
            assertTrue(y >= previous);
            previous = y;
        }
        assertEquals(1320, previous);
        assertEquals(75, GentleEdge.advance(75, 157, 1000, -1));
    }

    @Test public void slowBeforeTheEdgeOnlyIfMomentumWouldCrossIt() {
        assertFalse(EdgeBrake.needed(750, 1000, 900, 2100));
        assertFalse(EdgeBrake.needed(320, 1000, 1300, 2000));
        assertTrue(EdgeBrake.needed(750, 1000, 1300, 2000));
        assertTrue(EdgeBrake.needed(250, 0, -300, 2000));
        assertFalse(EdgeBrake.needed(0, 0, -300, 2000));
    }

    @Test public void bothDirectionsSlowToRestWithoutOvershoot() {
        for (int sign : new int[]{-1, 1}) {
            for (float speed : new float[]{1500, 3500, 18000}) {
                EdgeBrake brake = new EdgeBrake(500, 500 + sign * 180, speed, 1500);
                int previous = brake.start;
                float v = Math.abs(brake.velocity(1500));
                for (int i = 1; i <= brake.millis + 20; i++) {
                    int y = brake.at(1500 + i);
                    assertTrue(sign * (y - previous) >= 0);
                    assertTrue(sign * (brake.end - y) >= 0);
                    assertTrue(Math.abs(brake.velocity(1500 + i)) <= v);
                    previous = y;
                    v = Math.abs(brake.velocity(1500 + i));
                }
                assertEquals(brake.end, previous);
                assertEquals(0f, v, 0f);
            }
        }
    }

    @Test public void fastPageReleaseArrivesSoonerAndNeverOvershoots() {
        assertTrue(TabSwipe.settleMillis(-420, 900, 4500) < TabSwipe.settleMillis(-420, 900, 450));
        for (float slope : new float[]{1, 1.5f, 2, 2.5f, 3}) {
            float previous = 0;
            for (int i = 0; i <= 100; i++) {
                float p = TabSwipe.settle(i / 100f, slope);
                assertTrue(p >= previous && p <= 1);
                previous = p;
            }
            assertEquals(1f, previous, 0f);
            assertTrue(1 - TabSwipe.settle(.99f, slope) < .001f);
        }
    }
}
