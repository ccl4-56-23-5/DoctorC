package local.bookdoctorc;

import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One full-window clip carries the actual control, destination and scrim in both directions. */
final class PanelFlight extends FrameLayout {
    final MotionProgress motion;
    private final View panel, source, dim;
    private final Supplier<Rect> sourceBounds;
    private final float sourceAlpha, sourceRadius, targetRadius;
    private final int fallbackColor;
    private final Consumer<Float> onFrame;
    private final ContentMorph shared;
    private final Rect origin;
    private final RectF moving = new RectF();
    private final RectF discDestination = new RectF(), discFrame = new RectF();
    private final int[] deckWindow = new int[2];
    private final Path outline = new Path();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final int[] window = new int[2];
    private OnLayoutChangeListener pendingLayout;
    private final TurntableDeck deck;
    private final PlayerMorph player;
    private int anchorMargin = -1;
    private final float[] displayCorners=new float[8];
    boolean fromMini(){
        return source!=null && source.getTag(R.id.track_parts) instanceof PlayerMorph.Row row && row.mini();
    }
    private void miniOutline(float p){
        float start=Math.min(origin.width(),origin.height())*.5f;
        float cap=Math.min(moving.width(),moving.height())*.5f;
        float fallback=Math.min(Math.min(getWidth(),getHeight())*.14f,56*getResources().getDisplayMetrics().density);
        android.view.WindowInsets insets=getRootWindowInsets();
        for(int i=0;i<4;i++){
            float end=0;
            if(android.os.Build.VERSION.SDK_INT>=31 && insets!=null){
                android.view.RoundedCorner corner=insets.getRoundedCorner(switch(i){
                    case 0->android.view.RoundedCorner.POSITION_TOP_LEFT;
                    case 1->android.view.RoundedCorner.POSITION_TOP_RIGHT;
                    case 2->android.view.RoundedCorner.POSITION_BOTTOM_RIGHT;
                    default->android.view.RoundedCorner.POSITION_BOTTOM_LEFT;
                });
                if(corner!=null)end=corner.getRadius();
            }
            // On square displays only relax the contour once it reaches the window.
            float target=end>0?end:fallback*Math.min(1f,(1f-p)*30f);
            float r=Math.min(cap,mix(start,target,p));
            displayCorners[i*2]=displayCorners[i*2+1]=r;
        }
        outline.addRoundRect(moving,displayCorners,Path.Direction.CW);
    }

