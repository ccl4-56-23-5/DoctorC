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
    private final View media;
    private final View cover;
    private final RectF artwork=new RectF();
    private final int[] here=new int[2];
    boolean rise;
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
        ContinuousShape.add(outline,moving.left,moving.top,moving.right,moving.bottom,
                displayCorners[0],displayCorners[2],displayCorners[4],displayCorners[6]);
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
        media=source!=null && player==null && deck==null &&
                panel.getTag(R.id.podcast_screen) instanceof View v ? v:null;
        cover=media!=null && source.getTag(R.id.motion_art) instanceof View v?v:source;
        shared = source != null && deck == null && player == null && media==null ? new ContentMorph(source, panel) : null;
        motion = media!=null ? new MotionProgress(400,260,t->FullscreenMotion.INSTANCE.position(0,1,t,0),this::frame)
                :new MotionProgress(duration, Transitions.OPEN_CLOSE, this::frame);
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

    private final CardTravel travel = new CardTravel();
    private float arc, opacity;
    float depth() { return source == null || rise ? 0 : motion.progress(); }

    private void frame(float fraction) {
        arc = travel.offset(fraction);
        opacity = CardTravel.opacity(fraction);
        if(getParent() instanceof View parent) parent.invalidate();
        if (source != null) {
            if (fraction < 1) refreshOrigin();
            source.setAlpha(sourceAlpha * (1 - opacity));
        }
        if (shared != null) shared.travelling(fraction > 0 && fraction < 1);
        if (deck != null) deck.flightProgress(fraction);
        if (dim != null) dim.setAlpha(fraction);
        if (onFrame != null) onFrame.accept(fraction);
        invalidate();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        int state = canvas.save();
        if(source != null && !rise){
            float density = getResources().getDisplayMetrics().density;
            float span = Math.max(Math.abs(panel.getHeight()-origin.height()),
                                  Math.abs(panel.getWidth()-origin.width()));
            canvas.translate(0, arc * Math.min(18*density, span*.028f));
            if(opacity < 1) canvas.saveLayerAlpha(0,0,getWidth(),getHeight(),Math.round(opacity*255));
        }
        drawFlight(canvas);
        canvas.restoreToCount(state);
    }

    private void drawFlight(Canvas canvas) {
        float fraction = motion.progress();
        if (fraction <= 0 || panel.getWidth() <= 0 || panel.getHeight() <= 0) return;
        long time = getDrawingTime();
        if (dim != null) drawChild(canvas, dim, time);
        if (rise) {
            int save=canvas.save();
            float offset=(getHeight()-panel.getTop())*(1-fraction);
            moving.set(panel.getLeft(),panel.getTop()+offset,panel.getRight(),getHeight()+offset);
            canvas.translate(0,offset);
            outline.rewind();
            ContinuousShape.topCardPath(outline,panel.getLeft(),panel.getTop(),panel.getRight(),
                    panel.getBottom(),ContinuousShape.cardExtent(panel));
            canvas.clipPath(outline);
            canvas.drawColor(fallbackColor);
            drawChild(canvas,panel,time);
            canvas.restoreToCount(save);
            return;
        }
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
        float destination=targetRadius>0 ? ContinuousShape.cardExtent(panel) : 0;
        float initial=ContinuousShape.cardExtent(source);
        float extent=mix(initial>0 ? initial : initialRadius*CardGeometry.SCALE,destination,fraction);
        if (targetRadius > 0) shadow(canvas,destination>0 ? extent : radius,fraction,destination>0);
        outline.rewind();
        if(fromMini())miniOutline(fraction);
        else if (destination>0 || (targetRadius==0 && initial>0))
            ContinuousShape.cardPath(outline,moving,extent);
        else ContinuousShape.add(outline, moving, radius);
        int saved = canvas.save();
        canvas.clipPath(outline);
        canvas.drawColor(fallbackColor);
        if(media!=null && fraction<1) {
            drawPodcast(canvas,time,fraction);
            canvas.restoreToCount(saved);
            return;
        }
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

    // Keep the poster on the moving panel throughout. The live page and its video
    // have one geometry and timeline, even if the decoder becomes ready mid-flight.
    private void drawPodcast(Canvas canvas,long time,float p) {
        if(cover==null || cover.getWidth()==0 || media.getWidth()==0){
            drawChild(canvas,panel,time);
            return;
        }
        cover.getLocationInWindow(here);
        float x=here[0]-window[0], y=here[1]-window[1];
        media.getLocationInWindow(here);
        float left=here[0]-window[0], top=here[1]-window[1];
        float w=mix(cover.getWidth(),media.getWidth(),p);
        float scale=w/media.getWidth();
        float cx=mix(x+cover.getWidth()*.5f,left+media.getWidth()*.5f,p);
        float cy=mix(y+cover.getHeight()*.5f,top+media.getHeight()*.5f,p);
        // Resolve the aspect difference while the old art is still opaque. Once it
        // starts revealing live video both layers have exactly the same four edges.
        float h=mix(mix(cover.getHeight(),media.getHeight(),p),media.getHeight()*scale,
                FullscreenMotion.INSTANCE.ramp(p/.52f));
        artwork.set(cx-w*.5f,cy-h*.5f,cx+w*.5f,cy+h*.5f);
        int save=canvas.save();
        canvas.translate(cx,cy);
        canvas.scale(scale,scale);
        canvas.translate(-left-media.getWidth()*.5f,-top-media.getHeight()*.5f);
        drawChild(canvas,panel,time);
        canvas.restoreToCount(save);
        save=canvas.save();
        outline.rewind();
        float startExtent = ContinuousShape.cardExtent(cover);
        if (startExtent == 0) startExtent = sourceRadius * CardGeometry.SCALE;
        float endExtent = CardGeometry.videoExtent(Math.round(CardGeometry.VIDEO_RADIUS_DP *
                getResources().getDisplayMetrics().density) * scale);
        ContinuousShape.cardPath(outline, artwork, mix(startExtent, endExtent, FullscreenMotion.INSTANCE.ramp(p/.52f)));
        canvas.clipPath(outline);
        float a=1-FullscreenMotion.INSTANCE.ramp((p-.52f)/.42f);
        if(a>0){
            if(a<1)canvas.saveLayerAlpha(artwork,Math.round(255*a));
            scale=Math.max(artwork.width()/cover.getWidth(),artwork.height()/cover.getHeight());
            canvas.translate(artwork.centerX()-cover.getWidth()*scale*.5f,artwork.centerY()-cover.getHeight()*scale*.5f);
            canvas.scale(scale,scale);
            cover.draw(canvas);
        }
        canvas.restoreToCount(save);
    }

    // Taper the penumbra below the card. No elevation outline or solid offset copy.
    private void shadow(Canvas c,float radius,float p,boolean adaptive) {
        float dp=getResources().getDisplayMetrics().density*p;
        paint.setColor(0xff071527);
        for (int i=16;i>=1;i--) {
            float u=i/16f;
            float spread=(u*7-4)*dp;
            paint.setAlpha(Math.round((1-u*u)*5*p));
            if(adaptive){
                outline.rewind();
                ContinuousShape.cardPath(outline,moving.left-spread,moving.top+5*dp-spread,
                        moving.right+spread,moving.bottom+5*dp+spread,Math.max(0,radius+spread));
                c.drawPath(outline,paint);
            } else ContinuousShape.draw(c,moving.left-spread,moving.top+5*dp-spread,
                    moving.right+spread,moving.bottom+5*dp+spread,Math.max(0,radius+spread),paint);
        }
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
