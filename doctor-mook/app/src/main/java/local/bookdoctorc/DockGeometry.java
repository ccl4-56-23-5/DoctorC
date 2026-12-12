package local.bookdoctorc;

/** Interpolate measured tab edges so touch and drawing agree after rounding, reordering and RTL layout. */
final class DockGeometry {
    private float[] centers = new float[0];
    private float[] widths = new float[0];
    private int count;

    void reset(int size) {
        count = size;
        if (centers.length < size) {
            centers = new float[size];
            widths = new float[size];
        }
    }
    void cell(int index, float left, float right) {
        centers[index] = (left + right) * .5f;
        widths[index] = right - left;
    }
    float at(float x) {
        if (count < 2) return 0;
        float sign = centers[0] <= centers[count - 1] ? 1 : -1;
        if (sign * (x - centers[0]) <= 0) return 0;
        for (int i = 1; i < count; i++) {
            if (sign * (x - centers[i]) <= 0) {
                float gap = centers[i] - centers[i-1];
                return gap == 0 ? i : i - 1 + (x - centers[i-1]) / gap;
            }
        }
        return count - 1;
    }
    float center(float value) { return interpolate(centers, value); }
    float width(float value) { return interpolate(widths, value); }
    private float interpolate(float[] values, float value) {
        if (count == 0) return 0;
        float index = Math.max(0, Math.min(count - 1, value));
        int left = (int) index;
        return values[left] + (values[Math.min(count - 1, left + 1)] - values[left]) * (index - left);
    }
}
