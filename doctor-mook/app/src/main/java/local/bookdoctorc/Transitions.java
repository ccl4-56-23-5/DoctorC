package local.bookdoctorc;

import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.PathInterpolator;

final class Transitions {
    static final PathInterpolator EASE = new PathInterpolator(.22f, .76f, .22f, 1f);
    static final PathInterpolator SPRING_OUT = new PathInterpolator(.18f, .92f, .24f, 1.06f);
    static final PathInterpolator DECELERATE = new PathInterpolator(.16f, .86f, .22f, 1f);

    static final int PANEL_MS = 455;
    static final int TAB_MS = 345;
    static final int LOCAL_MS = 240;
    static final int ANCHORED_MENU_MS = 330;
    static final PathInterpolator OPEN_CLOSE = new PathInterpolator(.38f, 0f, .48f, 1f);

    private Transitions() {}

    static int atRate(int millis) { return Math.round(millis / 1.10f); }

    static float openCloseTime(float progress) {
        if (progress <= 0 || progress >= 1) return Math.max(0, Math.min(1, progress));
        float low = 0, high = 1;
        for (int i = 0; i < 20; i++) {
            float middle = (low + high) / 2;
            if (OPEN_CLOSE.getInterpolation(middle) < progress) low = middle;
            else high = middle;
        }
        return (low + high) / 2;
    }

    /** Keep a visible slice of the outgoing list until its replacement has moved into place. */
    static void replace(View view, int rise, Runnable rebuild) {
        android.graphics.Rect visible = new android.graphics.Rect();
        if (!ValueAnimator.areAnimatorsEnabled() || !view.getLocalVisibleRect(visible)
                || !(view.getParent() instanceof android.view.ViewGroup parent)) {
            rebuild.run();
            return;
        }
        SurfaceCapture old = new SurfaceCapture(view, visible.width(), visible.height(), canvas -> {
            canvas.translate(-visible.left, -visible.top);
            view.draw(canvas);
        });
        android.graphics.Rect from = new android.graphics.Rect(visible);
        from.offset(view.getLeft(), view.getTop() + Math.round(view.getTranslationY()));
        class Previous extends android.graphics.drawable.Drawable implements View.OnAttachStateChangeListener {
            final MotionProgress motion = new MotionProgress(LOCAL_MS, OPEN_CLOSE, this::frame);
            final android.graphics.Rect dst = new android.graphics.Rect();
            final android.graphics.Rect region = new android.graphics.Rect();
            void frame(float p) {
                int cut = Math.round(visible.height() * p);
                region.set(visible.left, visible.top,
                        visible.right, visible.top + cut);
                if (p >= 1) view.setClipBounds(null);
                else view.setClipBounds(region);
                dst.set(from);
                dst.offset(0, -Math.round(rise * p));
                invalidateSelf();
            }
            public void draw(android.graphics.Canvas canvas) {
                int save = canvas.save();
                int seam = from.top + Math.round(from.height() * motion.progress());
                canvas.clipRect(from.left, seam, from.right, from.bottom);
                old.draw(canvas, dst, 255);
                canvas.restoreToCount(save);
            }
            public void setAlpha(int alpha) {}
            public void setColorFilter(android.graphics.ColorFilter filter) {}
            public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
            public void onViewAttachedToWindow(View v) {}
            public void onViewDetachedFromWindow(View v) { finish(); }
            void finish() {
                motion.stop();
                parent.getOverlay().remove(this);
                view.removeOnAttachStateChangeListener(this);
                old.release();
                if (swaps.remove(view) != null) {
                    view.setClipBounds(null);
                }
            }
        }
        Previous previous = new Previous();
        Runnable cancel = swaps.remove(view);
        if (cancel != null) cancel.run();
        rebuild.run();
        previous.setBounds(0, 0, parent.getWidth(), parent.getHeight());
        parent.getOverlay().add(previous);
        view.addOnAttachStateChangeListener(previous);
        swaps.put(view, previous::finish);
        previous.motion.move(1, previous::finish);
    }

    private static final java.util.Map<View, Runnable> swaps = new java.util.WeakHashMap<>();

    static void attachPress(View view) { attachPress(view, .97f); }

    // Scale is independent of the page animator. Cancelling a press must never freeze an entrance.
    static void attachPress(View view, float pressedScale) {
        MotionProgress press = new MotionProgress(165, Transitions.OPEN_CLOSE, progress -> {
            float scale = 1f - (1f - pressedScale) * progress;
            view.setScaleX(scale);
            view.setScaleY(scale);
        });
        view.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    if (v.isEnabled() && ValueAnimator.areAnimatorsEnabled()) press.move(1, null);
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (event.getX() < 0 || event.getY() < 0 || event.getX() > v.getWidth() || event.getY() > v.getHeight())
                        press.move(0, null);
                }
                case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> press.move(0, null);
            }
            return false;
        });
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { press.stop(); press.set(0); }
        });
    }
}
