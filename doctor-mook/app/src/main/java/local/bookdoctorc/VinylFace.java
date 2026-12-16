package local.bookdoctorc;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Point;
import android.graphics.Rect;
import android.view.View;

final class VinylFace extends View {
    private final VinylArtwork record = new VinylArtwork();
    private Bitmap cover;
    private final android.graphics.Paint filter = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.RectF fitted = new android.graphics.RectF();

    VinylFace(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setCover(Bitmap cover) {
        this.cover = cover;
        if (record.setCover(cover)) invalidate();
    }

    Bitmap cover() { return cover; }

    Rect visibleRecord() {
        Point origin = new Point();
        Rect visible = PanelFlight.windowBounds(this, origin);
        if (visible.isEmpty()) return visible;
        int x = origin.x + getWidth() / 2, y = origin.y + getHeight() / 2;
        int radius = Math.round(Math.min(getWidth(), getHeight()) * .475f);
        Rect record = new Rect(x - radius, y - radius, x + radius, y + radius);
        return record.intersect(visible) ? record : new Rect();
    }

    void drawRecord(Canvas canvas, android.graphics.RectF bounds) {
        record.draw(canvas, bounds.centerX(), bounds.centerY(), Math.min(bounds.width(), bounds.height()) / 2, 0);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (cover != null && cover.getWidth() != cover.getHeight()) {
            float scale = Math.min(getWidth() / (float) cover.getWidth(), getHeight() / (float) cover.getHeight());
            float x = (getWidth() - cover.getWidth() * scale) / 2;
            float y = (getHeight() - cover.getHeight() * scale) / 2;
            fitted.set(x, y, getWidth() - x, getHeight() - y);
            canvas.drawBitmap(cover, null, fitted, filter);
            return;
        }
        record.draw(canvas, getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) * .475f, 0);
    }
}
