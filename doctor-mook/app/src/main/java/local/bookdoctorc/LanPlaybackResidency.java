package local.bookdoctorc;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.function.Predicate;

/** Keeps the sender awake between reads while an authenticated receiver is playing. */
final class LanPlaybackResidency implements AutoCloseable {
    static final long LEASE_MS = 45_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LanShare share;
    private final PowerManager.WakeLock wake;
    private final IntConsumer activeChanged;
    private final Leases leases = new Leases();
    private final Runnable expiry = this::refresh;
    private long wakeUntil;
    private int reported;
    private boolean closed;

    LanPlaybackResidency(Context app, LanShare share, IntConsumer activeChanged) {
        this.share = share;
        this.activeChanged = activeChanged;
        PowerManager power = app.getSystemService(PowerManager.class);
        wake = power == null ? null : power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MookDoctorC:lanPlayback");
        if (wake != null) wake.setReferenceCounted(false);
    }

    void receive(LanShare.Peer peer, long session, boolean active) {
        main.post(() -> {
            if (closed || !share.trusted(peer) || active && !share.shareMusic()) return;
            leases.update(peer, session, active, SystemClock.elapsedRealtime());
            refresh();
        });
    }

    void refresh() {
        if (closed) return;
        main.removeCallbacks(expiry);
        long now = SystemClock.elapsedRealtime();
        Leases.State state = leases.prune(now, peer -> share.shareMusic() && share.trusted(peer));
        if (state.count() == 0) {
            release();
        } else {
            if (wake != null && (wakeUntil != state.lastExpiry() || !wake.isHeld())) {
                wake.acquire(state.lastExpiry() - now);
                wakeUntil = state.lastExpiry();
            }
            main.postDelayed(expiry, state.nextExpiry() - now);
        }
        if (reported != state.count()) {
            reported = state.count();
            activeChanged.accept(reported);
        }
    }

    private void release() {
        wakeUntil = 0;
        if (wake != null && wake.isHeld()) wake.release();
    }

    @Override public void close() {
        closed = true;
        main.removeCallbacks(expiry);
        release();
    }

    static final class Leases {
        private record Lease(long session, long expires) {}
        record State(int count, long nextExpiry, long lastExpiry) {}

        private final Map<LanShare.Peer, Lease> playing = new HashMap<>();

        void update(LanShare.Peer peer, long session, boolean active, long now) {
            if (active) {
                playing.put(peer, new Lease(session, now + LEASE_MS));
            } else {
                Lease lease = playing.get(peer);
                if (lease != null && lease.session() == session) playing.remove(peer);
            }
        }

        State prune(long now, Predicate<LanShare.Peer> trusted) {
            playing.entrySet().removeIf(entry -> entry.getValue().expires() <= now || !trusted.test(entry.getKey()));
            long next = Long.MAX_VALUE, last = 0;
            for (Lease lease : playing.values()) {
                next = Math.min(next, lease.expires());
                last = Math.max(last, lease.expires());
            }
            return new State(playing.size(), next, last);
        }
    }
}
