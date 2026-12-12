package local.bookdoctorc;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
import android.widget.FrameLayout;
import java.util.IdentityHashMap;
import static local.bookdoctorc.MotionGeometry.mix;

/** Keep the actual stack in draw order until the new sheet covers it. Re-selecting
 * a lower sheet collapses only the sheets above it, from their current outlines. */
class PageMorph extends FrameLayout {
    private static final class Layer {
        final RectF from = new RectF();
        float start, end, progress;
    }

    private final IdentityHashMap<View, Layer> layers = new IdentityHashMap<>();
    private final RectF bounds = new RectF();
    private final Path clip = new Path();
    private final int[] xy = new int[2];
    private final float corner;
    private final boolean header;
    private int paper;

    PageMorph(Context context) { this(context, false); }

    PageMorph(Context context, boolean header) {
        super(context);
        this.header = header;
        corner = 22 * getResources().getDisplayMetrics().density;
    }

    void prepare(View target, View anchor, int surface) {
        paper = surface;
        int selected = indexOfChild(target);
        for (int i = 0; i < getChildCount(); i++) {
            View page = getChildAt(i);
            Layer layer = layers.get(page);
            if (layer == null) {
                layer = new Layer();
                layer.progress = i == selected ? 0 : 1;
                getLocationInWindow(xy);
                int x = xy[0], y = xy[1];
                anchor.getLocationInWindow(xy);
                float left = xy[0] - x;
                float top = header ? 0 : xy[1] - y;
                layer.from.set(left, top, left + anchor.getWidth(), top + anchor.getHeight());
                layers.put(page, layer);
            }
            layer.start = layer.progress;
            layer.end = MotionGeometry.pageEnd(i, selected, layer.start);
        }
        invalidate();
    }

    void frame(float p) {
        for (Layer layer : layers.values()) layer.progress = mix(layer.start, layer.end, p);
        invalidate();
    }

    void settle() {
        layers.clear();
        invalidate();
    }

    @Override protected boolean drawChild(Canvas c, View page, long time) {
        Layer layer = layers.get(page);
        if (layer == null || layer.progress >= 1) return super.drawChild(c, page, time);
        float p = layer.progress;
        if (p <= 0 || page.getWidth() == 0 || page.getHeight() == 0) return false;
        RectF from = layer.from;
        bounds.set(mix(from.left, 0, p), mix(from.top, 0, p),
                mix(from.right, getWidth(), p), mix(from.bottom, getHeight(), p));
        float r = Math.min(corner, from.height() / 2) * (1 - p);
        int save = c.save();
        clip.rewind();
        clip.addRoundRect(bounds, r, r, Path.Direction.CW);
        c.clipPath(clip);
        c.drawColor(paper);
        float scale = Math.min(bounds.width() / page.getWidth(), bounds.height() / page.getHeight());
        c.translate(bounds.centerX() - page.getWidth() * scale / 2, bounds.top);
        c.scale(scale, scale);
        boolean more = super.drawChild(c, page, time);
        c.restoreToCount(save);
        return more;
    }
}
