package local.bookdoctorc;

/** Coordinates and opacity always use the same already-eased position, including on reversal. */
final class MotionGeometry {
    private MotionGeometry() {}

    static int travelTime(int full, float distance, int width) {
        float part = Math.min(1, Math.abs(distance) / Math.max(1, width));
        return Math.max(1, Math.round(full * (float) Math.sqrt(part)));
    }

    static float mix(float start, float end, float p) {
        return start + (end - start) * p;
    }

    static float content(float p) {
        return p * p * (3 - 2 * p);
    }

    // On a third tap, all partially visible siblings must clear the destination at the same instant.
    static int pageX(float from, float targetStart, int width, boolean selected, float p) {
        float end = selected ? 0 : from <= targetStart ? -width : width;
        return Math.round(mix(from, end, p));
    }

}
