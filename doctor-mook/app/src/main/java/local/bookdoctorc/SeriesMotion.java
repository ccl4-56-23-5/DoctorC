package local.bookdoctorc;

/** One clock, with the heading pulling each successive poster row behind it. */
final class SeriesMotion {
    static final int LAST_LAYER = 4;
    static final int DURATION = 350;
    static final int LAG = 38;
    static final int DRAG = 23;
    static final int TOTAL = DURATION + LAST_LAYER * (LAG + DRAG);
    static final float OFFSCREEN = 1.045f;

    static int layer(int y, int pitch) {
        return 1 + Math.min(LAST_LAYER - 1, Math.max(0, Math.round(y / (float)Math.max(1, pitch))));
    }

    static float position(float from, float to, int layer, float elapsed) {
        float t = (elapsed - layer * LAG) / (DURATION + layer * DRAG);
        if (t <= 0 || from == to) return from;
        if (t >= 1) return to;
        // Under-damped step with a visible first rebound, then settle at exactly zero.
        double wave = Math.exp(-6.4 * t) * (Math.cos(7.6 * t) + 6.4 / 7.6 * Math.sin(7.6 * t));
        float tail = Math.min(1f, (1f - t) * 4f);
        float remaining = (float)wave * tail * tail * (3 - 2 * tail);
        return to + (from - to) * remaining;
    }
}
