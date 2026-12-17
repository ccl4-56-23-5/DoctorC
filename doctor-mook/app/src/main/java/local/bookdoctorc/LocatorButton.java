package local.bookdoctorc;

import android.content.res.ColorStateList;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import androidx.core.graphics.ColorUtils;

/** A sibling of the sampled content. Home owns one instance, independent of the mounted pages. */
final class LocatorButton extends ImageButton {
    private final FloatingGlass glass;
    private int ink, surface, startInk, startSurface;
    private boolean dark;

    LocatorButton(ShelfUi ui, View source) {
        super(ui.context, null, 0);
        setId(R.id.track_locator);
        setScaleType(ImageView.ScaleType.CENTER);
        setImageResource(R.drawable.locate_track);
        setElevation(ui.dp(3));
        setContentDescription("定位当前曲目");
        setFocusable(true);
        setVisibility(INVISIBLE);
        Transitions.attachPress(this, .92f);
        glass = new FloatingGlass(this, ui, () -> source, ui.paper, false);
        setBackground(glass);
        bind(ui, ModuleTabs.MUSIC);
    }

    void bind(ShelfUi ui, int module) {
        dark = ui.dark;
        glass.theme(ui);
        var palette = DesignHome.module(module, dark);
        color(palette.accent(), palette.selected());
    }

    private void color(int nextInk, int nextSurface) {
        if (nextInk != ink) {
            ink = nextInk;
            setImageTintList(ColorStateList.valueOf(ink));
        }
        if (nextSurface != surface) {
            surface = nextSurface;
            glass.color(surface, false);
        }
        // Even constant colors need a fresh capture when the page behind us moves.
        invalidate();
    }

    void startTransition() {
        startInk = ink;
        startSurface = surface;
    }

    void follow(int target, float fraction) {
        var palette = DesignHome.module(target, dark);
        color(ColorUtils.blendARGB(startInk, palette.accent(), fraction),
                ColorUtils.blendARGB(startSurface, palette.selected(), fraction));
    }

    void preview(int from, int to, float fraction) {
        var a = DesignHome.module(from, dark);
        var b = DesignHome.module(to, dark);
        color(ColorUtils.blendARGB(a.accent(), b.accent(), fraction),
                ColorUtils.blendARGB(a.selected(), b.selected(), fraction));
    }
}
