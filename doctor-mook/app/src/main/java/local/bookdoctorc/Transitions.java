package local.bookdoctorc;

import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;

final class Transitions {
    static final PathInterpolator EASE = new PathInterpolator(.22f, .76f, .22f, 1f);
    static final PathInterpolator SPRING_OUT = new PathInterpolator(.18f, .92f, .24f, 1.06f);
    static final PathInterpolator DECELERATE = new PathInterpolator(.16f, .86f, .22f, 1f);

    static final int PANEL_MS = 560;
    static final int TAB_MS = 410;
    static final int LOCAL_MS = 240;
    static final int ANCHORED_MENU_MS = 380;
    static final PathInterpolator OPEN_CLOSE = new PathInterpolator(.42f, 0f, .58f, 1f);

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

    static void arrive(View view, float displacement) {
        view.animate().cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setAlpha(1);
            view.setTranslationX(0);
            return;
        }
        view.setAlpha(0);
        view.setTranslationX(displacement);
        view.animate().alpha(1).translationX(0).setDuration(atRate(LOCAL_MS)).setInterpolator(EASE).start();
    }

    /** Subtle upward settle + fade for fresh content swaps without blocking touches. */
    static void settle(View view, float risePx) {
        view.animate().cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setAlpha(1);
            view.setTranslationY(0);
            return;
        }
        view.setAlpha(0f);
        view.setTranslationY(risePx);
        view.animate().alpha(1f).translationY(0f)
                .setDuration(atRate(230)).setInterpolator(DECELERATE).start();
    }

    /** Spring-like reveal for pairing codes, status badges, and dynamic highlights. */
    static void pulseReveal(View view) {
        view.animate().cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setAlpha(1f);
            view.setScaleX(1f);
            view.setScaleY(1f);
            return;
        }
        view.setAlpha(0f);
        view.setScaleX(0.94f);
        view.setScaleY(0.94f);
        view.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(atRate(260)).setInterpolator(SPRING_OUT).start();
    }

    /** Gentle staggered entrance for top-level cards or list items. */
    static void staggerIn(ViewGroup container, float risePx, int maxItems) {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        int count = Math.min(container.getChildCount(), maxItems);
        int duration = atRate(240);
        for (int i = 0; i < count; i++) {
            View child = container.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getHeight() == 0 && child.getLayoutParams() != null && child.getLayoutParams().height <= 4) {
                continue;
            }
            child.animate().cancel();
            child.setAlpha(0f);
            child.setTranslationY(risePx);
            child.animate().alpha(1f).translationY(0f)
                    .setStartDelay(i * 22L)
                    .setDuration(duration)
                    .setInterpolator(DECELERATE)
                    .start();
        }
    }

    /** Non-intrusive tactile press micro-interaction for cards, pills, and icon buttons. */
    static void attachPress(View view) {
        attachPress(view, 0.965f);
    }

    static void attachPress(View view, float pressedScale) {
        view.setOnTouchListener((v, event) -> {
            if (!v.isEnabled() || !ValueAnimator.areAnimatorsEnabled()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.animate().cancel();
                v.animate().scaleX(pressedScale).scaleY(pressedScale)
                        .setDuration(90).setInterpolator(EASE).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().cancel();
                v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(210).setInterpolator(SPRING_OUT).start();
            }
            return false;
        });
    }
}
