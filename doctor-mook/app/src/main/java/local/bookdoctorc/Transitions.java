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

    static void replace(View list, View anchor, Runnable rebuild) {
        if (!ValueAnimator.areAnimatorsEnabled() || !list.isLaidOut() || !list.isAttachedToWindow()
                || !(list.getParent() instanceof android.view.ViewGroup host)) {
            rebuild.run();
            return;
        }
        ListMorph morph = new ListMorph(list, host, anchor, (ListMorph) list.getTag(R.id.list_reflow));
        rebuild.run();
        list.setTag(R.id.list_reflow, morph);
        morph.begin();
    }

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
