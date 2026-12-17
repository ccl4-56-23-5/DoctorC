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
        float time = 100 + 250 * (float) Math.sqrt(fraction);
        if (distance * velocity < 0) time = Math.min(time, 2200 * Math.abs(distance / velocity));
        return Math.round(Math.max(90, time));
    }
}