    void placeNearAnchor(int margin) { anchorMargin = margin; }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (anchorMargin < 0 || source == null) return;
        refreshOrigin();
        getLocationInWindow(window);
        int w = panel.getMeasuredWidth(), h = panel.getMeasuredHeight();
        int x = Math.max(anchorMargin, Math.min(getWidth() - anchorMargin - w, origin.centerX() - window[0] - w / 2));
        int y = Math.max(anchorMargin, Math.min(getHeight() - anchorMargin - h, origin.centerY() - window[1] - h / 2));
        panel.layout(x, y, x + w, y + h);
    }

    private void refreshOrigin() {
        if (source == null) return;
        Rect measured = sourceBounds.get();
        if (!measured.isEmpty()) origin.set(measured);
    }


    PanelFlight(ShelfUi ui, View panel, LayoutParams placement, View dim, View anchor,
                     Supplier<Rect> sourceBounds, float sourceRadius, float targetRadius, int fallbackColor,
                     int duration, Consumer<Float> onFrame, TurntableDeck playerDeck) {
        super(ui.context);
        this.panel = panel;
        this.dim = dim;
        this.sourceBounds = sourceBounds;
        this.sourceRadius = sourceRadius;
        this.targetRadius = targetRadius;
        this.fallbackColor = fallbackColor;
        this.onFrame = onFrame;
        setClickable(true);
        setOutlineProvider(null);
        if (dim != null) addView(dim, new LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH));
        addView(panel, placement);
        origin = sourceBounds == null ? new Rect() : new Rect(sourceBounds.get());
        source = origin.isEmpty() ? null : anchor;
        deck = source instanceof VinylFace ? playerDeck : null;
        sourceAlpha = source == null ? 1 : source.getAlpha();
        player = source != null && source.getTag(R.id.track_parts) instanceof PlayerMorph.Row row
                && panel.getTag(R.id.player_parts) instanceof PlayerMorph.Player parts
                ? new PlayerMorph(row, parts) : null;
        shared = source != null && deck == null && player == null ? new ContentMorph(source, panel) : null;
        motion = new MotionProgress(duration, Transitions.OPEN_CLOSE, this::frame);
    }

    void move(float target, Runnable finish) {
        stop();
        if (getWidth() == 0 || panel.getWidth() == 0) {
            pendingLayout = (view, l, t, r, b, ol, ot, or, ob) -> move(target, finish);
            addOnLayoutChangeListener(pendingLayout);
            return;
        }
        refreshOrigin();
        motion.move(target, finish);
    }

    void stop() {
        if (pendingLayout != null) {
            removeOnLayoutChangeListener(pendingLayout);
            pendingLayout = null;
        }
        motion.stop();
    }

    private void frame(float fraction) {
        if (source != null) {
            if (fraction < 1) refreshOrigin();
            source.setAlpha(fraction > 0 ? 0 : sourceAlpha);
        }
        if (shared != null) shared.travelling(fraction > 0 && fraction < 1);
        if (deck != null) deck.flightProgress(fraction);
        if (dim != null) dim.setAlpha(fraction);
        if (onFrame != null) onFrame.accept(fraction);
        invalidate();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        float fraction = motion.progress();
        if (fraction <= 0 || panel.getWidth() <= 0 || panel.getHeight() <= 0) return;
        long time = getDrawingTime();
        if (dim != null) drawChild(canvas, dim, time);
        if (fraction >= 1 && targetRadius == 0) {
            drawChild(canvas, panel, time);
            return;
        }
        getLocationInWindow(window);
        int left = panel.getLeft(), top = panel.getTop();
        float startLeft = source == null ? left + panel.getWidth() * .4f : origin.left - window[0];
        float startTop = source == null ? top + panel.getHeight() * .4f : origin.top - window[1];
        float startRight = source == null ? startLeft + panel.getWidth() * .2f : origin.right - window[0];
        float startBottom = source == null ? startTop + panel.getHeight() * .2f : origin.bottom - window[1];
        moving.set(mix(startLeft, left, fraction), mix(startTop, top, fraction),
                mix(startRight, panel.getRight(), fraction), mix(startBottom, panel.getBottom(), fraction));
        float initialRadius = deck == null ? sourceRadius
                : Math.min(sourceRadius, Math.min(origin.width(), origin.height()) / 2f);
        float radius = mix(initialRadius, targetRadius, fraction);
        if (targetRadius > 0) {
            float shadow = mix(0, targetRadius * .27f, fraction);
            paint.setColor(0x48061119);
            paint.setAlpha(Math.round(72 * fraction));
            canvas.drawRoundRect(moving.left - shadow, moving.top,
                    moving.right + shadow, moving.bottom + shadow * 1.5f, radius + shadow, radius + shadow, paint);
        }
        outline.rewind();
        if(fromMini())miniOutline(fraction);
        else outline.addRoundRect(moving, radius, radius, Path.Direction.CW);
        int saved = canvas.save();
        canvas.clipPath(outline);
        canvas.drawColor(fallbackColor);
        if (player != null) {
            player.draw(canvas, moving, window, fraction);
            canvas.restoreToCount(saved);
            return;
        }
        if (shared != null && fraction < 1) {
            shared.draw(canvas, moving, window, fraction);
            canvas.restoreToCount(saved);
            return;
        }
        int content = canvas.save();
        if (deck != null) {
            // The growing panel and its single visible disc share the same transform.
            locateDisc(fraction);
            if (!discDestination.isEmpty()) {
                float scaleX = discFrame.width() / discDestination.width();
                float scaleY = discFrame.height() / discDestination.height();
                canvas.translate(discFrame.left - discDestination.left * scaleX,
                        discFrame.top - discDestination.top * scaleY);
                canvas.scale(scaleX, scaleY);
            }
        } else {
            canvas.translate(moving.centerX(), moving.centerY());
            canvas.scale(fraction, fraction);
            canvas.translate(-left - panel.getWidth() * .5f, -top - panel.getHeight() * .5f);
        }
        drawChild(canvas, panel, time);
        canvas.restoreToCount(content);
        canvas.restoreToCount(saved);
    }

    private void locateDisc(float fraction) {
        deck.discBounds(discDestination);
        deck.getLocationInWindow(deckWindow);
        discDestination.offset(deckWindow[0] - window[0], deckWindow[1] - window[1]);
        discFrame.set(mix(origin.left - window[0], discDestination.left, fraction),
                mix(origin.top - window[1], discDestination.top, fraction),
                mix(origin.right - window[0], discDestination.right, fraction),
                mix(origin.bottom - window[1], discDestination.bottom, fraction));
    }

    /** Keeps the clipped rectangle and drawing origin in the same coordinate space. */
    static Rect windowBounds(View source, Point position) {
        Rect bounds = new Rect();
        if (source == null || !source.isAttachedToWindow() || !source.getGlobalVisibleRect(bounds, position)) {
            bounds.setEmpty();
            return bounds;
        }
        int[] root = new int[2];
        source.getRootView().getLocationInWindow(root);
        bounds.offset(root[0], root[1]);
        if (position != null) position.offset(root[0], root[1]);
        return bounds;
    }

    private static float mix(float start, float end, float fraction) {
        return start + (end - start) * fraction;
    }


    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (motion.progress() >= 1) return super.dispatchTouchEvent(event);
        if (dim != null && event.getActionMasked() == MotionEvent.ACTION_UP
                && !moving.contains(event.getX(), event.getY())) dim.performClick();
        return true;
    }

    void release() {
        stop();
        if (source != null) source.setAlpha(sourceAlpha);
        if (deck != null) deck.flightProgress(1);
        if (shared != null) shared.travelling(false);
    }
}
