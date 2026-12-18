package local.bookdoctorc;

import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.ArrayList;
import static local.bookdoctorc.MotionGeometry.mix;

/** A live heading, artwork and their surrounding controls share the moving surface.
 * Endpoints are actual child views, so scroll, insets and font size need no estimates. */
final class ContentMorph {
    private final View source, panel, fromArt, toArt;
    private final TextView fromTitle, toTitle;
    private final ArrayList<View> details = new ArrayList<>();
    private final int[] xy = new int[2];
    private final RectF start = new RectF(), end = new RectF();
    private final Path clip = new Path();
    private final float titleAlpha, artAlpha;
    private final int titleInk;
    private final Drawable tint;
    private boolean travelling;

    ContentMorph(View source, View panel) {
        this.source = source;
        this.panel = panel;
        View dest = marked(panel, R.id.motion_heading);
        TextView title = dest instanceof TextView t ? t : null;
        View src = marked(source, R.id.motion_heading);
        TextView label = src instanceof TextView t ? t : null;
        collect(source);
        if (label == null && title != null) {
            for (View v : details) {
                if (v instanceof TextView t && t.getText().toString().equals(title.getText().toString())) {
                    label = t;
                    break;
                }
            }
        }
        fromTitle = title == null ? null : label;
        toTitle = fromTitle == null ? null : title;
        titleAlpha = toTitle == null ? 1 : toTitle.getAlpha();
        titleInk = toTitle == null ? 0 : toTitle.getCurrentTextColor();
        Drawable shade = source.getTag(R.id.motion_panel) instanceof Drawable d ? d : null;
        tint = shade != null && shade.getConstantState() != null ? shade.getConstantState().newDrawable().mutate() : null;
        View media = marked(panel, R.id.motion_art);
        View thumb = marked(source, R.id.motion_art);
        if (thumb == null && ShelfUi.BOOK_FACE.equals(source.getTag())) thumb = source;
        fromArt = media == null ? null : thumb;
        toArt = fromArt == null ? null : media;
        artAlpha = toArt == null ? 1 : toArt.getAlpha();
        details.remove(fromTitle);
        details.remove(fromArt);
    }

    private static View marked(View root, int key) {
        return root.getTag(key) instanceof View v ? v : null;
    }

