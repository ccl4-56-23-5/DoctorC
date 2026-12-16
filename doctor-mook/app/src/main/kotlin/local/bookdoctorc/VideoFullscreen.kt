package local.bookdoctorc

import android.app.Dialog
import android.graphics.Color
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.roundToInt

/** Only the video output changes here. Playback, audio focus and time stay with ClmPlayback. */
internal class VideoFullscreen(
    activity: MainActivity, private val ui: ShelfUi, private val playback: ClmPlayback,
    private val inline: TextureView
) : Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
    private val root = FrameLayout(activity)
    private val stage = FrameLayout(activity)
    private val video = TextureView(activity)
    private val controls = ui.column()
    private val buttons = ui.row()
    private val slider = SeekBar(activity)
    private val clock = ui.text("", 13, Color.WHITE, false)
    private val observer = Runnable { refresh() }
    private val hideControls = Runnable { if (playback.playing && !dragging) reveal(false) }
    private var dragging = false
    private var shown = true
    private var ratio = 0f

    private fun button(text: String, run: () -> Unit): TextView {
        val button = ui.text(text, 14, Color.WHITE, true)
        button.gravity = Gravity.CENTER
        button.setOnClickListener { run(); if (isShowing) reveal(true) }
        buttons.addView(button, LinearLayout.LayoutParams(0, ui.dp(46f), 1f))
        return button
    }

    private val previous = button("上一节") { playback.previous() }
    private val play = button("暂停") { playback.toggle() }
    private val next = button("下一节") { playback.next() }
    private val rate = button("倍速") {
        val speed = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f).firstOrNull { it > playback.speed } ?: .5f
        playback.updateSettings(speed, playback.intro, playback.outro)
    }

    init {
        button("退出全屏") { dismiss() }
        root.setBackgroundColor(Color.BLACK)
        root.addView(stage, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        stage.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        stage.setOnClickListener { reveal(!shown) }
        controls.setBackgroundColor(0xb8151820.toInt())
        controls.setPadding(ui.dp(12f), ui.dp(6f), ui.dp(12f), ui.dp(6f))
        controls.isClickable = true
        val progress = ui.row()
        progress.gravity = Gravity.CENTER_VERTICAL
        progress.addView(slider, LinearLayout.LayoutParams(0, ui.dp(40f), 1f))
        progress.addView(clock)
        controls.addView(progress)
        controls.addView(buttons)
        stage.addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }
        slider.max = 1000
        slider.contentDescription = "全屏播放进度"
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) time(playback.duration * value / 1000)
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                playback.seekTo(playback.duration * bar.progress / 1000)
                reveal(true)
            }
        })
        setContentView(root)
        window!!.apply {
            setLayout(-1, -1)
            setWindowAnimations(android.R.style.Animation_Dialog)
            WindowCompat.setDecorFitsSystemWindows(this, false)
        }
        setOnDismissListener {
            root.removeCallbacks(hideControls)
            playback.removeObserver(observer)
            playback.detachVideo(video)
            if (inline.isAttachedToWindow) playback.attachVideo(inline)
        }
    }

    override fun onStart() {
        super.onStart()
        WindowCompat.getInsetsController(window!!, root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        playback.attachVideo(video)
        playback.addObserver(observer)
        refresh()
        reveal(true)
    }

    private fun reveal(value: Boolean) {
        shown = value
        root.removeCallbacks(hideControls)
        if (value) controls.visibility = View.VISIBLE
        controls.animate().alpha(if (value) 1f else 0f).setDuration(180)
            .setInterpolator(Transitions.EASE).withEndAction {
                if (!shown) controls.visibility = View.INVISIBLE
            }.start()
        if (value) root.postDelayed(hideControls, 3200)
    }

    private fun fit() {
        if (root.width == 0 || root.height == 0 || ratio <= 0) return
        val rotate = (ratio > 1) != (root.width > root.height)
        val w = if (rotate) root.height else root.width
        val h = if (rotate) root.width else root.height
        stage.rotation = if (rotate) 90f else 0f
        stage.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        video.layoutParams = FrameLayout.LayoutParams(minOf(w, (h * ratio).roundToInt()),
            minOf(h, (w / ratio).roundToInt()), Gravity.CENTER)
    }

    private fun time(ms: Long) {
        clock.text = context.getString(R.string.video_time, AudiobookPage.timestamp(ms / 1000), AudiobookPage.timestamp(playback.duration / 1000))
    }

    private fun refresh() {
        if (ratio != playback.videoRatio && playback.videoRatio > 0) {
            ratio = playback.videoRatio
            fit()
        }
        if (playback.audioOnly || playback.error != null) {
            dismiss()
            return
        }
        video.keepScreenOn = playback.playing
        if (!playback.wantsPlayback && !shown) reveal(true)
        previous.isEnabled = playback.selected > 0
        next.isEnabled = playback.canSkipNext
        previous.alpha = if (previous.isEnabled) 1f else .4f
        next.alpha = if (next.isEnabled) 1f else .4f
        play.text = if (playback.wantsPlayback) "暂停" else "播放"
        rate.text = context.getString(R.string.video_speed, java.text.NumberFormat.getNumberInstance().format(playback.speed))
        slider.isEnabled = playback.canSeek
        if (!dragging) {
            slider.progress = (playback.position * 1000 / playback.duration.coerceAtLeast(1)).toInt()
            time(playback.position)
        }
    }
}
