package local.bookdoctorc;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class LanPlaybackResidencyTest {
    private final LanPlaybackResidency.Leases leases = new LanPlaybackResidency.Leases();
    private final LanShare.Peer first = new LanShare.Peer("first", "设备A", new byte[32]);
    private final LanShare.Peer second = new LanShare.Peer("second", "设备C", new byte[32]);

    @Test public void renewedPlaybackSurvivesTheFirstExpiryWhileAnUnresponsivePeerTimesOut() {
        leases.update(first, 1, true, 1_000);
        leases.update(first, 1, true, 13_000);

        var current = leases.prune(46_000, peer -> true);
        assertEquals(1, current.count());
        assertEquals(58_000, current.nextExpiry());
        assertEquals(58_000, current.lastExpiry());
        assertEquals(0, leases.prune(58_000, peer -> true).count());
    }

    @Test public void latePauseCannotStopTheReplacementPlaybackSession() {
        leases.update(first, 1, true, 1_000);
        leases.update(first, 2, true, 2_000);
        leases.update(first, 1, false, 3_000);
        assertEquals(1, leases.prune(3_000, peer -> true).count());

        leases.update(first, 2, false, 4_000);
        assertEquals(0, leases.prune(4_000, peer -> true).count());
    }

    @Test public void onePeerPausingKeepsTheOtherAndRevocationClearsIt() {
        leases.update(first, 1, true, 1_000);
        leases.update(second, 1, true, 11_000);
        var both = leases.prune(12_000, peer -> true);
        assertEquals(2, both.count());
        assertEquals(46_000, both.nextExpiry());
        assertEquals(56_000, both.lastExpiry());

        leases.update(first, 1, false, 13_000);
        assertEquals(1, leases.prune(13_000, peer -> true).count());
        assertEquals(0, leases.prune(13_000, peer -> peer == first).count());
    }
}
