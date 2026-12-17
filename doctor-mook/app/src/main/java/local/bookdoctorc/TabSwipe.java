package local.bookdoctorc;

/** All offsets are finger travel, positive toward the previous visible tab. */
final class TabSwipe {
    private TabSwipe() {}

    static int neighbor(int[] tabs, int current, float offset) {
        for (int i = 0; i < tabs.length; i++) {
            if (tabs[i] != current) continue;
            int next = i - (int) Math.signum(offset);
            if (next >= 0 && next < tabs.length) return tabs[next];
            break;
        }
        return current;
    }

    enum Axis { WAIT, PAGE, CHILD }

    static Axis axis(float dx, float dy, int slop) {
        if (Math.max(Math.abs(dx), Math.abs(dy)) <= slop) return Axis.WAIT;
        return Math.abs(dx) > 1.35f * Math.abs(dy) ? Axis.PAGE : Axis.CHILD;
    }

    static boolean commit(float offset, float velocity, float width, float minFling, int slop) {
        if (width <= 0 || offset == 0) return false;
        float directed = velocity * Math.signum(offset);
        if (directed <= -minFling) return false;
        return Math.abs(offset) >= width * .30f ||
                (directed >= minFling && Math.abs(offset) >= slop * 2);
    }

    static int settleMillis(float distance, float width, float velocity) {
        float fraction = Math.min(1, Math.abs(distance) / Math.max(width, 1));
        float speed = distance * velocity < 0 ? Math.abs(velocity) / Math.max(width, 1) : 0;
        float time = (125 + 320 * (float) Math.sqrt(fraction)) / (1 + .18f * speed);
        return Math.round(Math.max(105, time));
    }

    static float settle(float progress, float slope) {
        float t = Math.min(1, Math.max(0, progress));
        // Cubic Hermite with a bounded initial derivative and a stationary endpoint.
        return t * (slope + t * (3 - 2 * slope + t * (slope - 2)));
    }
}
