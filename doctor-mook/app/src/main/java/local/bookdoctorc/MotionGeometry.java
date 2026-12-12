package local.bookdoctorc;

/** All coordinates always use the same already-eased position, including on reversal. */
final class MotionGeometry {
    private MotionGeometry() {}

    static float pageEnd(int layerIndex, int selected, float visible) {
        return layerIndex == selected ? 1 : layerIndex > selected ? 0 : visible;
    }

    static int centeredScroll(int rowTop, int rowHeight, int viewport, int reserved, int maxScroll) {
        int usable = Math.max(rowHeight, viewport - Math.max(0, reserved));
        return Math.max(0, Math.min(maxScroll, rowTop - (usable - rowHeight) / 2));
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
}
