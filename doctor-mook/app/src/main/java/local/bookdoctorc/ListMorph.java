package local.bookdoctorc;

import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.*;
import java.util.LinkedHashMap;
import java.util.Map;
import static local.bookdoctorc.MotionGeometry.mix;

/** Reflow retained covers, titles and rows in parent coordinates. Draw only live
 * views, including any departing rows, until their geometry has settled. */
final class ListMorph extends Drawable implements View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    private record Item(View view, RectF box) {}
    private final ViewGroup host;
    private final View list;
    private final Map<Object, Item> previous = new LinkedHashMap<>(), next = new LinkedHashMap<>();
    private final RectF origin = new RectF(), rect = new RectF();
    private final int[] point = new int[2];
    private final MotionProgress motion = new MotionProgress(Transitions.ANCHORED_MENU_MS,
            Transitions.OPEN_CLOSE, p -> invalidateSelf());
    private boolean prepared, closed;

    ListMorph(View list, ViewGroup host, View anchor, ListMorph prior) {
        this.list = list;
        this.host = host;
        RectF at = locate(anchor);
        origin.set(at.centerX(), at.centerY(), at.centerX(), at.centerY());
        if (prior == null) collect(list, previous);
        else {
            prior.current(previous);
            prior.finish();
        }
    }

    private RectF locate(View view) {
        host.getLocationInWindow(point);
        int x = point[0], y = point[1];
        view.getLocationInWindow(point);
        float l = point[0] - x, t = point[1] - y;
        return new RectF(l, t, l + view.getWidth(), t + view.getHeight());
    }

    private void collect(View view, Map<Object, Item> into) {
        if (view.getVisibility() != View.VISIBLE || view.getHeight() <= 0) return;
        Object key = view.getTag(R.id.motion_key);
        if (key == null && view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), into);
        } else if (key != null || view instanceof android.widget.TextView || view.getBackground() != null) {
            into.put(key == null ? view : key, new Item(view, locate(view)));
        }
    }

    void begin() {
        list.setAlpha(0);
        list.addOnAttachStateChangeListener(this);
        host.getOverlay().add(this);
        host.getViewTreeObserver().addOnPreDrawListener(this);
    }

    @Override public boolean onPreDraw() {
        host.getViewTreeObserver().removeOnPreDrawListener(this);
        if (closed) return true;
        setBounds(0, 0, host.getWidth(), host.getHeight());
        collect(list, next);
        prepared = true;
        motion.move(1, this::finish);
        return true;
    }

    private RectF interpolate(Item old, Item now, float p) {
        RectF a = old == null ? origin : old.box, b = now == null ? origin : now.box;
        rect.set(mix(a.left, b.left, p), mix(a.top, b.top, p), mix(a.right, b.right, p), mix(a.bottom, b.bottom, p));
        return rect;
    }

    private void current(Map<Object, Item> into) {
        if (!prepared) { into.putAll(previous); return; }
        float p = motion.progress();
        previous.forEach((key, item) -> {
            if (!next.containsKey(key)) into.put(key, new Item(item.view, new RectF(interpolate(item, null, p))));
        });
        next.forEach((key, item) -> into.put(key, new Item(item.view, new RectF(interpolate(previous.get(key), item, p)))));
    }

    private void drawItem(Canvas canvas, Item old, Item now) {
        RectF box = interpolate(old, now, motion.progress());
        View view = now == null ? old.view : now.view;
        if (box.isEmpty() || view.getWidth() <= 0 || view.getHeight() <= 0
                || canvas.quickReject(box, Canvas.EdgeType.AA)) return;
        int saved = canvas.save();
        canvas.clipRect(box);
        canvas.translate(box.left, box.top);
        float sx = box.width() / view.getWidth(), sy = box.height() / view.getHeight();
        canvas.scale(view instanceof android.widget.TextView ? sy : sx, sy);
        view.draw(canvas);
        canvas.restoreToCount(saved);
    }

    @Override public void draw(Canvas canvas) {
        for (var entry : previous.entrySet()) if (!next.containsKey(entry.getKey()))
            drawItem(canvas, entry.getValue(), null);
        for (var entry : next.entrySet()) drawItem(canvas, previous.get(entry.getKey()), entry.getValue());
    }

    private void finish() {
        if (closed) return;
        closed = true;
        motion.stop();
        host.getViewTreeObserver().removeOnPreDrawListener(this);
        host.getOverlay().remove(this);
        list.removeOnAttachStateChangeListener(this);
        list.setAlpha(1);
        list.setTag(R.id.list_reflow, null);
    }

    @Override public void onViewDetachedFromWindow(View view) { finish(); }
    @Override public void onViewAttachedToWindow(View view) {}
    @Override public void setAlpha(int alpha) {}
    @Override public void setColorFilter(ColorFilter filter) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
