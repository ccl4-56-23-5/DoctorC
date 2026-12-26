package local.bookdoctorc;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.text.LineBreaker;
import android.text.TextUtils;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

/** Keep the touch target independent of the optically sized transport glyph. */
final class PlayerControls {
    private PlayerControls() {}

    // Balance the two available lines without inserting breaks in the stored
    // title, the accessibility label, or the text shared with the media session.
    static void wrapMetadata(TextView label) {
        label.setMaxLines(2);
        label.setBreakStrategy(LineBreaker.BREAK_STRATEGY_BALANCED);
        label.setEllipsize(TextUtils.TruncateAt.END);
    }

    private static GradientDrawable circle(int color) {
        GradientDrawable disk = new GradientDrawable();
        disk.setShape(GradientDrawable.OVAL);
        disk.setColor(color);
        return disk;
    }

    static ImageButton button(ShelfUi ui, int resource, String label, int ink, int fill,
                              int touchHeight, int iconSize, Runnable click) {
        ImageButton button = new ImageButton(ui.context);
        button.setImageResource(resource);
        button.setContentDescription(label);
        button.setImageTintList(ColorStateList.valueOf(ink));
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setStateListAnimator(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf((ink & 0xffffff) | 0x26000000),
                fill == Color.TRANSPARENT ? null : circle(fill), circle(Color.WHITE)));
        int inset = ui.dp((touchHeight - iconSize) / 2f);
        button.setPadding(0, inset, 0, inset);
        button.setMinimumHeight(ui.dp(48));
        button.setMinimumWidth(ui.dp(48));
        button.setFocusable(true);
        button.setOnClickListener(v -> click.run());
        Transitions.attachPress(button, .93f);
        return button;
    }

    static void playing(ImageButton button, boolean playing) {
        button.setImageResource(playing ? R.drawable.pause_glyph : R.drawable.play_glyph);
        button.setContentDescription(playing ? "暂停" : "播放");
    }

    static void available(android.view.View action, boolean enabled) {
        if (action.isEnabled() == enabled) return;
        action.setEnabled(enabled);
        action.setAlpha(enabled ? 1f : .36f);
    }
}
