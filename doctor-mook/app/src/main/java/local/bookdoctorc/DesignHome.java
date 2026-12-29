package local.bookdoctorc;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class DesignHome {
    record Palette(int canvas, int glow, int paper, int ink, int muted, int rule, int selected, int accent) {
        Drawable wall() {
            return new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{glow, canvas});
        }
    }

    // All page surfaces use these roles, including lyrics, menus and the record view.
    private static final Palette PAPER = new Palette(0xfff3f5f1, 0xfff9faf6, 0xffffffff, 0xff162e2c,
            0xff576d67, 0xffdfe7e1, 0xffd9eee5, 0xff12634f);
    private static final Palette NIGHT = new Palette(0xff0e1818, 0xff142120, 0xff1c2b2a, 0xffecf4ed,
            0xffadc1bb, 0xff314340, 0xff234b43, 0xff92e0c2);
    private static final Palette RADIO = new Palette(0xfffaf9f5,0xfffaf9f5,0xfffffefa,0xff19232a,
            0xff63696b,0xffe2e2dd,0xffeeede7,0xffb8431e);
    private static final Palette RADIO_NIGHT = new Palette(0xff151b22,0xff151b22,0xff1c242e,0xfff6f2e9,
            0xffadb3bb,0xff354150,0xff293039,0xffff976b);
    private static final Palette PROFILE_DAY = new Palette(0xfff4f2f6, 0xfffbf9fc, 0xfffffdff, 0xff332d3d,
            0xff6b6276, 0xffe5dfea, 0xffe8e1ef, 0xff67527d);
    private static final Palette PROFILE_NIGHT = new Palette(0xff1b1821, 0xff231e2a, 0xff2c2634, 0xfff4eff9,
            0xffc7bbd1, 0xff463d51, 0xff493c58, 0xffd1bde6);
    static Palette profile(boolean night) { return night ? PROFILE_NIGHT : PROFILE_DAY; }
    private static final Palette HISTORY_DAY = new Palette(0xfffaf3f4, 0xfffffaf9, 0xfffffdfc, 0xff3d242c,
            0xff775763, 0xffecdce0, 0xfff6dfe4, 0xff913b55);
    private static final Palette HISTORY_NIGHT = new Palette(0xff20161b, 0xff2b1d23, 0xff35252c, 0xffffeff2,
            0xffd3b5bf, 0xff52353f, 0xff603341, 0xffffafc2);
    static Palette history(boolean night) { return night ? HISTORY_NIGHT : HISTORY_DAY; }

    static Palette module(int module, boolean night) {
        return switch (module) {
            case ModuleTabs.PROFILE -> profile(night);
            case ModuleTabs.HISTORY -> history(night);
            case ModuleTabs.PODCAST -> podcast(night);
            case ModuleTabs.MUSIC -> music(night);
            default -> books(night);
        };
    }
    static Palette books(boolean night) { return night ? NIGHT : PAPER; }
    private static final Palette MUSIC_DAY = new Palette(0xfff4f6fa, 0xfffafbfe, 0xffffffff, 0xff1c273b,
            0xff56647a, 0xffdfe4ed, 0xffe1e9f7, 0xff354e77);
    private static final Palette MUSIC_NIGHT = new Palette(0xff121825, 0xff192131, 0xff222d40, 0xfff1f4fc,
            0xffb6c3d9, 0xff334159, 0xff304360, 0xffb7cff8);
    static Palette music(boolean night) { return night ? MUSIC_NIGHT : MUSIC_DAY; }
    static Palette podcast(boolean night) { return night ? RADIO_NIGHT : RADIO; }

    /** Keep the header in place. Never paint a stale list or an empty hero during the first scan. */
    static final class ShelfContent {
        final LinearLayout body;
        private final TextView reading;
        private final MainActivity activity;

        ShelfContent(MainActivity activity, ShelfUi ui, LinearLayout root, Palette colors, String message) {
            this.activity = activity;
            reading = ui.text(message, 12, colors.muted(), false);
            body = ui.column();
            root.addView(reading);
            root.addView(body, new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP));
        }

        boolean showWhenReady(boolean ready) {
            // A layout can complete behind the splash. Only fade if the message was on screen.
            boolean reveal = ready && body.getVisibility() == View.GONE && !activity.waitingForFirstDraw()
                    && reading.isShown() && reading.isLaidOut();
            reading.setVisibility(ready ? View.GONE : View.VISIBLE);
            body.setVisibility(ready ? View.VISIBLE : View.GONE);
            if (reveal && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                body.setAlpha(0f);
                body.animate().alpha(1f).setDuration(150).start();
            }
            return ready;
        }
    }

    static AudiobookPage.Colors audio(Palette p) {
        return new AudiobookPage.Colors(p.canvas(), p.paper(), p.ink(), p.muted(), p.accent(), p.rule(), p.selected());
    }

    static LinearLayout heading(ShelfUi ui, Palette palette, String section, String title) {
        LinearLayout names = ui.column();
        TextView brand = ui.text(section, 10, palette.accent(), true);
        brand.setLetterSpacing(.20f);
        brand.setIncludeFontPadding(false);
        names.addView(brand);
        ui.spacer(names, 4);
        TextView name = ui.text(title, TabletLayout.wide(ui) ? 32 : 28, palette.ink(), true);
        name.setIncludeFontPadding(false);
        androidx.core.view.ViewCompat.setAccessibilityHeading(name, true);
        names.addView(name);
        return names;
    }

    static void header(MainActivity activity, ShelfUi ui, Palette colors, LinearLayout root,
                       String title, boolean serif, String search, View.OnClickListener action) {
        LinearLayout row = ui.row();
        LinearLayout names = heading(ui, colors, serif ? "LIBRARY" : title.equals("音乐") ? "MUSIC" : "PODCASTS", title);
        if ("播客".equals(title)) {
            names.removeAllViews();
            LinearLayout brand=ui.row();
            brand.setGravity(Gravity.CENTER_VERTICAL);
            brand.addView(ui.text(title,31,colors.ink(),true));
            for(int h:new int[]{7,16,24,13,6}){
                View stroke=new View(activity);
                stroke.setBackground(ui.rounded(colors.accent(),2));
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(ui.dp(3),ui.dp(h));
                lp.leftMargin=ui.dp(brand.getChildCount()==1?10:3);
                brand.addView(stroke,lp);
            }
            names.addView(brand);
        }
        row.addView(names, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        ImageView searchButton = iconAction(activity, ui, colors, R.drawable.mook_search, search, action);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(ui.dp(46), ui.dp(46));
        size.rightMargin = ui.dp(9);
        row.addView(searchButton, size);
        ImageView theme = iconAction(activity, ui, colors, ui.dark ? R.drawable.mook_sun : R.drawable.mook_moon,
                ui.dark ? "日间模式" : "夜间模式", activity::toggleHomeTheme);
        row.addView(theme, new LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)));
        root.addView(row);
        ui.spacer(root, 14);
    }

    private static ImageView iconAction(MainActivity activity, ShelfUi ui, Palette colors, int drawable,
                                        String description, View.OnClickListener action) {
        ImageView button = new ImageView(activity);
        button.setImageResource(drawable);
        button.setImageTintList(ColorStateList.valueOf(colors.ink()));
        button.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
        button.setContentDescription(description);
        button.setBackground(surface(ui, colors.paper(), 0, 24));
        button.setElevation(ui.dark ? 0 : ui.dp(.5f));
        Transitions.attachPress(button, 0.93f);
        button.setOnClickListener(action);
        return button;
    }

    static Drawable cardSurface(ShelfUi ui,int fill,int border) {
        ContinuousShape shape=ui.cardShape(fill);
        if (border!=0) shape.setStroke(Math.max(1,ui.dp(.65f)),border);
        return new RippleDrawable(ColorStateList.valueOf(ui.dark ? 0x28ffffff : 0x160a1830),shape,ui.cardShape(android.graphics.Color.WHITE));
    }

    static Drawable surface(ShelfUi ui, int fill, int border, int radius) {
        GradientDrawable shape = ui.rounded(fill, radius);
        if (border != 0) shape.setStroke(Math.max(1, ui.dp(.65f)), border);
        return new RippleDrawable(ColorStateList.valueOf(ui.dark ? 0x28ffffff : 0x160a1830), shape, null);
    }

    static TextView action(ShelfUi ui, String text, int foreground, int background, int radius, View.OnClickListener listener) {
        TextView button = ui.text(text, 13, foreground, true);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(ui.dp(42));
        button.setPadding(ui.dp(15), ui.dp(5), ui.dp(15), ui.dp(5));
        button.setBackground(surface(ui, background, background == 0 ? 0 : (ui.dark ? 0x26ffffff : 0x140a1830), radius));
        Transitions.attachPress(button, 0.95f);
        button.setOnClickListener(listener);
        return button;
    }

    static FrameLayout hero(ShelfUi ui, int art, int height, float align, int shade) {

        FrameLayout image = new FrameLayout(ui.context);
        image.setBackground(ui.cardShape(shade));
        image.setClipToOutline(true);
        image.setElevation(ui.dp(ui.dark ? 1 : 2));
        // Keep the photograph's original proportions and let the card crop from a consistent focal point.
        ImageView photo = new ImageView(ui.context) {
            @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
                super.onSizeChanged(w, h, ow, oh);
                Drawable drawable = getDrawable();
                if (w == 0 || h == 0 || drawable == null) return;
                float factor = Math.max(w / (float) drawable.getIntrinsicWidth(), h / (float) drawable.getIntrinsicHeight());
                android.graphics.Matrix matrix = new android.graphics.Matrix();
                matrix.setScale(factor, factor);
                matrix.postTranslate((w - drawable.getIntrinsicWidth() * factor) * align,
                        (h - drawable.getIntrinsicHeight() * factor) * .55f);
                setImageMatrix(matrix);
            }
        };
        photo.setScaleType(ImageView.ScaleType.MATRIX);
        photo.setImageResource(art);
        photo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        image.addView(photo, new FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH));
        View overlay = new View(ui.context);
        overlay.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{shade, (shade & 0xffffff) | 0xb4000000, (shade & 0xffffff) | 0x38000000, shade & 0xffffff}));
        image.addView(overlay, new FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH));
        View rim = new View(ui.context);
        GradientDrawable rimStroke = ui.cardShape(0);
        rimStroke.setStroke(ui.dp(1), ui.dark ? 0x2cffffff : 0x38ffffff);
        rim.setBackground(rimStroke);
        image.addView(rim, new FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH));
        image.setLayoutParams(new LinearLayout.LayoutParams(ShelfUi.MATCH, ui.dp(height)));
        return image;
    }

    static LinearLayout heroText(ShelfUi ui, FrameLayout hero, int padding) {
        LinearLayout copy = ui.column();
        copy.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        copy.setPadding(ui.dp(padding), 0, ui.dp(padding), 0);
        hero.addView(copy, new FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH));
        return copy;
    }

    static void truncate(TextView label) {
        label.setSingleLine();
        label.setEllipsize(TextUtils.TruncateAt.END);
    }

    static void divider(ShelfUi ui, Palette colors, ViewGroup parent) {
        View line = new View(ui.context);
        line.setBackgroundColor(colors.rule());
        parent.addView(line, new LinearLayout.LayoutParams(ShelfUi.MATCH, Math.max(1, ui.dp(.8f))));
    }

    static LinearLayout percentage(ShelfUi ui, Palette colors, Integer value, String prefix) {
        LinearLayout badge = ui.row();
        TextView amount = ui.text(value == null ? "—" : value + "%", 10, colors.muted(), false);
        amount.setIncludeFontPadding(false);
        badge.setContentDescription(value == null ? prefix + "进度待更新" : prefix + " " + value + "%");
        View ring = new View(ui.context) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF bounds = new RectF();

            @Override protected void onDraw(Canvas canvas) {
                float stroke = ui.dp(1.6f);
                bounds.set(stroke / 2, stroke / 2, getWidth() - stroke / 2, getHeight() - stroke / 2);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeWidth(stroke);
                paint.setColor(colors.rule());
                canvas.drawOval(bounds, paint);
                if (value != null && value > 0) {
                    paint.setColor(colors.accent());
                    canvas.drawArc(bounds, -90, value * 3.6f, false, paint);
                }
            }
        };
        ring.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(ui.dp(13), ui.dp(13));
        size.rightMargin = ui.dp(4);
        badge.addView(ring, size);
        badge.addView(amount);
        return badge;
    }
}
