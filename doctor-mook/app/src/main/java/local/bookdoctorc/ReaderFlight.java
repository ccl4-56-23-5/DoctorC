package local.bookdoctorc;

import android.graphics.Bitmap;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Draws the source card and reading page inside one moving outline. */
final class ReaderFlight extends FrameLayout {
    final MotionProgress motion;
    final long bookId;
    private final View source;
    private final float sourceAlpha, sourceRadius;
    private final Bitmap backdrop;
    private final Rect backdropBounds = new Rect();
    private final ShelfUi ui;
    private final LinearLayout loading;
    private final Rect visible = new Rect();
    private final RectF origin = new RectF(), bounds = new RectF();
    private final Path outline = new Path();
    private final int[] sourceLocation = new int[2], hostLocation = new int[2];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Camera camera = new Camera();
    private final Matrix perspective = new Matrix();
    private final boolean hinged;
    private ContentMorph shared;
    private View readerPage;
    private boolean landed;

    ReaderFlight(MainActivity activity, ShelfUi ui, Library.Book book, View anchor, Bitmap backdrop) {
        super(activity);
        this.ui = ui;
        this.bookId = book.id();
        this.backdrop = backdrop;
        source = anchor != null && anchor.isAttachedToWindow() && anchor.getLocalVisibleRect(visible)
                ? anchor : null;
        sourceAlpha = source == null ? 1 : source.getAlpha();
        boolean cover = source != null && ShelfUi.BOOK_FACE.equals(source.getTag());
        sourceRadius = ui.dp(cover ? 3 : 10);
        hinged = cover;
        camera.setLocation(0, 0, -20f * getResources().getDisplayMetrics().density);
        loading = ui.column();
        loading.setBackgroundColor(ui.paper);
        TextView title = ui.text(book.title(), 17, ui.ink, true);
        loading.setTag(R.id.motion_heading, title);
        if (!hinged && source != null) shared = new ContentMorph(source, loading);
        loading.addView(ReadingUi.header(ui, title, activity::closeReader));
        loading.addView(ui.divider());
        TextView status = ui.text("正在打开…", 15, ui.secondary, false);
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        loading.addView(status, new LinearLayout.LayoutParams(ShelfUi.MATCH, 0, 1));
        addView(loading, new LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH));
        setClickable(true);
        motion = new MotionProgress(Transitions.PANEL_MS, Transitions.OPEN_CLOSE, this::frame);
    }

    void move(float target, Runnable finish) {
        if (source != null && source.isAttachedToWindow()) {
            Rect current = new Rect();
            if (source.getLocalVisibleRect(current)) {
                visible.set(current);
                source.getLocationInWindow(sourceLocation);
            }
        }
        landed = false;
        if (target == 0) {
            motion.move(0, finish);
            return;
        }
        motion.move(1, () -> postOnAnimation(() -> {
            if (!isAttachedToWindow() || motion.progress() != 1) return;
            landed = true;
            finish.run();
        }));
    }

    boolean hasLanded() { return landed && motion.progress() == 1; }

    void mount(View page) {
        readerPage = page;
        page.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        addView(page, 0, new LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH));
    }

    boolean isReady() { return loading.getParent() == null; }

    void ready() {
        // The page is prepared inside the moving surface; never wait for a second entrance.
        if (shared != null) {
            shared.travelling(false);
            shared = new ContentMorph(source, readerPage);
        }
        removeView(loading);
        readerPage.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    private void frame(float fraction) {
        if (shared != null) shared.travelling(fraction > 0 && fraction < 1);
        if (source != null) source.setAlpha(fraction == 0 ? sourceAlpha : 0);
        invalidate();
    }

    private void drawBackdrop(Canvas canvas, float p) {
        float fade = 4 * p * (1 - p);
        if (backdrop != null) {
            paint.setAlpha(Math.round(210 * fade));
            backdropBounds.set(0, 0, getWidth(), getHeight());
            canvas.drawBitmap(backdrop, null, backdropBounds, paint);
            paint.setAlpha(255);
        }
        int color = ui.dark ? 0x150c0907 : 0x172d231a;
        canvas.drawColor((Math.round((color >>> 24) * fade) << 24) | (color & 0xffffff));
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        float fraction = motion.progress();
        if (fraction >= 1) {
            super.dispatchDraw(canvas);
            return;
        }
        if (fraction <= 0 || getWidth() <= 0) return;
        if (source == null) {
            int saved = canvas.save();
            canvas.scale(fraction, fraction, getWidth() * .5f, getHeight() * .5f);
            super.dispatchDraw(canvas);
            canvas.restoreToCount(saved);
            return;
        }
        drawBackdrop(canvas, fraction);
        getLocationInWindow(hostLocation);
        origin.set(visible);
        origin.offset(sourceLocation[0] - hostLocation[0], sourceLocation[1] - hostLocation[1]);
        bounds.set(origin.left * (1 - fraction), origin.top * (1 - fraction),
                mix(origin.right, getWidth(), fraction), mix(origin.bottom, getHeight(), fraction));
        outline.rewind();
        float radius = sourceRadius * (1 - fraction);
        outline.addRoundRect(bounds, radius, radius, Path.Direction.CW);
        int clip = canvas.save();
        canvas.clipPath(outline);
        canvas.drawColor(ui.paper);
        if (shared != null) {
            shared.draw(canvas, bounds, hostLocation, fraction);
        } else {
            // The page and hinged cover grow together around the same spine.
            int page = canvas.save();
            float scale = Math.min(bounds.width() / getWidth(), bounds.height() / getHeight());
            canvas.translate(bounds.centerX() - getWidth() * scale / 2, bounds.top);
            canvas.scale(scale, scale);
            super.dispatchDraw(canvas);
            canvas.restoreToCount(page);
            canvas.translate(bounds.left, bounds.top);
            camera.save();
            camera.rotateY(-90f * fraction);
            camera.getMatrix(perspective);
            camera.restore();
            canvas.concat(perspective);
            canvas.scale(bounds.width() / origin.width(), bounds.height() / origin.height());
            canvas.translate(-visible.left, -visible.top);
            source.draw(canvas);
        }
        canvas.restoreToCount(clip);
    }

    private static float mix(float start, float end, float fraction) {
        return start + (end - start) * fraction;
    }

    // Switch ownership once this layer is laid out, so the source is present on the tap frame.
    void begin(Runnable finish) {
        ViewTreeObserver tree = getViewTreeObserver();
        tree.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (tree.isAlive()) tree.removeOnPreDrawListener(this);
                if (isAttachedToWindow()) finish.run();
                return true;
            }
        });
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return motion.progress() < 1 || super.dispatchTouchEvent(event);
    }

    void release() {
        motion.stop();
        if (shared != null) shared.travelling(false);
        if (source != null) source.setAlpha(sourceAlpha);
    }
}
