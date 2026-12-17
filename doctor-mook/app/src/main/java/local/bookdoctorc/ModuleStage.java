package local.bookdoctorc;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Insets;
import android.os.Build;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.SeekBar;

/** Only the home pages live in this stage. The dock, reader and player own their own touches. */
abstract class ModuleStage extends FrameLayout {
    private final int slop, maxSpeed, edge;
    private final float flingSpeed;
    private VelocityTracker speed;
    private boolean tracking, dragging;
    private float downX, downY, start;

    ModuleStage(Context context) {
        super(context);
        ViewConfiguration config = ViewConfiguration.get(context);
        float density = getResources().getDisplayMetrics().density;
        slop = config.getScaledTouchSlop();
        maxSpeed = config.getScaledMaximumFlingVelocity();
        flingSpeed = Math.max(config.getScaledMinimumFlingVelocity(), 520f * density);
        edge = Math.round(20 * density);
    }

    abstract boolean moving();
    abstract boolean canSwipe();
    abstract float beginDrag();
    abstract void drag(float offset);
    abstract void settle(boolean commit, float velocity);

    boolean dragging() { return dragging; }

    private boolean atEdge(float x) {
        int left = edge, right = edge;
        WindowInsets insets = getRootWindowInsets();
        if (Build.VERSION.SDK_INT >= 30 && insets != null) {
            Insets gestures = insets.getInsets(WindowInsets.Type.systemGestures());
            left = Math.max(left, gestures.left);
            right = Math.max(right, gestures.right);
        }
        return x < left || x > getWidth() - right;
    }

    // Check only the touched branch. A rail that fits completely need not block a page swipe.
    private static boolean ownsHorizontal(View view, float x, float y) {
        if (view instanceof SeekBar) return true;
        if (view instanceof HorizontalScrollView &&
                (view.canScrollHorizontally(-1) || view.canScrollHorizontally(1))) return true;
        if (view instanceof ViewGroup group) {
            for (int i = group.getChildCount() - 1; i >= 0; --i) {
                View child = group.getChildAt(i);
                if (child.getVisibility() != VISIBLE) continue;
                float cx = x + group.getScrollX() - child.getX();
                float cy = y + group.getScrollY() - child.getY();
                if (cx >= 0 && cx < child.getWidth() && cy >= 0 && cy < child.getHeight()
                        && ownsHorizontal(child, cx, cy)) return true;
            }
        }
        return false;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                reset();
                downX = event.getX();
                downY = event.getY();
                tracking = canSwipe() && !atEdge(downX) && !ownsHorizontal(this, downX, downY);
                if (tracking) {
                    speed = VelocityTracker.obtain();
                    speed.addMovement(event);
                }
                return moving();
            }
            case MotionEvent.ACTION_MOVE -> { return move(event); }
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP -> reset();
        }
        return false;
    }

    private boolean move(MotionEvent event) {
        if (!tracking) return false;
        if (event.getPointerCount() != 1 || !canSwipe()) {
            cancelDrag();
            return false;
        }
        speed.addMovement(event);
        float dx = event.getX() - downX;
        if (!dragging) {
            TabSwipe.Axis axis = TabSwipe.axis(dx, event.getY() - downY, slop);
            if (axis == TabSwipe.Axis.CHILD) reset();
            if (axis != TabSwipe.Axis.PAGE) return false;
            dragging = true;
            start = beginDrag();
        }
        drag(offset(dx));
        return true;
    }

    private float offset(float dx) {
        return start + Math.copySign(Math.max(0, Math.abs(dx) - slop), dx);
    }

    @SuppressLint("ClickableViewAccessibility") // Taps stay with children. This surface only handles pans.
    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> { return tracking || moving(); }
            case MotionEvent.ACTION_MOVE -> move(event);
            case MotionEvent.ACTION_UP -> {
                if (dragging && canSwipe()) {
                    speed.addMovement(event);
                    speed.computeCurrentVelocity(1000, maxSpeed);
                    float velocity = speed.getXVelocity();
                    float offset = offset(event.getX() - downX);
                    drag(offset);
                    reset();
                    settle(TabSwipe.commit(offset, velocity, getWidth(), flingSpeed, slop), velocity);
                } else cancelDrag();
            }
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelDrag();
        }
        return true;
    }

    @Override public void requestDisallowInterceptTouchEvent(boolean disallow) {
        if (disallow && !dragging) reset();
        super.requestDisallowInterceptTouchEvent(disallow);
    }

    void cancelDrag() {
        boolean wasDragging = dragging;
        reset();
        if (wasDragging) settle(false, 0);
    }

    void reset() {
        tracking = dragging = false;
        if (speed != null) speed.recycle();
        speed = null;
    }
}
