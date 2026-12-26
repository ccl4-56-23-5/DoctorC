package local.bookdoctorc;

/** The two mirrored cubics of the approved preview, measured from the virtual corner. */
final class CardGeometry {
    static final int RADIUS_DP = 62;
    static final float SCALE = 1.528665f;
    static final float HANDLE = .62f, INNER = .38f, MID = INNER / 2;
    // Video keeps its original nominal radius even as its outer frame changes size.
    static final int VIDEO_RADIUS_DP = 18;
    static float videoExtent(float radius) { return radius * SCALE; }
    static float extent(float nominal, float width, float height) {
        // Scale with the measured short side. Ease into the nominal limit without
        // a change of slope when a window is resized across the threshold.
        float side = Math.min(width,height);
        if (side <= 0 || nominal <= 0) return 0;
        float limit = nominal*SCALE;
        float proportional = side*(62f/402f)*SCALE;
        float knee = limit*.8f;
        if (proportional <= knee) return proportional;
        if (proportional >= limit*1.2f) return limit;
        float remaining = limit*1.2f-proportional;
        return limit-remaining*remaining/(.8f*limit);
    }
}
