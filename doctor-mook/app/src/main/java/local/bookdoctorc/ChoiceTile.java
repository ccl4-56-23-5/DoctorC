package local.bookdoctorc;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.CheckBox;

/** A single checkable target. Text and mark use the actual laid-out height at every font scale. */
final class ChoiceTile extends CheckBox {
    private final ShelfUi ui;
    private final boolean compact;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path tick = new Path();
    private final MotionProgress motion;
    private float amount;

    ChoiceTile(ShelfUi ui, boolean compact) {
        super(ui.context);
        this.ui = ui;
        this.compact = compact;
        setButtonDrawable(null);
        setBackground(null);
        setMinWidth(0);
        setMinimumWidth(0);
        setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        setPaddingRelative(ui.dp(compact ? 30 : 14), ui.dp(10), ui.dp(compact ? 5 : 42), ui.dp(10));
        setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        setTextColor(ui.ink);
        setTextSize(14);
        setMinHeight(ui.dp(compact ? 47 : 57));
        motion = new MotionProgress(195, Transitions.OPEN_CLOSE, v -> {
            amount = v;
            setTextColor(ShelfUi.mix(ui.secondary, ui.accent, v));
            invalidate();
        });
        Transitions.attachPress(this, .978f);
    }

    @Override public void setChecked(boolean checked) {
        super.setChecked(checked);
        if (motion == null) return;
        if (isLaidOut() && isAttachedToWindow()) motion.move(checked ? 1 : 0, null);
        else motion.set(checked ? 1 : 0);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (ui == null) return;
        float gap = ui.dp(compact ? 2 : 3);
        float radius = ui.dp(compact ? 16 : 17);
        rect.set(gap, gap, getWidth()-gap, getHeight()-gap);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(ShelfUi.mix(DesignHome.books(ui.dark).canvas(), DesignHome.books(ui.dark).selected(), amount));
        ContinuousShape.draw(canvas, rect, radius, paint);
        float x = compact ? ui.dp(17) : getWidth() - ui.dp(24);
        if (getLayoutDirection() == LAYOUT_DIRECTION_RTL) x = getWidth() - x;
        float y = getHeight() * .5f;
        float r = ui.dp(compact ? 8 : 9) * (.96f + .04f * amount);
        rect.set(x-r,y-r,x+r,y+r);
        paint.setColor(ShelfUi.mix(ui.paper, ui.accent, amount));
        ContinuousShape.draw(canvas, rect, r, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(ui.dp(1.3f));
        paint.setColor(ShelfUi.mix(ShelfUi.mix(ui.rule,ui.secondary,.35f),ui.accent,amount));
        ContinuousShape.draw(canvas, rect, r, paint);
        tick.rewind();
        tick.moveTo(x-r*.47f, y);
        tick.lineTo(x-r*.1f,y+r*.35f);
        tick.lineTo(x+r*.51f,y-r*.36f);
        paint.setColor(ui.paper);
        int saved = canvas.save();
        canvas.scale(amount, amount, x, y);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(ui.dp(1.8f));
        canvas.drawPath(tick,paint);
        canvas.restoreToCount(saved);
        super.onDraw(canvas);
    }

    @Override protected void onDetachedFromWindow() {
        motion.stop();
        motion.set(isChecked() ? 1 : 0);
        super.onDetachedFromWindow();
    }
}
