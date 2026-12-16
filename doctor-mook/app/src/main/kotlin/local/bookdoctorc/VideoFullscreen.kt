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
) : Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen) {
    private val root = FrameLayout(activity)
    private val stage = FrameLayout(activity)
    private val video = TextureView(activity)
    private val controls = FrameLayout(activity)
    private val buttons = ui.row()
    private val shade = View(activity)
    private var fraction = 0f
    private var motion: android.animation.ValueAnimator? = null
    private var closing = false
    private val start = IntArray(2)
    private val origin = IntArray(2)
    private val radius = ui.dp(18f)
    private val outline = object : android.view.ViewOutlineProvider() {
        override fun getOutline(view: View, out: android.graphics.Outline) {
            out.setRoundRect(0, 0, view.width, view.height, radius * (1 - fraction))
        }
    }
    private val slider = SeekBar(activity)
    private val clock = ui.text("", 13, Color.WHITE, false)
    private val observer = Runnable { refresh() }
    private val hideControls = Runnable { if (playback.playing && !dragging) reveal(false) }
    private var dragging = false
    private var shown = true
    private var ratio = 0f

    private fun button(text: String, corner: Int = 0, run: () -> Unit): TextView {
        val button = ui.text(text, 14, Color.WHITE, true)
        button.gravity = Gravity.CENTER
        button.setOnClickListener { run(); if (isShowing) reveal(true) }
        button.background = ui.rounded(0xb51a2130.toInt(), 24)
        button.setSingleLine()
        if (corner == 0) {
            buttons.addView(button, LinearLayout.LayoutParams(ui.dp(74f), ui.dp(48f)).apply {
                setMargins(ui.dp(5f), 0, ui.dp(5f), 0)
            })
        } else controls.addView(button, FrameLayout.LayoutParams(ui.dp(92f), ui.dp(48f), Gravity.TOP or corner))
        return button
    }

    private val previous = button("上一节") { playback.previous() }
    private val play = button("暂停") { playback.toggle() }
    private val next = button("下一节") { playback.next() }
    private val rate = button("倍速", Gravity.END) {
        val speed = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f).firstOrNull { it > playback.speed } ?: .5f
        playback.updateSettings(speed, playback.intro, playback.outro)
    }

    init {
        button("退出全屏", Gravity.START) { dismiss() }
        shade.setBackgroundColor(Color.BLACK)
        root.addView(shade, FrameLayout.LayoutParams(-1, -1))
        video.outlineProvider = outline
        video.clipToOutline = true
        root.addView(stage, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        stage.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        stage.setOnClickListener { reveal(!shown) }
        controls.setPadding(ui.dp(28f), ui.dp(22f), ui.dp(28f), ui.dp(22f))
        clock.background = ui.rounded(0x99101620.toInt(), 16)
        clock.setPadding(ui.dp(12f), ui.dp(6f), ui.dp(12f), ui.dp(6f))
        controls.addView(clock, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = ui.dp(42f)
        })
        slider.progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        slider.thumbTintList = slider.progressTintList
        slider.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x66ffffff)
        controls.addView(slider, FrameLayout.LayoutParams(-1, ui.dp(44f), Gravity.BOTTOM))
        controls.addView(buttons, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        stage.addView(controls, FrameLayout.LayoutParams(-1, -1))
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
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setWindowAnimations(0)
            WindowCompat.setDecorFitsSystemWindows(this, false)
        }
        setOnDismissListener {
            motion?.cancel()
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
        inline.getLocationOnScreen(start)
        shade.alpha = 0f
        stage.alpha = 0f
        playback.attachVideo(video)
        playback.addObserver(observer)
        refresh()
        if (!closing) {
            reveal(true)
            root.post { if (isShowing && !closing) animateTo(1f) }
        }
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
        root.getLocationOnScreen(origin)
        stage.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        video.layoutParams = FrameLayout.LayoutParams(minOf(w, (h * ratio).roundToInt()),
            minOf(h, (w / ratio).roundToInt()), Gravity.CENTER)
        transform()
    }

    private fun transform() {
        if (root.width == 0 || video.layoutParams.width <= 0) return
        val remaining = 1f - fraction
        val scale = fraction + remaining * inline.width / video.layoutParams.width
        stage.rotation = if ((ratio > 1) != (root.width > root.height)) 90f * fraction else 0f
        stage.scaleX = scale
        stage.scaleY = scale
        stage.translationX = remaining * (start[0] - origin[0] + (inline.width - root.width) / 2f)
        stage.translationY = remaining * (start[1] - origin[1] + (inline.height - root.height) / 2f)
        stage.alpha = (fraction * 5).coerceAtMost(1f)
        shade.alpha = fraction
        controls.visibility = if (shown && fraction > .86f) View.VISIBLE else View.INVISIBLE
        video.invalidateOutline()
    }

    private fun animateTo(target: Float) {
        motion?.cancel()
        motion = android.animation.ValueAnimator.ofFloat(fraction, target).apply {
            duration = (380 * kotlin.math.abs(target - fraction)).toLong()
            interpolator = Transitions.EASE
            addUpdateListener {
                fraction = it.animatedValue as Float
                transform()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (target == 0f && fraction == 0f) closeImmediately()
                }
            })
            start()
        }
    }

    override fun dismiss() {
        if (closing) return
        closing = true
        if (!inline.isAttachedToWindow || fraction == 0f) closeImmediately()
        else {
            inline.getLocationOnScreen(start)
            animateTo(0f)
        }
    }

    fun closeImmediately() {
        closing = true
        motion?.removeAllListeners()
        motion?.cancel()
        super.dismiss()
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