    private void collect(View view) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view == marked(source, R.id.motion_art) || view == marked(source, R.id.motion_heading)
                || ShelfUi.BOOK_FACE.equals(view.getTag())) {
            details.add(view);
        } else if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i));
        } else if (view instanceof TextView || view instanceof ImageView || view == source) {
            details.add(view);
        }
    }

    void travelling(boolean active) {
        if (travelling == active) return;
        travelling = active;
        if (toTitle != null) {
            toTitle.setAlpha(active ? 0 : titleAlpha);
            if (!active && tint != null) toTitle.setTextColor(titleInk);
        }
        if (toArt != null) toArt.setAlpha(active ? 0 : artAlpha);
    }

    private void bounds(View view, RectF out, int[] window) {
        view.getLocationInWindow(xy);
        float x = xy[0] - window[0], y = xy[1] - window[1];
        out.set(x, y, x + view.getWidth(), y + view.getHeight());
    }

    void draw(Canvas c, RectF frame, int[] window, float p) {
        travelling(true);
        int saved = c.save();
        // Fill the entire contour even while its children are still small.
        Drawable surface = panel.getBackground();
        View backdrop = marked(panel, R.id.motion_panel);
        if (surface != null || backdrop != null) {
            c.translate(frame.left, frame.top);
            c.scale(frame.width() / panel.getWidth(), frame.height() / panel.getHeight());
            if (backdrop != null) backdrop.draw(c);
            else surface.draw(c);
            c.restoreToCount(saved);
            saved = c.save();
        }
        // Only the children move. Repainting the card itself here would create a second border.
        View content = backdrop != null && panel instanceof ViewGroup host ? host.getChildAt(1) : panel;
        if (content instanceof ViewGroup group) {
            c.translate(frame.centerX() + (content.getLeft() - panel.getWidth() * .5f) * p, frame.bottom - (content.getHeight() + panel.getHeight() - content.getBottom()) * p);
            c.scale(p, p);
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child.getVisibility() != View.VISIBLE || child.getAlpha() == 0) continue;
                int part = c.save();
                c.translate(child.getX(), child.getY());
                c.clipRect(0, 0, child.getWidth(), child.getHeight());
                c.translate(-child.getScrollX(), -child.getScrollY());
                child.draw(c);
                c.restoreToCount(part);
            }
        }
        c.restoreToCount(saved);
        if (toArt != null) drawArt(c, window, p);
        if (tint != null) {
            tint.setBounds(Math.round(frame.left), Math.round(frame.top), Math.round(frame.right), Math.round(frame.bottom));
            tint.setAlpha(Math.round(255 * (1 - p)));
            tint.draw(c);
            if (toTitle != null) toTitle.setTextColor(ShelfUi.mix(fromTitle.getCurrentTextColor(), titleInk, p));
        }
        if (toTitle != null) drawTitle(c, window, p);
        float dockX = frame.centerX(), dockY = frame.top + frame.height() * .5f;
        float labelX = 0, labelY = 0, labelRight = 0;
        if (toTitle != null) {
            bounds(fromTitle, start, window);
            labelX = start.left;
            labelY = start.bottom;
            labelRight = start.right;
            bounds(toTitle, end, window);
        }
        for (View v : details) {
            bounds(v, start, window);
            float size = 1 - p;
            float targetX = dockX, targetY = dockY;
            if (toTitle != null) {
                // Keep each neighbour on the same side of the travelling heading at
                // both endpoints. Linear interpolation then preserves that separation.
                if (start.right <= labelX) {
                    targetX = end.left;
                    targetY = end.centerY();
                } else if (start.left >= labelRight) {
                    targetX = end.right;
                    targetY = end.centerY();
                } else {
                    targetX = end.left;
                    targetY = start.top >= labelY ? end.bottom : end.top;
                }
            }
            float x = mix(start.left, targetX, p);
            float y = mix(start.top, targetY, p);
            int save = c.save();
            c.translate(x, y);
            c.scale(size, size);
            v.draw(c);
            c.restoreToCount(save);
        }
    }

    private void drawTitle(Canvas c, int[] window, float p) {
        bounds(fromTitle, start, window);
        bounds(toTitle, end, window);
        float scale = mix(fromTitle.getTextSize() / Math.max(1, toTitle.getTextSize()), 1, p);
        float base = mix(start.top + fromTitle.getBaseline(), end.top + toTitle.getBaseline(), p);
        float x = mix(start.left, end.left, p);
        float y = base - toTitle.getBaseline() * scale;
        int save = c.save();
        c.clipRect(x, y, x + mix(start.width(), end.width(), p), y + toTitle.getHeight() * scale);
        c.translate(x, y);
        c.scale(scale, scale);
        toTitle.draw(c);
        c.restoreToCount(save);
    }

    private void drawArt(Canvas c, int[] window, float p) {
        bounds(fromArt, start, window);
        bounds(toArt, end, window);
        float x = mix(start.left, end.left, p), y = mix(start.top, end.top, p);
        float w = mix(start.width(), end.width(), p), h = mix(start.height(), end.height(), p);
        if (w <= 0 || h <= 0 || toArt.getWidth() == 0 || toArt.getHeight() == 0) return;
        int save = c.save();
        c.translate(x, y);
        clip.rewind();
        float radius = Math.min(Math.min(w, h) / 2, 13 * panel.getResources().getDisplayMetrics().density);
        float from=ContinuousShape.cardExtent(fromArt), to=ContinuousShape.cardExtent(toArt);
        if (from>0 && to>0) ContinuousShape.cardPath(clip,0,0,w,h,mix(from,to,p));
        else ContinuousShape.add(clip, 0, 0, w, h, radius);
        c.clipPath(clip);
        if (toArt instanceof ImageView image && image.getDrawable() != null
                && !image.getDrawable().getBounds().isEmpty()) {
            Drawable picture = image.getDrawable();
            float scale = Math.max(w / picture.getBounds().width(), h / picture.getBounds().height());
            c.translate(w / 2 - picture.getBounds().exactCenterX() * scale,
                    h / 2 - picture.getBounds().exactCenterY() * scale);
            c.scale(scale, scale);
            picture.draw(c);
        } else {
            c.scale(w / toArt.getWidth(), h / toArt.getHeight());
            toArt.draw(c);
        }
        c.restoreToCount(save);
    }
}
