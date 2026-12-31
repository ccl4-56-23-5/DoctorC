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
    private final boolean compact;
    private boolean settled;
    private final TextView album, track, elapsed, length;
    private final View chapters;
    private final ImageButton play, previous, next;
    private final MusicTimeline seek;
    private final ProgressBar loading;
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
    private final ImageButton expand;
    private VideoFullscreen fullscreen;

    boolean isFullscreen() { return fullscreen != null && fullscreen.isShowing(); }

    void onHostPause() {
        if (isFullscreen()) fullscreen.holdPausedFrame();
    }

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
        background = new View(ui.context);
        colors = Colors.forMode(ui.dark);
        background.setBackgroundColor(colors.paper());
        var screen = activity.getResources().getConfiguration();
        boolean landscape = screen.screenWidthDp >= 600 && screen.screenWidthDp > screen.screenHeightDp;
        compact = screen.screenHeightDp < 740 || screen.fontScale > 1.2f;
        LinearLayout console = landscape ? ui.row() : ui.column();
        LinearLayout controls = ui.column();
        console.setGravity(landscape ? Gravity.TOP : Gravity.CENTER_HORIZONTAL);
        console.setPadding(0, ui.dp(5), 0, ui.dp(compact ? 6 : 14));

        int deckHeight = ui.dp(Math.max(170, Math.min(TabletLayout.wide(ui) ? 420 : 340, screen.screenHeightDp * (TabletLayout.wide(ui) ? .55f : .405f))));
        deck = new TurntableDeck(ui);
        FrameLayout slot = new FrameLayout(activity);
        view = new LinearLayout(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                // ScrollView supplies the usable height even for its unbounded child.
                // Spend spare space on the turntable after measuring the actual text
                // and controls. Video keeps its fixed aspect; tall content can scroll.
                int available = MeasureSpec.getSize(heightSpec);
                int slotHeight = ShelfUi.WRAP;
                if (!landscape && available > 0 && deck.getVisibility() == View.VISIBLE) {
                    controls.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                    int room = available - console.getPaddingTop() - console.getPaddingBottom()
                            - controls.getMeasuredHeight();
                    slotHeight = Math.min(deckHeight, Math.max(ui.dp(150), room));
                }
                if (slot.getLayoutParams().height != slotHeight) {
                    slot.getLayoutParams().height = slotHeight;
                    console.forceLayout();
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        view.setOrientation(LinearLayout.VERTICAL);
        view.addView(console);
        screenFrame = new FrameLayout(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int w = MeasureSpec.getSize(widthSpec);
                int height = deck.getVisibility() == View.VISIBLE
                        ? (slot.getLayoutParams().height > 0 ? slot.getLayoutParams().height : deckHeight)
                        : (int)Math.round(w / Math.sqrt(2));
                heightSpec = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        android.view.ViewOutlineProvider roundedVideo = new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View target, Outline outline) {
                int w = target.getWidth(), h = target.getHeight();
                ContinuousShape.videoOutline(outline, 0, 0, w, h, ui.dp(CardGeometry.VIDEO_RADIUS_DP));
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
        // Only the frame clips the picture. Letterboxed edges stay square.
        video.setOutlineProvider(null);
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
        loading = new ProgressBar(activity, null, android.R.attr.progressBarStyleSmall);
        loading.setIndeterminateTintList(ColorStateList.valueOf(colors.accent()));
        loading.setContentDescription("正在读取章节");
        loading.setVisibility(View.INVISIBLE);
        screenFrame.addView(loading, new FrameLayout.LayoutParams(ui.dp(32), ui.dp(32), Gravity.CENTER));
        expand = PlayerControls.button(ui, R.drawable.podcast_expand, "全屏", Color.WHITE,
                0x99111923, 48, 24, this::enterFullscreen);
        FrameLayout.LayoutParams expandSize = new FrameLayout.LayoutParams(ui.dp(48), ui.dp(48), Gravity.BOTTOM | Gravity.END);
        expandSize.setMargins(0, 0, ui.dp(8), ui.dp(8));
        screenFrame.addView(expand, expandSize);
        slot.addView(screenFrame, new FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP, Gravity.CENTER));
        console.addView(slot, new LinearLayout.LayoutParams(landscape ? 0 : ShelfUi.MATCH,
                ShelfUi.WRAP, landscape ? 1 : 0));

        controls.setPadding(ui.dp(5), ui.dp(4), ui.dp(5), 0);
        LinearLayout.LayoutParams controlsSize = new LinearLayout.LayoutParams(landscape ? 0 : ShelfUi.MATCH,
                ShelfUi.WRAP, landscape ? 1 : 0);
        if (landscape) controlsSize.setMarginStart(ui.dp(12));
        console.addView(controls, controlsSize);
        LinearLayout metadata = ui.column();
        metadata.setPadding(ui.dp(8), ui.dp(landscape ? 4 : compact ? 10 : 20), ui.dp(8), 0);
        controls.addView(metadata);
        album = metadataText(compact ? 21 : 24, colors.ink(), true);
        if (compact) album.setIncludeFontPadding(false);
        album.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        album.setLetterSpacing(-.018f);
        if (Build.VERSION.SDK_INT >= 28) album.setAccessibilityHeading(true);
        view.setTag(R.id.motion_heading, album);
        metadata.addView(album);
        track = metadataText(compact ? 14 : 15, colors.muted(), false);
        track.setPadding(0, ui.dp(4), 0, 0);
        track.setMinLines(2);
        track.setIncludeFontPadding(false);
        metadata.addView(track);
        if (!compact) ui.spacer(metadata, 4);

        seek = new MusicTimeline(ui, true);
        seek.setContentDescription("播放进度");
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar control, int value, boolean fromUser) {
                if (!fromUser) return;
                seek.stopFollowing();
                long position = playback.getDuration() * value / control.getMax();
                if (dragging) showTime(position, playback.getDuration());
                else playback.seekTo(position);
            }
            @Override public void onStartTrackingTouch(SeekBar control) { dragging = true; seek.dragging(true); }
            @Override public void onStopTrackingTouch(SeekBar control) {
                dragging = false;
                seek.dragging(false);
                playback.seekTo(playback.getDuration() * control.getProgress() / control.getMax());
            }
        });
        metadata.addView(seek, new LinearLayout.LayoutParams(ShelfUi.MATCH, ui.dp(48)));
        LinearLayout times = ui.row();
        times.setPadding(seek.getPaddingLeft(), 0, seek.getPaddingRight(), ui.dp(2));
        elapsed = timeLabel();
        elapsed.setTextColor(colors.accent());
        length = timeLabel();
        length.setGravity(Gravity.END);
        times.addView(elapsed, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        times.addView(length, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        metadata.addView(times);
        ui.spacer(controls, compact ? 6 : 14);

        transport = ui.row();
        transport.setGravity(Gravity.CENTER);
        transport.setClipChildren(false);
        int verticalInset = ui.dp(compact ? 2 : 5);
        transport.setPadding(ui.dp(8), verticalInset, ui.dp(8), verticalInset);
        previous = PlayerControls.button(ui, R.drawable.previous_glyph, "上一集", colors.ink(), colors.control(),
                52, 26, playback::previous);
        play = PlayerControls.button(ui, R.drawable.play_glyph, "播放", ui.dark ? colors.paper() : Color.WHITE,
                colors.accent(), 66, 32, playback::toggle);
        next = PlayerControls.button(ui, R.drawable.next_glyph, "下一集", colors.ink(), colors.control(),
                52, 26, playback::next);
        transport.addView(previous, new LinearLayout.LayoutParams(ui.dp(52), ui.dp(52)));
        LinearLayout.LayoutParams primary = new LinearLayout.LayoutParams(ui.dp(66), ui.dp(66));
        int gap = ui.dp(Math.min(34, Math.max(16, (screen.screenWidthDp - 260) / 4)));
        primary.setMargins(gap, 0, gap, 0);
        transport.addView(play, primary);
        transport.addView(next, new LinearLayout.LayoutParams(ui.dp(52), ui.dp(52)));
        controls.addView(transport);

        ui.spacer(controls, compact ? 10 : 22);
        tools = ui.row();
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        tools.setBackground(surface(ui, colors));
        chapters = utility("章节目录", R.drawable.podcast_chapters, activity::showAudioChapters);
        tools.addView(chapters, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        addDivider();
        View comments = utility("弹幕", R.drawable.podcast_comments, v -> DanmakuOptions.show(activity, ui));
        comments.setContentDescription("内嵌弹幕设置");
        tools.addView(comments, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        addDivider();
        tools.addView(utility("播放设置", R.drawable.podcast_settings, activity::showAudioSettings),
                new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        controls.addView(tools);

        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) { attach(); }
            @Override public void onViewDetachedFromWindow(View view) {
                view.removeCallbacks(warmFullscreen);
                setLoading(false);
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
                (openingTitle!=null || (ready && !playback.getVideoFrameReady()));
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
        int index = playback.getSelected();
        updateText(album, openingTitle != null ? openingTitle : ready ? title : "暂无章节");
        // Loading is a separate status. Never replace an available title while a
        // decoder buffers, and do not borrow the previous archive's chapter.
        String message = revealingSelection ? null : playback.getDisplayChapter();
        if (openingTitle == null && playback.getError() != null) message = playback.getError();
        updateText(track, message == null ? "" : message);
        setLoading(view.isAttachedToWindow() && playback.getBusy() && playback.getError() == null);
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
        PlayerControls.available(previous, ready && index > 0 && !playback.getBusy());
        PlayerControls.available(play, ready && (!playback.getBusy() || playback.getWantsPlayback()));
        PlayerControls.available(next, ready && playback.getCanSkipNext() && !playback.getBusy());
        PlayerControls.available(chapters, ready && !playback.getBusy());
        boolean pause = ready && playback.getWantsPlayback();
        if (showingPause != pause) {
            showingPause = pause;
            PlayerControls.playing(play, pause);
        }
        seek.setEnabled(ready && playback.getCanSeek());
        if (!dragging) {
            long duration = ready ? playback.getDuration() : 0;
            int step = duration <= 0 ? 0 : (int) (seek.getMax() * playback.getPosition() / duration);
            if (step != seek.getProgress())
                seek.follow(step, playback.getPlaying() && step > seek.getProgress()
                        && (step - seek.getProgress()) * duration / seek.getMax() < 1500);
            showTime(ready ? playback.getPosition() : 0, duration);
        }
    }

    private static void updateText(TextView view, String text) {
        if (!TextUtils.equals(view.getText(), text)) view.setText(text);
    }

    private boolean waitingForMedia;
    private final Runnable revealLoading = this::revealLoading;
    private void revealLoading() {
        if (waitingForMedia && view.isAttachedToWindow()) loading.setVisibility(View.VISIBLE);
    }
    private void setLoading(boolean busy) {
        if (waitingForMedia == busy) return;
        waitingForMedia = busy;
        view.removeCallbacks(revealLoading);
        if (busy) view.postDelayed(revealLoading, 450);
        else loading.setVisibility(View.INVISIBLE);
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
        label.setFontFeatureSettings("tnum");
        label.setSingleLine(true);
        return label;
    }

    private TextView metadataText(int size, int color, boolean strong) {
        TextView label = ui.text("", size, color, strong);
        label.setGravity(Gravity.CENTER);
        PlayerControls.wrapMetadata(label);
        return label;
    }

    private void addDivider() {
        View split = new View(ui.context);
        split.setBackgroundColor(colors.border());
        tools.addView(split, new LinearLayout.LayoutParams(ui.dp(1), ui.dp(26)));
    }

    private View utility(String label, int resource, View.OnClickListener click) {
        LinearLayout action = ui.column();
        action.setGravity(Gravity.CENTER);
        action.setMinimumHeight(ui.dp(compact ? 60 : 70));
        int inset = ui.dp(compact ? 5 : 8);
        action.setPadding(0, inset, 0, inset);
        ImageView icon = new ImageView(ui.context);
        icon.setImageResource(resource);
        icon.setImageTintList(ColorStateList.valueOf(colors.accent()));
        action.addView(icon, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
        TextView text = ui.text(label, 13, colors.ink(), true);
        text.setGravity(Gravity.CENTER);
        text.setMaxLines(2);
        text.setIncludeFontPadding(false);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP);
        size.topMargin = ui.dp(compact ? 3 : 5);
        action.addView(text, size);
        text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        action.setContentDescription(label);
        action.setFocusable(true);
        action.setBackground(press(ui, ui.rounded(Color.TRANSPARENT, 14), 14));
        action.setOnClickListener(click);
        Transitions.attachPress(action, .96f);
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
        var background = ui.cardShape(colors.card());
        background.setStroke(ui.dp(1), colors.border());
        return background;
    }

    private static RippleDrawable press(ShelfUi ui, Drawable background, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(ui.dark ? 0x40ffc399 : 0x2dc34a24),
                background, ui.rounded(Color.WHITE, radius));
    }

    enum Symbol { PLAY, PAUSE, PREVIOUS, NEXT, COLLAPSE }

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
