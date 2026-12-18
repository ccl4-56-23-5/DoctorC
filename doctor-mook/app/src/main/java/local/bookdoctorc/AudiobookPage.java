package local.bookdoctorc;

import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import com.example.clmplayer.LibraryItem;
import java.util.List;
import java.util.Locale;

final class AudiobookPage {
    record Colors(int paper, int card, int ink, int muted, int accent, int border, int control) {
        static Colors forMode(boolean dark) {
            return DesignHome.audio(DesignHome.podcast(dark));
        }

    }

    private final ShelfUi ui;
    private final ClmPlayback playback;
    private final Colors colors;
    final LinearLayout view;
    final View background;
    private final LinearLayout transport, tools;
    private boolean settled;
    private final TextView album, track, elapsed, length;
    private final View chapters;
    private final ImageButton play, previous, next;
    private final SeekBar seek;
    final TurntableDeck deck;
    private final android.view.TextureView video;
    private final FrameLayout screenFrame;
    private final android.widget.ImageView waitingCover;
    private Bitmap waitingBitmap;
    private boolean waitingShown;
    private VideoFullscreen warmed;
    private final Runnable warmFullscreen=this::warmFullscreen;
    private void warmFullscreen() {
        if (settled && ratio>0 && warmed==null && !isFullscreen() && video.isAttachedToWindow())
            warmed=new VideoFullscreen((MainActivity)view.getContext(),ui,playback,video);
    }
    private void scheduleFullscreen(){
        view.removeCallbacks(warmFullscreen);
        if(settled && ratio>0 && warmed==null && !isFullscreen()) view.postOnAnimation(warmFullscreen);
    }
    private float ratio;
    private final TextView expand;
    private VideoFullscreen fullscreen;

    boolean isFullscreen() { return fullscreen != null && fullscreen.isShowing(); }

    boolean exitFullscreen() {
        if (!isFullscreen()) return false;
        fullscreen.dismiss();
        return true;
    }

    void enterFullscreen() {
        if (isFullscreen() || ratio <= 0 || !view.isAttachedToWindow()) return;
        fullscreen = warmed!=null ? warmed : new VideoFullscreen((MainActivity) view.getContext(), ui, playback, video);
        warmed=null;
        fullscreen.show();
    }


    private final Runnable observer = this::refresh;
    private AudiobookCatalog.Preview selectionPreview;
    private Bitmap entranceCover;
    private boolean revealingSelection, dragging, showingPause;
    private long displayedElapsed = -1, displayedLength = Long.MIN_VALUE;

