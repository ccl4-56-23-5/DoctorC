package local.bookdoctorc;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import android.view.animation.OvershootInterpolator;
import java.util.function.IntConsumer;

final class GlassDock extends LinearLayout {
    private final DockTab[] tabs = new DockTab[ModuleTabs.LABELS.length];
    private int[] visible = {0, 1, 2, 3, 4};
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    static final int SIDE_OVERSCAN = 13, VERTICAL_OVERSCAN = 11;
    private static final Typeface LABEL = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final Typeface EMPHASIS = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final RectF tray = new RectF(), indicator = new RectF();
    private final HazeDock glass, lens;
    private final Path shieldPath = new Path();
    private final MotionProgress pressMotion;
    private float pressed;
    private ShelfUi ui;
    private View content;
    private boolean dirty = true;
    private ValueAnimator slide;
    private float selection;
    private final DockGeometry layout = new DockGeometry();
    private int active;
    private DesignHome.Palette colors;
    private int dockSurface;
    private final IntConsumer changePage;
    private final Runnable hold=this::startDrag;
    private float downX,downY,lastX;
    private boolean dragging, cancelledChild;

    GlassDock(Context context, ShelfUi palette, IntConsumer changePage) {
        super(context);
        this.changePage=changePage;
        ui = palette;
        setWillNotDraw(false);
        setGravity(Gravity.CENTER);
        setElevation(ui.dp(5));
        setClipChildren(false);
        setClipToPadding(false);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                int x = ui.dp(SIDE_OVERSCAN), y = ui.dp(VERTICAL_OVERSCAN);
                outline.setRoundRect(x, y, getWidth() - x, getHeight() - y, (getHeight() - y * 2) / 2f);
                outline.setAlpha(.48f);
            }
        });
        glass = new HazeDock(this);
        lens = new HazeDock(this);
        pressMotion = new MotionProgress(220, fraction -> {
            pressed = fraction;
            invalidate();
        });
        setPadding(ui.dp(SIDE_OVERSCAN + 5), ui.dp(VERTICAL_OVERSCAN + 4),
                ui.dp(SIDE_OVERSCAN + 5), ui.dp(VERTICAL_OVERSCAN + 4));
        for (int i = 0; i < tabs.length; i++) {
            tabs[i] = new DockTab(context, i);
            addView(tabs[i], new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        }
    }

    private final class DockTab extends LinearLayout {
        private final ImageView icon;
        private final TextView label;
        private final Paint contrast = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int shieldSurface;
        private float shieldSize;

        DockTab(Context context, int module) {
            super(context);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setContentDescription(ModuleTabs.LABELS[module]);
            setFocusable(true);
            setOnClickListener(v -> changePage.accept(module));

            icon = new ImageView(context);
            icon.setImageResource(ModuleTabs.ICONS[module]);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            int iconSize = ui.dp(TabletLayout.wide(ui) ? 24 : 22);
            addView(icon, new LayoutParams(iconSize, iconSize));

            label = ui.text(ModuleTabs.LABELS[module], 11, ui.secondary, false);
            label.setTypeface(LABEL);
            label.setIncludeFontPadding(false);
            label.setSingleLine(true);
            label.setGravity(Gravity.CENTER);
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams textSize = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            textSize.topMargin = ui.dp(4);
            addView(label, textSize);
        }

        @Override public CharSequence getAccessibilityClassName() {
            return Button.class.getName();
        }

        // Only protect the glyphs. Keep the optical edges and inter-item gaps clear.
        void shield(Canvas canvas, int surface, float amount) {
            float radius = groupHeight() * .76f;
            if (radius <= 0) return;
            if (shieldSurface != surface || shieldSize != radius) {
                shieldSize = radius;
                shieldSurface = surface;
                int rgb = surface & 0xffffff;
                contrast.setShader(new RadialGradient(0, 0, radius,
                        new int[]{0xc0000000 | rgb, 0x89000000 | rgb, rgb},
                        new float[]{0, .54f, 1}, Shader.TileMode.CLAMP));
                label.setShadowLayer(ui.dp(2), 0, 0, surface);
            }
            int save = canvas.save();
            canvas.translate((getLeft() + getRight()) * .5f, getTop() + (icon.getTop() + label.getBottom()) * .5f);
            canvas.scale(.83f, 1);
            contrast.setAlpha(Math.round(255 * amount));
            canvas.drawCircle(0, 0, radius, contrast);
            canvas.restoreToCount(save);
        }

        float groupHeight() {
            return label.getBottom() - icon.getTop();
        }
    }

    static int trayWidthPx(ShelfUi ui) {
        return ui.dp(Math.min(TabletLayout.wide(ui) ? 436 : 354,
                ui.context.getResources().getConfiguration().screenWidthDp - 32));
    }

    static int stripSize(ShelfUi ui) { return trayHeight(ui) - 9; }
    // Centered FrameLayout children shift by the full margin difference. Equal parity
    // keeps both outside edges pixel-aligned with the tray at fractional densities.
    static int stripSizePx(ShelfUi ui) {
        int size = ui.dp(stripSize(ui));
        return size + ((trayWidthPx(ui) - size) & 1);
    }
    static int locatorSpacePx(ShelfUi ui) {
        return (stripSizePx(ui) + ui.dp(10) + 1) & ~1;
    }
    static int stripBottomPx(ShelfUi ui) { return ui.dp(trayHeight(ui) + 20); }

    static int trayHeight(ShelfUi ui) {
        float scale = ui.context.getResources().getConfiguration().fontScale;
        return (TabletLayout.wide(ui) ? 65 : 61) + Math.round(11 * Math.max(0, scale - 1));
    }

    void bind(ShelfUi palette, View source, int selected, boolean animate, int[] ordered) {
        if (!java.util.Arrays.equals(visible, ordered)) {
            visible = ordered.clone();
            for (int index = 0; index < tabs.length; index++) {
                tabs[index].setVisibility(indexOf(index) < 0 ? GONE : VISIBLE);
            }
            animate = false;
        }
        ui = palette;
        content = source;
        if (animate && !dragging) {
            if (slide != null) slide.cancel();
            markSelected(selected);
        } else select(selected, false);
        backdropChanged();
    }

    private void markSelected(int selected) {
        active = selected;
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setSelected(i == active);
            tabs[i].label.setTypeface(i == active ? EMPHASIS : LABEL);
        }
    }

    float position() { return selection; }

    void preview(int target, float progress) {
        if (dragging) return;
        if (slide != null && slide.isRunning()) slide.cancel();
        selection = MotionGeometry.mix(indexOf(active), indexOf(target), progress);
        colorLabels();
        backdropChanged();
    }

    void followPage(float start, float progress) {
        if (!dragging) {
            selection = MotionGeometry.mix(start, Math.max(0, indexOf(active)), progress);
            colorLabels();
        }
        backdropChanged();
    }

    void select(int selected, boolean animated) {
        markSelected(selected);
        if (dragging) return;
        animateSelection(Math.max(0, indexOf(selected)), animated, pressed > 0);
    }

    private void animateSelection(float target, boolean animated, boolean spring) {
        if (slide != null) slide.cancel();
        if (Math.abs(selection - target) < .001f || !animated || !ValueAnimator.areAnimatorsEnabled()) {
            selection = target;
            colorLabels();
            invalidate();
            return;
        }
        slide = ValueAnimator.ofFloat(selection, target);
        slide.setInterpolator(spring ? new OvershootInterpolator(.32f) : Transitions.EASE);
        slide.setDuration(Transitions.atRate(305));
        slide.addUpdateListener(value -> {
            selection = (float) value.getAnimatedValue();
            colorLabels();
            invalidate();
        });
        slide.start();
    }

    void usePalette(DesignHome.Palette palette) {
        colors = palette;
        int surface = palette.paper();
        dockSurface = surface;
        glass.surface(surface);
        lens.surface(surface);
        colorLabels();
        backdropChanged();
    }

    private void colorLabels() {
        int inactive = colors == null ? ui.secondary : colors.muted();
        int accent = colors == null ? ui.accent : colors.accent();
        for (int i : visible) {
            float fill = Math.max(0, 1 - Math.abs(selection - indexOf(i)));
            int color = ShelfUi.mix(inactive, accent, fill);
            tabs[i].label.setTextColor(color);
            tabs[i].icon.setColorFilter(color);
        }
    }

    void backdropChanged() {
        dirty = true;
        invalidate();
    }

    private void startDrag(){
        dragging=true;
        if(slide!=null)slide.cancel();
        if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        pressMotion.move(1, null);
        animateSelection(position(lastX), true, false);
    }

    private int indexOf(int module) {
        for (int slot = 0; slot < visible.length; slot++) if (visible[slot] == module) return slot;
        return -1;
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        layout.reset(visible.length);
        for (int i = 0; i < visible.length; i++) {
            View child = tabs[visible[i]];
            layout.cell(i, child.getLeft(), child.getRight());
        }
        dirty = true;
    }

    private float position(float x) { return layout.at(x); }

    private void updateDrag(float x) {
        if (slide != null) slide.cancel();
        selection = position(x);
        colorLabels();
        invalidate();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            if (event.getX() < ui.dp(SIDE_OVERSCAN) || event.getX() >= getWidth() - ui.dp(SIDE_OVERSCAN)
                    || event.getY() < ui.dp(VERTICAL_OVERSCAN) || event.getY() >= getHeight() - ui.dp(VERTICAL_OVERSCAN)) return false;
            removeCallbacks(hold);
            dragging=false;cancelledChild=false;
            downX=lastX=event.getX();downY=event.getY();
            postDelayed(hold,ViewConfiguration.getLongPressTimeout());
        }else if(action==MotionEvent.ACTION_MOVE){
            lastX=event.getX();
            if(!dragging && Math.hypot(event.getX()-downX,event.getY()-downY)>ViewConfiguration.get(getContext()).getScaledTouchSlop()){
                removeCallbacks(hold);
            }
        }
        if(dragging){
            if(!cancelledChild){
                MotionEvent cancel=MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                cancelledChild=true;
            }
            if(action==MotionEvent.ACTION_MOVE)updateDrag(event.getX());
            if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL || action==MotionEvent.ACTION_POINTER_DOWN){
                removeCallbacks(hold);
                boolean inside = event.getX() >= 0 && event.getX() <= getWidth()
                        && event.getY() >= -ui.dp(12) && event.getY() <= getHeight() + ui.dp(12);
                int target = action == MotionEvent.ACTION_UP && inside ? visible[Math.min(visible.length - 1, Math.round(position(event.getX())))] : active;
                dragging=false;
                if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
                if (target != active) changePage.accept(target);
                else animateSelection(Math.max(0, indexOf(active)), true, true);
                pressMotion.move(0, null);
            }
            return true;
        }
        if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL || action==MotionEvent.ACTION_POINTER_DOWN)removeCallbacks(hold);
        if(cancelledChild && action!=MotionEvent.ACTION_DOWN)return true;
        return super.dispatchTouchEvent(event);
    }


    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getWidth() <= 0 || getHeight() <= 0) return;
        float outerX = ui.dp(SIDE_OVERSCAN), outerY = ui.dp(VERTICAL_OVERSCAN);
        tray.set(outerX, outerY, getWidth() - outerX, getHeight() - outerY);
        // The existing press animation continues to expand the tray and selection together.
        float expansion = ui.dp(8) * pressed;
        float vertical = expansion * tray.height() / tray.width();
        tray.inset(-expansion, -vertical);
        drawGlass(canvas, glass, tray, dirty, -1);

        float cell = layout.width(selection);
        float center = layout.center(selection);
        if (cell <= 0) return;
        DockTab cellView = tabs[visible[0]];
        boolean wide = TabletLayout.wide(ui);
        float halfWidth = Math.max(0, Math.min(cell - ui.dp(3), ui.dp(wide ? 73 : 64)) * .5f)
                + ui.dp(5) * pressed;
        float halfHeight = Math.min(cellView.getHeight() - ui.dp(5),
                Math.max(ui.dp(47), cellView.groupHeight() + ui.dp(12))) * .5f + ui.dp(2) * pressed;
        float side = tray.left + ui.dp(4) + halfWidth;
        center = Math.max(side, Math.min(tray.right - ui.dp(4) - halfWidth, center));
        float centerY = (cellView.getTop() + cellView.getBottom()) * .5f;
        indicator.set(center - halfWidth, centerY - halfHeight, center + halfWidth, centerY + halfHeight);
        float radius = Math.min(Math.min(indicator.width(), indicator.height()) * .5f,
                indicator.height() * .5f);
        // Like the tray, the travelling capsule samples the page directly, never the tray or its labels.
        drawGlass(canvas, lens, indicator, dirty, radius);
        paint.setColor(((colors == null ? ui.accent : colors.accent()) & 0xffffff) | (ui.dark ? 0x38000000 : 0x29000000));
        canvas.drawRoundRect(indicator, radius, radius, paint);
        int under = canvas.save();
        // Shield is clipped to the actual stadium. Avoid a foreground halo beyond the glass.
        shieldPath.rewind();
        shieldPath.addRoundRect(tray, tray.height() / 2, tray.height() / 2, Path.Direction.CW);
        canvas.clipPath(shieldPath);
        for (int i : visible) {
            float distance = Math.min(1f, Math.abs(selection - indexOf(i)));
            tabs[i].shield(canvas, dockSurface, .55f + distance * .45f);
        }
        canvas.restoreToCount(under);
        dirty = false;
    }

    private void drawGlass(Canvas canvas, HazeDock material, RectF bounds, boolean refresh, float corner) {
        int x = Math.round(bounds.left), y = Math.round(bounds.top);
        material.draw(canvas, this, content, x, y, Math.round(bounds.right) - x,
                Math.round(bounds.bottom) - y, ui, refresh, corner);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(hold);
        if (slide != null) slide.cancel();
        pressMotion.stop();
        pressMotion.set(0);
        dragging = false;
        glass.release();
        lens.release();
        super.onDetachedFromWindow();
    }
}
