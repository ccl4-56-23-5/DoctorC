package local.bookdoctorc;

/** The two mirrored cubics of the approved preview, measured from the virtual corner. */
final class CardGeometry {
    static final int RADIUS_DP = 62;
    static final float SCALE = 1.528665f;
    static final float HANDLE = .62f, INNER = .38f, MID = INNER / 2;
    static float extent(float nominal, float width, float height) {
        return Math.max(0, Math.min(nominal*SCALE, .5f*Math.min(width,height)));
    }
}
