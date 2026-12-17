package local.bookdoctorc;

/** End an outward fling at the real edge with zero final velocity. */
final class EdgeBrake {
    final int start, end, millis;
    final long began;
    private final double power;

    static boolean needed(int y, int edge, int projected, float speed) {
        long remaining = (long) edge - y;
        return remaining != 0 && Math.signum(remaining) * ((long) projected - edge) > 0
                && Math.abs(remaining) <= Math.abs(speed) * .16f;
    }

    EdgeBrake(int start, int end, float speed, long now) {
        this.start = start;
        this.end = end;
        began = now;
        float seconds = Math.abs((float) end - start) / Math.max(1, Math.abs(speed));
        millis = Math.max(115, Math.min(440, Math.round(2600 * seconds)));
        // Match the passing speed, then ease to a stationary end without crossing it.
        power = Math.max(2, Math.min(4, millis / Math.max(1, seconds * 1000)));
    }

    int at(long now) {
        double left = 1 - Math.min(1, Math.max(0, now - began) / (double) millis);
        return end + (int) Math.round((start - end) * Math.pow(left, power));
    }

    float velocity(long now) {
        double left = 1 - Math.min(1, Math.max(0, now - began) / (double) millis);
        return (float) ((end - start) * power * 1000 / millis * Math.pow(left, power - 1));
    }
}