    AudiobookPage(MainActivity activity, ShelfUi ui, ClmPlayback playback) {
        this.ui = ui;
        this.playback = playback;
        view = ui.column();
        background = new View(ui.context);
        colors = Colors.forMode(ui.dark);
        background.setBackgroundColor(colors.paper());
        var screen = activity.getResources().getConfiguration();
        boolean landscape = screen.screenWidthDp >= 600 && screen.screenWidthDp > screen.screenHeightDp;
        LinearLayout console = landscape ? ui.row() : ui.column();
        console.setGravity(landscape ? Gravity.TOP : Gravity.CENTER_HORIZONTAL);
        console.setPadding(0, ui.dp(5), 0, ui.dp(14));
        view.addView(console);

        int deckHeight = ui.dp(Math.max(170, Math.min(TabletLayout.wide(ui) ? 420 : 340, screen.screenHeightDp * (TabletLayout.wide(ui) ? .55f : .405f))));
        deck = new TurntableDeck(ui);
        FrameLayout slot = new FrameLayout(activity);
        screenFrame = new FrameLayout(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int w = MeasureSpec.getSize(widthSpec);
                int height = deck.getVisibility() == View.VISIBLE ? deckHeight : (int)Math.round(w / Math.sqrt(2));
                heightSpec = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        android.view.ViewOutlineProvider roundedVideo = new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View target, Outline outline) {
                int w = target.getWidth(), h = target.getHeight();
                ContinuousShape.outline(outline, 0, 0, w, h, Math.min(ui.dp(18), Math.min(w, h) / 2f));
            }
        };
        view.setTag(R.id.podcast_screen,screenFrame);
        screenFrame.setOutlineProvider(roundedVideo);
        screenFrame.addView(deck);
        video = new android.view.TextureView(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
                // Fit only the texture. Fullscreen uses its actual bounds as the transition endpoint.
                if (ratio > 0) {
                    setMeasuredDimension(Math.min(w, Math.round(h * ratio)), Math.min(h, Math.round(w / ratio)));
                } else super.onMeasure(widthSpec, heightSpec);
            }
        };
        VideoTaps.bind(video, playback);
        video.setOutlineProvider(roundedVideo);
        video.setClipToOutline(true);
        // Keep a live texture under the deck, even while waiting for the first format.
        screenFrame.addView(video, 0, new FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH, Gravity.CENTER));
        screenFrame.addView(new DanmakuLayer(activity,playback),1,
                new FrameLayout.LayoutParams(ShelfUi.MATCH,ShelfUi.MATCH,Gravity.CENTER));
        waitingCover = new android.widget.ImageView(activity);
        waitingCover.setBackgroundColor(colors.control());
        waitingCover.setVisibility(View.INVISIBLE);
        waitingCover.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        waitingCover.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        screenFrame.addView(waitingCover,2,new FrameLayout.LayoutParams(-1,-1));
        expand = ui.text("全屏", 14, Color.WHITE, true);
        expand.setGravity(Gravity.CENTER);
        expand.setBackground(ui.rounded(0xb81a2130, 16));
        expand.setOnClickListener(v -> enterFullscreen());
        FrameLayout.LayoutParams expandSize = new FrameLayout.LayoutParams(ui.dp(66), ui.dp(42), Gravity.BOTTOM | Gravity.END);
        expandSize.setMargins(0, 0, ui.dp(8), ui.dp(8));
        screenFrame.addView(expand, expandSize);
        slot.addView(screenFrame, new FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP, Gravity.CENTER));
        console.addView(slot, new LinearLayout.LayoutParams(landscape ? 0 : ShelfUi.MATCH,
                ShelfUi.WRAP, landscape ? 1 : 0));

        LinearLayout controls = ui.column();
        controls.setPadding(ui.dp(5), ui.dp(4), ui.dp(5), 0);
        LinearLayout.LayoutParams controlsSize = new LinearLayout.LayoutParams(landscape ? 0 : ShelfUi.MATCH,
                ShelfUi.WRAP, landscape ? 1 : 0);
        if (landscape) controlsSize.setMarginStart(ui.dp(12));
        console.addView(controls, controlsSize);
        LinearLayout metadata = ui.column();
        metadata.setPadding(ui.dp(12), ui.dp(18), ui.dp(12), ui.dp(6));
        TextView eyebrow=ui.text("播客   /   正在播放",11,colors.accent(),true);
        eyebrow.setLetterSpacing(.12f);
        eyebrow.setGravity(Gravity.CENTER);
        metadata.addView(eyebrow,new LinearLayout.LayoutParams(-1,-2));
        ui.spacer(metadata,6);
        controls.addView(metadata);
        album = metadataText(24, colors.ink(), true);
        album.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        album.setLetterSpacing(-.018f);
        if (Build.VERSION.SDK_INT >= 28) album.setAccessibilityHeading(true);
        view.setTag(R.id.motion_heading, album);
        metadata.addView(album);
        track = metadataText(15, colors.muted(), false);
        track.setPadding(0, ui.dp(6), 0, 0);
        metadata.addView(track);
        ui.spacer(metadata, 4);

        seek = new SeekBar(activity);
        seek.setContentDescription("播放进度");
        seek.setMax(1000);
        seek.setPaddingRelative(ui.dp(10), 0, ui.dp(10), 0);
        seek.setThumbTintList(ColorStateList.valueOf(colors.accent()));
        seek.setProgressTintList(ColorStateList.valueOf(colors.accent()));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(colors.border()));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar control, int value, boolean fromUser) {
                if (!fromUser) return;
                long position = playback.getDuration() * value / 1000;
                if (dragging) showTime(position, playback.getDuration());
                else playback.seekTo(position);
            }
            @Override public void onStartTrackingTouch(SeekBar control) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar control) {
                dragging = false;
                playback.seekTo(playback.getDuration() * control.getProgress() / 1000);
            }
        });
        metadata.addView(seek, new LinearLayout.LayoutParams(ShelfUi.MATCH, ui.dp(38)));
        LinearLayout times = ui.row();
        times.setPadding(ui.dp(10), 0, ui.dp(10), ui.dp(2));
        elapsed = timeLabel();
        length = timeLabel();
        length.setGravity(Gravity.END);
        times.addView(elapsed, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        times.addView(length, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        metadata.addView(times);
        ui.spacer(controls, 11);

        transport = ui.row();
        transport.setGravity(Gravity.CENTER);
        transport.setClipChildren(false);
        transport.setPadding(ui.dp(8), ui.dp(5), ui.dp(8), ui.dp(5));
        previous = transportButton("上一集", Symbol.PREVIOUS, false, playback::previous);
        play = transportButton("播放", Symbol.PLAY, true, playback::toggle);
        next = transportButton("下一集", Symbol.NEXT, false, playback::next);
        transport.addView(previous, new LinearLayout.LayoutParams(ui.dp(49), ui.dp(49)));
        LinearLayout.LayoutParams primary = new LinearLayout.LayoutParams(ui.dp(60), ui.dp(60));
        primary.setMargins(ui.dp(23), 0, ui.dp(23), 0);
        transport.addView(play, primary);
        transport.addView(next, new LinearLayout.LayoutParams(ui.dp(49), ui.dp(49)));
        controls.addView(transport);

        ui.spacer(controls, 12);
        tools = ui.row();
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setPadding(ui.dp(5), ui.dp(3), ui.dp(5), ui.dp(3));
        tools.setBackground(ui.rounded(colors.control(),24));
        chapters = utility("章节目录", Symbol.LIST, activity::showAudioChapters);
        tools.addView(chapters, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        addDivider();
        View comments = utility("弹幕", Symbol.COMMENTS, v -> DanmakuOptions.show(activity, ui));
        comments.setContentDescription("内嵌弹幕设置");
        tools.addView(comments, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, .78f));
        addDivider();
        tools.addView(utility("播放设置", Symbol.SETTINGS, activity::showAudioSettings),
                new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        controls.addView(tools);

        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) { attach(); }
            @Override public void onViewDetachedFromWindow(View view) {
                view.removeCallbacks(warmFullscreen);
                warmed=null;
                waitingCover.animate().cancel();
                clearPoster();
                waitingShown=false;
                playback.removeObserver(observer);
                if (isFullscreen()) fullscreen.closeImmediately();
                playback.detachVideo(video);
            }
        });
        refresh();
    }

    private void attach() {
        playback.attachVideo(video);
        playback.addObserver(observer);
        refresh();
    }

    void prepare(LibraryItem selection, Bitmap entranceCover) {
        revealingSelection = selection != null;
        selectionPreview = selection == null ? null : playback.getCatalog().preview(selection);
        this.entranceCover = entranceCover;
        if (selection!=null && this.entranceCover==null)
            this.entranceCover=playback.getCatalog().smallPreview(selection).getCover();
        if (selection != null) deck.prepareSelection();
        refresh();
    }

    void settled(boolean value) {
        if (settled == value) return;
        settled = value;
        scheduleFullscreen();
        deck.settled(value);
        transport.invalidate();
        tools.invalidate();
    }

    void playSelection(LibraryItem selection) {
        if (selection == null || !revealingSelection) return;
        revealingSelection = false;
        playback.open(selection);
        refresh();
    }

    private void updatePoster(Bitmap preview,String openingTitle,boolean ready,boolean audioOnly) {
        boolean waiting=!isFullscreen() && !audioOnly && playback.getError()==null &&
                (openingTitle!=null || (ready && ratio>0 && !playback.getVideoFrameReady()));
        if(waiting) {
            if(preview==null && ready)preview=playback.getCover();
            if(preview!=waitingBitmap){
                waitingBitmap=preview;
                waitingCover.setImageBitmap(preview);
            }
            if(!waitingShown){
                waitingCover.animate().cancel();
                waitingCover.setAlpha(1f); // Use View alpha, not ImageView.setAlpha(int) in 0..255.
                waitingCover.setVisibility(View.VISIBLE);
            }
        } else if(waitingShown) {
            waitingCover.animate().cancel();
            if(audioOnly || !ready || isFullscreen())clearPoster();
            else waitingCover.animate().alpha(0).setDuration(125).setInterpolator(Transitions.EASE)
                    .withEndAction(this::clearPoster).start();
        }
        waitingShown=waiting;
    }

    private void clearPoster(){
        waitingCover.setVisibility(View.INVISIBLE);
        waitingCover.setImageDrawable(null);
        waitingBitmap=null;
    }

    private void refresh() {
        String openingTitle = revealingSelection ? selectionPreview.getTitle() : playback.getOpeningTitle();
        // Archive metadata and the first frame arrive on separate clocks. Keep the
        // bitmap through that gap; the ImageView owns it until the fade completes.
        if (openingTitle == null) {
            selectionPreview = null;
            if(playback.getAudioOnly() || playback.getVideoFrameReady() || playback.getError()!=null)
                entranceCover = null;
        }
        String title = playback.getAlbumTitle();
        boolean ready = openingTitle == null && title != null;
        List<String> names = playback.getTrackNames();
        int index = playback.getSelected();
        updateText(album, openingTitle != null ? openingTitle : ready ? title : "暂无章节");
        String message = openingTitle == null ? playback.getError() : "正在读取章节…";
        if (message == null && playback.getBusy()) message = "正在读取章节…";
        if (message == null && ready && index < names.size()) message = names.get(index);
        updateText(track, message == null ? "" : message);
        track.setVisibility(message == null ? View.GONE : View.VISIBLE);
        Bitmap preview = entranceCover != null ? entranceCover
                : selectionPreview == null ? null : selectionPreview.getCover();
        float nextRatio = playback.getVideoRatio();
        if (!ready && nextRatio <= 0 && openingTitle != null) nextRatio = ratio>0 ? ratio : 16f/9f;
        if (ratio != nextRatio) {
            ratio = nextRatio;
            scheduleFullscreen();
            video.requestLayout();
        }
        // A missing video size may just mean that the decoder has not delivered a frame yet.
        boolean audioOnly = ready && playback.getAudioOnly();
        if (audioOnly != (deck.getVisibility() == View.VISIBLE)) {
            screenFrame.requestLayout();
            deck.setVisibility(audioOnly ? View.VISIBLE : View.INVISIBLE);
            screenFrame.setClipToOutline(!audioOnly);
            screenFrame.setBackgroundColor(audioOnly ? Color.TRANSPARENT : Color.BLACK);
        }
        updatePoster(preview,openingTitle,ready,audioOnly);
        expand.setVisibility(ready && ratio > 0 ? View.VISIBLE : View.GONE);
        video.setAlpha(ready && ratio > 0 ? 1f : 0f);
        video.setKeepScreenOn(ratio > 0 && playback.getPlaying());
        deck.update(audioOnly ? playback.getCover() : null, audioOnly && playback.getPlaying());
        enabled(previous, ready && index > 0 && !playback.getBusy());
        enabled(play, ready && (!playback.getBusy() || playback.getWantsPlayback()));
        enabled(next, ready && !playback.getBusy());
        enabled(chapters, ready && !playback.getBusy());
        boolean pause = ready && playback.getWantsPlayback();
        if (showingPause != pause) {
            showingPause = pause;
            play.setContentDescription(pause ? "暂停" : "播放");
            play.setImageDrawable(glyph(pause ? Symbol.PAUSE : Symbol.PLAY, 24, primaryInk()));
        }
        seek.setEnabled(ready && playback.getCanSeek());
        if (!dragging) {
            long duration = ready ? playback.getDuration() : 0;
            seek.setProgress(duration <= 0 ? 0 : (int) (1000 * playback.getPosition() / duration));
            showTime(ready ? playback.getPosition() : 0, duration);
        }
    }

    private static void updateText(TextView view, String text) {
        if (!TextUtils.equals(view.getText(), text)) view.setText(text);
    }

    private static void enabled(View action, boolean active) {
        action.setEnabled(active);
        action.setAlpha(active ? 1 : .44f);
    }

    private void showTime(long position, long lengthMs) {
        long seconds = position / 1000;
        if (displayedElapsed != seconds) {
            displayedElapsed = seconds;
            elapsed.setText(timestamp(seconds));
        }
        long duration = lengthMs > 0 ? lengthMs / 1000 : -1;
        if (displayedLength != duration) {
            displayedLength = duration;
            length.setText(duration >= 0 ? timestamp(duration) : "—");
        }
    }

    static String timestamp(long seconds) {
        if (seconds >= 3600) return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private TextView timeLabel() {
        TextView label = ui.text("", 12, colors.muted(), false);
        label.setTypeface(Typeface.MONOSPACE);
        label.setSingleLine(true);
        return label;
    }

    private TextView metadataText(int size, int color, boolean strong) {
        TextView label = ui.text("", size, color, strong);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(2);
        label.setEllipsize(TextUtils.TruncateAt.END);
        return label;
    }

    private GradientDrawable gradient(GradientDrawable.Orientation direction, int top, int bottom, int radius) {
        GradientDrawable background = new ContinuousShape(direction, new int[]{top, bottom});
        background.setCornerRadius(ui.dp(radius));
        return background;
    }

    private int primaryInk() { return ui.dark ? 0xff19232a : Color.WHITE; }

    private ImageButton transportButton(String label, Symbol symbol, boolean primary, Runnable click) {
        ImageButton action = new ImageButton(ui.context);
        action.setContentDescription(label);
        action.setImageDrawable(glyph(symbol, primary ? 24 : 18, primary ? primaryInk() : colors.ink()));
        action.setScaleType(ImageView.ScaleType.CENTER);
        action.setPadding(0, 0, 0, 0);
        action.setOnClickListener(v -> click.run());
        action.setStateListAnimator(null);
        GradientDrawable disk = new GradientDrawable();
        disk.setShape(GradientDrawable.OVAL);
        disk.setColor(primary ? colors.accent() : colors.control());
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        action.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), disk, mask));
        return action;
    }

    private void addDivider() {
        View split = new View(ui.context);
        split.setBackgroundColor(colors.border());
        tools.addView(split, new LinearLayout.LayoutParams(ui.dp(1), ui.dp(18)));
    }

    private View utility(String label, Symbol symbol, View.OnClickListener click) {
        LinearLayout action = ui.row();
        action.setGravity(Gravity.CENTER);
        action.setMinimumHeight(ui.dp(48));
        ImageView icon = new ImageView(ui.context);
        icon.setImageDrawable(glyph(symbol, 18, colors.accent()));
        action.addView(icon, new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));
        TextView text = ui.text(label, 13, colors.accent(), true);
        text.setGravity(Gravity.CENTER);
        text.setMaxLines(2);
        text.setIncludeFontPadding(false);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(ShelfUi.WRAP, ShelfUi.WRAP);
        size.setMarginStart(ui.dp(4));
        action.addView(text, size);
        action.setContentDescription(label);
        action.setBackground(press(ui, ui.rounded(Color.TRANSPARENT, 24), 24));
        action.setOnClickListener(click);
        return action;
    }

    static TextView button(ShelfUi ui, Colors colors, String label, Runnable click) {
        TextView action = ui.action(label, click);
        action.setTextColor(colors.accent());
        action.setSingleLine(true);
        action.setEllipsize(TextUtils.TruncateAt.END);
        action.setPadding(ui.dp(4), 0, ui.dp(4), 0);
        action.setBackground(press(ui, ui.rounded(Color.TRANSPARENT, 11), 11));
        return action;
    }

    static GradientDrawable surface(ShelfUi ui, Colors colors) {
        var background = ui.rounded(colors.card(), 17);
        background.setStroke(ui.dp(1), colors.border());
        return background;
    }

    private static RippleDrawable press(ShelfUi ui, Drawable background, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(ui.dark ? 0x40ffc399 : 0x2dc34a24),
                background, ui.rounded(Color.WHITE, radius));
    }

    private Drawable glyph(Symbol symbol, int size, int ink) {
        return new PlayerGlyph(symbol, ui.dp(size), ink);
    }

    enum Symbol { PLAY, PAUSE, PREVIOUS, NEXT, SETTINGS, COMMENTS, LIST, COLLAPSE }

    static final class PlayerGlyph extends Drawable {
        private final Symbol symbol;
        private final int size;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();

        PlayerGlyph(Symbol symbol, int size, int ink) {
            this.symbol = symbol;
            this.size = size;
            paint.setColor(ink);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(1.7f);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

        @Override public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            canvas.save();
            canvas.translate(bounds.left, bounds.top);
            canvas.scale(bounds.width() / 24f, bounds.height() / 24f);
            paint.setStyle(Paint.Style.STROKE);
            switch (symbol) {
                case COLLAPSE -> {
                    paint.setStrokeWidth(2.1f);
                    for (int corner = 0; corner < 4; corner++) {
                        shape.rewind();
                        shape.moveTo(3, 9);
                        shape.lineTo(9, 9);
                        shape.lineTo(9, 3);
                        canvas.drawPath(shape, paint);
                        canvas.rotate(90, 12, 12);
                    }
                }
                case PLAY -> triangle(canvas, 8, 20, 5, 19);
                case PAUSE -> {
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawRoundRect(6, 5, 10, 19, 1, 1, paint);
                    canvas.drawRoundRect(14, 5, 18, 19, 1, 1, paint);
                }
                case PREVIOUS -> {
                    canvas.drawLine(5, 5, 5, 19, paint);
                    triangle(canvas, 19, 7, 5, 19);
                }
                case NEXT -> {
                    canvas.drawLine(19, 5, 19, 19, paint);
                    triangle(canvas, 5, 17, 5, 19);
                }
                case SETTINGS -> {
                    paint.setStrokeWidth(2);
                    canvas.drawCircle(12, 12, 7, paint);
                    canvas.drawCircle(12, 12, 2.6f, paint);
                    paint.setStrokeWidth(3);
                    for (int i=0; i<8; i++) {
                        canvas.drawLine(12, 4, 12, 2.6f, paint);
                        canvas.rotate(45, 12, 12);
                    }
                }
                case COMMENTS -> {
                    canvas.drawRoundRect(2, 4, 22, 20, 4, 4, paint);
                    canvas.drawLine(6, 10, 13, 10, paint);
                    canvas.drawLine(11, 14, 18, 14, paint);
                }
                case LIST -> {
                    for (int y = 6; y <= 18; y += 6) {
                        canvas.drawPoint(4, y, paint);
                        canvas.drawLine(8, y, 20, y, paint);
                    }
                }
            }
            canvas.restore();
        }

        private void triangle(Canvas canvas, float back, float tip, float top, float bottom) {
            paint.setStyle(Paint.Style.FILL);
            shape.rewind();
            shape.moveTo(back, top);
            shape.lineTo(tip, (top + bottom) / 2);
            shape.lineTo(back, bottom);
            shape.close();
            canvas.drawPath(shape, paint);
        }

    }

}
