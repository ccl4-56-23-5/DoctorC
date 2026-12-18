package local.bookdoctorc;

import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
import android.widget.TextView;

import static local.bookdoctorc.MotionGeometry.mix;

/**
 * The player IS the row at p=0. Each child is painted exactly once using its
 * measured endpoints. No row screenshot or second page is composited over it.
 */
final class PlayerMorph {
    record Row(View cover, TextView title, TextView subtitle, TextView tail, int radius, boolean mini) {}

    static final class Player {
        final View background, art, rate, seek, position, buttons;
        final TextView title, subtitle, duration;
        final View cover;
        View header;

        Player(View background, View art, TextView title, TextView subtitle, View rate, View seek,
               View position, TextView duration, View buttons, View cover) {
            this.background = background;
            this.art = art;
            this.title = title;
            this.subtitle = subtitle;
            this.rate = rate;
            this.seek = seek;
            this.position = position;
            this.duration = duration;
            this.buttons = buttons;
            this.cover = cover;
        }
    }

    private final Row row;
    private final Player player;
    private final int[] point = new int[2];
    private final RectF art = new RectF();
    private final Path outline = new Path();
    private final RectF start = new RectF(), end = new RectF();
    private int x, y;

    PlayerMorph(Row row, Player player) {
        this.row = row;
        this.player = player;
    }

    private void locate(View v, RectF r) {
        v.getLocationInWindow(point);
        r.set(point[0] - x, point[1] - y, point[0] - x + v.getWidth(), point[1] - y + v.getHeight());
    }

    void draw(Canvas c, RectF box, int[] window, float p) {
        x = window[0];
        y = window[1];
        // The artwork wash fills the same outline; controls are laid out separately.
        drawAt(c, player.background, box.left, box.top, box.width(), box.height());
        locate(row.title, start);
        locate(player.title, end);
        float initialTop = start.top, finalTop = end.top;
        locate(row.cover, start);
        locate(player.art, end);
        float bend = MotionGeometry.separation(start.bottom - initialTop, finalTop - end.bottom, p);
        float size = mix(start.width(), end.width(), p);
        float left = mix(start.left, end.left, p);
        float top = mix(start.top, end.top, p) - .32f * bend;
        float height = mix(start.height(), end.height(), p);
        art.set(left, top, left + size, top + height);
        float endExtent = ContinuousShape.cardExtent(player.cover);
        int saved = c.save();
        outline.rewind();
        float extent=ContinuousShape.cardExtent(row.cover);
        if(extent==0 && row.cover.getParent() instanceof View parent)
            extent=ContinuousShape.cardExtent(parent);
        if (extent>0) ContinuousShape.cardPath(outline,art,mix(extent,endExtent,p));
        else ContinuousShape.fromRoundCover(outline,art,
                Math.min(row.radius,.5f*Math.min(start.width(),start.height())),endExtent,p);
        c.clipPath(outline);
        float side = Math.max(size, height);
        drawAt(c, player.art, left + (size - side) / 2, top + (height - side) / 2, side, side);
        c.restoreToCount(saved);

        float dx = 1.08f * bend, dy = .68f * bend;
        text(c, row.title, player.title, p, dx, dy);
        text(c, row.subtitle, player.subtitle, p, dx, dy);
        if (!row.mini && row.tail != null && row.tail.length() > 0) text(c, row.tail, player.duration, p, 0, 0);
        else growBottom(c, player.duration, box, p, dy);
        grow(c, player.header, box, p);
        grow(c, player.rate, box, p);
        growBottom(c, player.seek, box, p, dy);
        growBottom(c, player.position, box, p, dy);
        growBottom(c, player.buttons, box, p, dy);
    }

    private void text(Canvas c, TextView from, TextView to, float p, float dx, float dy) {
        locate(from, start);
        locate(to, end);
        float scale = mix(from.getTextSize() / to.getTextSize(), 1, p);
        float left = mix(start.left, end.left, p) + dx;
        float baseline = mix(start.top + from.getBaseline(), end.top + to.getBaseline(), p) + dy;
        float top = baseline - scale * to.getBaseline();
        int save = c.save();
        c.clipRect(left, top, left + mix(start.width(), end.width(), p),
                top + mix(start.height(), end.height(), p));
        drawAt(c, to, left, top, scale * end.width(), scale * end.height());
        c.restoreToCount(save);
    }

    // Each additional control unfolds from its corresponding point inside the row.
    private void grow(Canvas c, View v, RectF box, float p) {
        locate(v, end);
        float cx = box.left + end.centerX() * box.width() / player.background.getWidth();
        float cy = box.top + end.centerY() * box.height() / player.background.getHeight();
        float w = end.width() * p, h = end.height() * p;
        drawAt(c, v, cx - w * .5f, cy - h * .5f, w, h);
    }

    // Progress and transport originate on the lower seam, below the travelling captions.
    private void growBottom(Canvas c, View v, RectF box, float p, float captionBend) {
        locate(v, end);
        float cx = box.left + end.centerX() * box.width() / player.background.getWidth();
        float distance = player.background.getHeight() - end.bottom;
        float bottom = box.bottom - MotionGeometry.bottomInset(distance, captionBend, p);
        drawAt(c, v, cx - end.width() * p * .5f, bottom - end.height() * p,
                end.width() * p, end.height() * p);
    }

    private static void drawAt(Canvas c, View view, float x, float y, float width, float height) {
        if (view.getWidth() == 0 || view.getHeight() == 0 || width <= 0 || height <= 0) return;
        int save = c.save();
        c.translate(x, y);
        c.scale(width / view.getWidth(), height / view.getHeight());
        view.draw(c);
        c.restoreToCount(save);
    }
}
