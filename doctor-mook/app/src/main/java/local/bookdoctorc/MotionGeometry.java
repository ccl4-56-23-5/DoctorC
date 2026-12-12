package local.bookdoctorc;

/** All coordinates always use the same already-eased position, including on reversal. */
final class MotionGeometry {
    private MotionGeometry() {}

    static int travelTime(int full, float distance, int width) {
        float part = Math.min(1, Math.abs(distance) / Math.max(1, width));
        return Math.max(1, Math.round(full * (float) Math.sqrt(part)));
    }

    static float mix(float start, float end, float p) {
        return start + (end - start) * p;
    }

    // A row starts with captions beside its art. Pass the text under the lower edge
    // of the growing square while each follows a smooth path to the measured layout.
    static float separation(float rowOverlap, float finalGap, float p) {
        if (rowOverlap <= 0 || finalGap <= 0) return 0;
        float remaining = 1 - p;
        return (rowOverlap + finalGap) * remaining * (1 - remaining * remaining * remaining * remaining);
    }

    static float bottomInset(float distance, float bend, float p) {
        return Math.max(0, distance * p - bend * .85f);
    }

    // On a third tap, all partially visible siblings must clear the destination at the same instant.
    static int pageX(float from, float targetStart, int width, boolean selected, float p) {
        float end = selected ? 0 : from <= targetStart ? -width : width;
        return Math.round(mix(from, end, p));
    }

}
