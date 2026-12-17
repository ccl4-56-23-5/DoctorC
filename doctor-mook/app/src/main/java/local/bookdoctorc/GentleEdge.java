package local.bookdoctorc;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.AnimationUtils;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Scroller;

/** Stop at the live content edge. Neither touch nor momentum has a spring-back phase. */
final class GentleEdge {
    private GentleEdge() {}

    static int bounded(int y, int end) {
        return Math.max(0, Math.min(y, end));
    }

    static int advance(int current, int candidate, int end, int direction) {
        int next = direction > 0 ? Math.max(candidate, current) : Math.min(candidate, current);
        return bounded(next, end);
    }

    static class Scroll extends ScrollView {
        private final Scroller glide;
        private int direction;
        private EdgeBrake brake;
        private boolean interceptStop;

        Scroll(Context context) {
            super(context);
            setOverScrollMode(View.OVER_SCROLL_NEVER);
            glide = new Scroller(context, null, false);
        }

        private int limit() {
            return getChildCount() == 0 ? 0 : Math.max(0, getChildAt(0).getHeight()
                    + getPaddingTop() + getPaddingBottom() - getHeight());
        }

        public boolean isCoasting() { return brake != null || glide != null && !glide.isFinished(); }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                interceptStop = isCoasting();
                stopGlide();
            }
            try { return super.dispatchTouchEvent(e); }
            finally { interceptStop = false; }
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            return super.onInterceptTouchEvent(e) || interceptStop;
        }

        private void stopGlide() {
            brake = null;
            glide.forceFinished(true);
        }

        @Override public void fling(int velocityY) {
            stopGlide();
            if (velocityY == 0 || getChildCount() == 0) return;
            direction = Integer.signum(velocityY);
            // The native ScrollView can spring back to the old bottom after the next batch
            // has already become visible. Use platform inertia without overfling, and
            // check the current range every frame instead of capturing the old height.
            glide.fling(0, getScrollY(), 0, velocityY, 0, 0, Integer.MIN_VALUE, Integer.MAX_VALUE);
            considerEdge(limit(), Math.abs((float) velocityY), AnimationUtils.currentAnimationTimeMillis());
            postInvalidateOnAnimation();
        }

        private void considerEdge(int limit, float speed, long now) {
            int edge = direction > 0 ? limit : 0;
            if (EdgeBrake.needed(getScrollY(), edge, glide.getFinalY(), speed)) {
                brake = new EdgeBrake(getScrollY(), edge, speed, now);
                glide.forceFinished(true);
            }
        }

        @Override public void computeScroll() {
            if (!isCoasting()) {
                super.computeScroll(); // keyboard, accessibility and smoothScrollTo
                return;
            }
            long now = AnimationUtils.currentAnimationTimeMillis();
            int end = limit();
            if (brake != null && direction > 0 && end > brake.end) {
                // The music list appended rows while slowing. Continue at the remaining speed.
                fling(Math.round(brake.velocity(now)));
                return;
            }
            if (brake == null) {
                if (!glide.computeScrollOffset()) return;
                considerEdge(end, glide.getCurrVelocity(), now);
            }
            int next = brake != null ? brake.at(now) : glide.getCurrY();
            int y = advance(getScrollY(), next, end, direction);
            scrollTo(getScrollX(), y);
            if (direction > 0 ? y >= end : y <= 0) stopGlide();
            if (isCoasting()) postInvalidateOnAnimation();
        }

        @Override protected void onOverScrolled(int x, int y, boolean cx, boolean cy) {
            int next = bounded(y, limit());
            super.onOverScrolled(x, next, cx, cy || next != y);
        }

        @Override protected boolean overScrollBy(int dx, int dy, int x, int y, int rx, int ry,
                                                  int mx, int my, boolean touch) {
            return super.overScrollBy(dx, dy, x, y, rx, ry, 0, 0, touch);
        }

        @Override protected void onDetachedFromWindow() {
            stopGlide();
            super.onDetachedFromWindow();
        }
    }

    static final class Rows extends ListView {
        Rows(Context context) {
            super(context);
            setOverScrollMode(View.OVER_SCROLL_NEVER);
        }
        @Override protected boolean overScrollBy(int dx, int dy, int x, int y, int rx, int ry,
                                                  int mx, int my, boolean touch) {
            return super.overScrollBy(dx, dy, x, y, rx, ry, 0, 0, touch);
        }
    }
}
