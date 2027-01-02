package local.bookdoctorc;

import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.Arrays;

/** The rail stays interactive. Only the shelf pane moves, using its own measured width. */
final class SeriesSlide extends FrameLayout {
    private final int captionHeight;
    private final ArrayList<Page> pages = new ArrayList<>();
    private Page current;
    private MotionProgress motion;

    SeriesSlide(ShelfUi ui) {
        super(ui.context);
        captionHeight = ui.dp(52);
    }

    private static final class Page {
        final int index;
        final LinearLayout body;
        final ViewGroup wall;
        final float[] x = new float[SeriesMotion.LAST_LAYER + 1];
        float[] start;
        float end;

        Page(int index, LinearLayout body, ViewGroup wall) {
            this.index = index;
            this.body = body;
            this.wall = wall;
        }

        void place(int width, int captionHeight) {
            for (int i = 0; i < body.getChildCount(); i++) {
                View line = body.getChildAt(i);
                if (line != wall) line.setTranslationX(x[0] * width);
            }
            // Masonry posters are grouped by measured height. Books already have one view per row.
            int pitch = wall instanceof AudiobookShelf.PosterGrid grid
                    ? wall.getWidth() / grid.getColumnCount() + captionHeight : 0;
            for (int i = 0; i < wall.getChildCount(); i++) {
                View tile = wall.getChildAt(i);
                int layer = pitch == 0 ? Math.min(i + 1, SeriesMotion.LAST_LAYER)
                        : SeriesMotion.layer(tile.getTop(), pitch);
                tile.setTranslationX(x[layer] * width);
            }
        }
    }

    void show(int index, LinearLayout body, ViewGroup wall, boolean animate) {
        boolean slide = animate && current != null && index != current.index && getWidth() > 0
                && isAttachedToWindow() && ValueAnimator.areAnimatorsEnabled();
        if (motion != null) motion.stop();
        Page next = new Page(index, body, wall);
        if (slide) {
            float side = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? -1 : 1;
            Arrays.fill(next.x, Math.signum(index - current.index) * side * SeriesMotion.OFFSCREEN);
            for (int i = pages.size() - 1; i >= 0; i--) {
                Page page = pages.get(i);
                if (page.index == index) {
                    // Reverse each layer from its visible position, including delayed rows.
                    System.arraycopy(page.x, 0, next.x, 0, next.x.length);
                    removeView(page.body);
                    pages.remove(i);
                } else {
                    page.start = page.x.clone();
                    page.end = Math.signum(page.index - index) * side * SeriesMotion.OFFSCREEN;
                    page.body.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                }
            }
        }
        current = next;
        pages.add(next);
        addView(body, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        if (!slide) { finish(); return; }
        next.start = next.x.clone();
        motion = new MotionProgress(SeriesMotion.TOTAL, new LinearInterpolator(), progress -> {
            float elapsed = progress * SeriesMotion.TOTAL;
            for (Page page : pages) {
                for (int layer = 0; layer < page.x.length; layer++)
                    page.x[layer] = SeriesMotion.position(page.start[layer], page.end, layer, elapsed);
                page.place(getWidth(), captionHeight);
            }
        });
        motion.move(1, this::finish);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (motion != null) for (Page page : pages) page.place(r - l, captionHeight);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        return motion != null || super.onInterceptTouchEvent(event);
    }

    private void finish() {
        if (motion != null) motion.stop();
        motion = null;
        for (int i = pages.size() - 1; i >= 0; i--) {
            Page page = pages.get(i);
            if (page != current) {
                removeView(page.body);
                pages.remove(i);
            } else {
                Arrays.fill(page.x, 0);
                page.place(getWidth(), captionHeight);
            }
        }
    }

    @Override protected void onDetachedFromWindow() {
        finish();
        super.onDetachedFromWindow();
    }
}
