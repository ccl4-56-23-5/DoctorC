package local.bookdoctorc

import android.app.Dialog
import android.content.pm.ActivityInfo
import android.view.GestureDetector
import android.view.WindowManager
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.ImageButton
import local.bookdoctorc.AudiobookPage.Symbol
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.roundToInt

internal object FullscreenMotion {
    // Project the measured inline gaps back into the moving stage's coordinates.
    // After the stage transform each gap is exactly (1 - progress) of its final size.
    fun insetScale(progress: Float, scale: Float) = (1f - progress) / scale.coerceAtLeast(.0001f)

    fun translation(start: Int, stageStart: Int, stageSize: Int, pictureStart: Int,
                    pictureSize: Int, targetSize: Int, progress: Float): Float {
        val pivot = stageSize * .5f
        val offset = (pictureStart + pictureSize * .5f - pivot) * targetSize / pictureSize
        return (start + targetSize * .5f - stageStart - pivot - offset) * (1f - progress)
    }

    // Normalized critically damped step. Velocity is in progress units per segment.
    fun position(from: Float, to: Float, t: Float, velocity: Float): Float {
        if (t <= 0f) return from
        if (t >= 1f) return to
        val u = if (velocity == 0f) ((t - .01f) / .99f).coerceAtLeast(0f) else t
        val x = 8.712f * u
        val decay = kotlin.math.exp(-x)
        val step = (1f - (1f + x) * decay) / (1f - 9.712f * kotlin.math.exp(-8.712f))
        val tangent = velocity.coerceIn(-3f, 3f) * u * decay * (1f - u)
        return (from + (to - from) * step + tangent).coerceIn(0f, 1f)
    }

    fun ramp(t: Float): Float {
        val p = t.coerceIn(0f, 1f)
        return p * p * (3f - 2f * p)
    }
}

internal object VideoTaps {
    @JvmStatic
    @JvmOverloads fun bind(view: View, playback: ClmPlayback, swipe: VideoSwipe?=null) {
        val detector = GestureDetector(view.context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (view.isShown && playback.videoRatio > 0f) playback.toggle()
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (view.isShown && view.hasOnClickListeners()) view.performClick()
                return true
            }
        })
        detector.setIsLongpressEnabled(false)
        view.setOnTouchListener { _, event ->
            if(swipe?.handle(view,event)==true){
                if(event.actionMasked==MotionEvent.ACTION_MOVE){
                    val cancel=MotionEvent.obtain(event)
                    cancel.action=MotionEvent.ACTION_CANCEL
                    detector.onTouchEvent(cancel)
                    cancel.recycle()
                }
                true
            } else detector.onTouchEvent(event)
        }
    }
}

/** Only the video output changes here. Playback, audio focus and time stay with ClmPlayback. */
internal class VideoFullscreen(
    private val activity: MainActivity, private val ui: ShelfUi, private val playback: ClmPlayback,
    private val inline: TextureView
) : Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen) {
    private val root = object : FrameLayout(activity) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            // Measure the final rotated stage in the first pass, before the texture exists.
            sizeStage(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec))
            super.onMeasure(widthSpec, heightSpec)
        }
    }
    private var originalRotation = 0
    private var startedWide = false
    private var ownsOrientation = false
    private var returnPending = false
    private val resumeReturn = Runnable {
        if (returnPending && isShowing) {
            returnPending = false
            inline.getLocationOnScreen(start)
            animateTo(0f)
        }
    }
    // This one path owns the bars, corners and the live texture. A portrait clip can
    // have side bars wider than the fullscreen stage once projected into local space.
    private val stage = object : FrameLayout(activity) {
        private val frame = android.graphics.Path()
        private val black = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
        }
        override fun drawChild(canvas: android.graphics.Canvas, child: View, drawingTime: Long): Boolean {
            // Floating controls own their fade and may sit outside the video bounds.
            if (child === controlLayer || fraction >= 1f || video.width == 0 || inline.width == 0)
                return super.drawChild(canvas, child, drawingTime)
            val sx = FullscreenMotion.insetScale(fraction, scaleX)
            val sy = FullscreenMotion.insetScale(fraction, scaleY)
            frame.rewind()
            ContinuousShape.cardPath(frame,
                video.left - inline.left * sx, video.top - inline.top * sy,
                video.right + (destination.width - inline.right) * sx,
                video.bottom + (destination.height - inline.bottom) * sy,
                CardGeometry.videoExtent(radius * minOf(sx, sy)))
            if (child === video) canvas.drawPath(frame, black)
            val saved = canvas.save()
            canvas.clipPath(frame)
            val more = super.drawChild(canvas, child, drawingTime)
            canvas.restoreToCount(saved)
            return more
        }
    }
    // Keep the target measured and its texture attached, but hide the entire old frame.
    private val destination = inline.parent as FrameLayout
    private val video = TextureView(activity)
    private var handedOff = false
    private val still = android.widget.ImageView(activity).apply {
        scaleType = android.widget.ImageView.ScaleType.FIT_XY
        outlineProvider = null
        visibility = View.INVISIBLE
    }
    private val comments=DanmakuLayer(activity,playback)
    private val controlLayer = FrameLayout(activity)
    private val controls = FrameLayout(activity)
    private var velocity = 0f
    private var sampledAt = 0L
    private var dragShade = 0f
    private var dragControls = 0f
    private val buttons = ui.row()
    private var backHandler: android.window.OnBackInvokedCallback? = null
    private var backStart = 1f
    private var trackingBack = false
    private var edgeX = 0f
    private var edgeY = 0f
    private var edgeSign = 0
    private var verticalEdge = false
    private var edgeDrag = false
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private val shade = View(activity)
    private var fraction = 0f
    private var motion: android.animation.ValueAnimator? = null
    private var closing = false
    private val start = IntArray(2)
    private val origin = IntArray(2)
    private val radius = ui.dp(CardGeometry.VIDEO_RADIUS_DP.toFloat())
    private val slider = SeekBar(activity)
    private val clock = ui.text("", 13, Color.WHITE, false)
    private val observer = Runnable { refresh() }
    private val hideControls = Runnable { if (playback.playing && !dragging) reveal(false) }
    private var dragging = false
    private var shown = true
    private var ratio = 0f

    private fun glyph(symbol: Symbol) =
        AudiobookPage.PlayerGlyph(symbol, ui.dp(26f), Color.WHITE)

    private fun icon(symbol: Symbol, label: String, action: () -> Unit): ImageButton {
        val button = ImageButton(context)
        button.contentDescription = label
        button.setImageDrawable(glyph(symbol))
        button.background = null
        button.setPadding(0, 0, 0, 0)
        button.scaleType = android.widget.ImageView.ScaleType.CENTER
        button.setOnClickListener { action(); if (!closing) reveal(true) }
        Transitions.attachPress(button, .9f)
        val side = ui.dp(48f)
        if (symbol == Symbol.COLLAPSE) {
            controls.addView(button, FrameLayout.LayoutParams(side, side, Gravity.TOP or Gravity.START))
        } else {
            buttons.addView(button, LinearLayout.LayoutParams(side, side).apply { marginEnd = ui.dp(6f) })
        }
        return button
    }

    private val previous = icon(Symbol.PREVIOUS, "上一节") { playback.previous() }
    private val play = icon(Symbol.PLAY, "播放") { playback.toggle() }
    private val next = icon(Symbol.NEXT, "下一节") { playback.next() }
    private val rate = ui.text("", 15, Color.WHITE, true)
    private var showingPause = false
    private var displayedSpeed = -1f
    private var rates: View? = null
    private fun hideRates() {
        val panel=rates ?: return
        rates=null
        panel.animate().alpha(0f).translationY(ui.dp(10f).toFloat()).setDuration(145)
            .setInterpolator(Transitions.EASE).withEndAction { controlLayer.removeView(panel) }.start()
        reveal(true)
    }
    private fun showRates() {
        if (rates != null) return
        root.removeCallbacks(hideControls)
        val pane=FrameLayout(activity)
        rates=pane
        pane.setOnClickListener { hideRates() }
        val row=ui.row()
        row.background=ui.rounded(0xf0212b39.toInt(),20)
        val pad=ui.dp(6f)
        row.setPadding(pad,pad,pad,pad)
        for (speed in listOf(.5f,.75f,1f,1.25f,1.5f,1.75f,2f)) {
            val selected=speed==playback.speed
            val item=ui.text(MusicRates.title(speed),14,if(selected) 0xff182634.toInt() else Color.WHITE,selected)
            item.setSingleLine()
            item.gravity=Gravity.CENTER
            if (selected) item.background=ui.rounded(0xffffaa80.toInt(),15)
            item.setOnClickListener {
                playback.updateSettings(speed,playback.intro,playback.outro)
                hideRates()
            }
            row.addView(item,LinearLayout.LayoutParams(0,ui.dp(44f),1f))
        }
        val size=FrameLayout.LayoutParams(minOf(stage.width-ui.dp(24f),ui.dp(482f)),-2,Gravity.BOTTOM or Gravity.END)
        size.marginEnd=ui.dp(12f)
        size.bottomMargin=ui.dp(112f)
        pane.addView(row,size)
        controlLayer.addView(pane,FrameLayout.LayoutParams(-1,-1))
        pane.alpha=0f
        pane.translationY=ui.dp(16f).toFloat()
        pane.animate().alpha(1f).translationY(0f).setDuration(230).setInterpolator(Transitions.EASE).start()
    }

    init {
        icon(Symbol.COLLAPSE, "退出全屏") { dismiss() }
        rate.gravity = Gravity.CENTER
        rate.setSingleLine()
        rate.contentDescription = "播放倍速"
        rate.setOnClickListener { showRates() }
        Transitions.attachPress(rate, .94f)
        shade.setBackgroundColor(Color.BLACK)
        root.addView(shade, FrameLayout.LayoutParams(-1, -1))
        root.clipChildren = false
        stage.clipChildren = false
        video.outlineProvider = null
        root.addView(stage, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        stage.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        stage.addView(still, FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
        stage.addView(comments, FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
        stage.setOnClickListener { reveal(!shown) }
        controls.background=android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x99000000.toInt(),0,0,0,0))
        (controls.getChildAt(0).layoutParams as FrameLayout.LayoutParams).apply {
            marginStart=ui.dp(18f); topMargin=ui.dp(10f)
        }
        clock.setPadding(ui.dp(6f),0,0,0)
        val timeline = ui.row()
        timeline.gravity = Gravity.CENTER_VERTICAL
        timeline.addView(clock, LinearLayout.LayoutParams(-2, -2))
        timeline.addView(slider, LinearLayout.LayoutParams(0, ui.dp(48f), 1f))
        slider.progressTintList = android.content.res.ColorStateList.valueOf(0xffff9968.toInt())
        slider.thumbTintList = slider.progressTintList
        slider.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x66ffffff)
        val actions = ui.row()
        actions.gravity = Gravity.CENTER_VERTICAL
        actions.addView(buttons, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(DanmakuOptions.button(activity,ui).apply { setTextColor(Color.WHITE) },LinearLayout.LayoutParams(ui.dp(68f),ui.dp(48f)).apply { marginEnd=ui.dp(10f) })
        actions.addView(rate, LinearLayout.LayoutParams(ui.dp(94f), ui.dp(48f)))
        val bottom = ui.column()
        bottom.background=android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0,0x84000000.toInt(),0xdb000000.toInt()))
        bottom.setPadding(ui.dp(18f),ui.dp(17f),ui.dp(18f),ui.dp(12f))
        bottom.setOnClickListener { reveal(true) }
        bottom.addView(timeline, LinearLayout.LayoutParams(-1, -2))
        bottom.addView(actions, LinearLayout.LayoutParams(-1, -2))
        controls.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        controlLayer.alpha = 0f
        controlLayer.addView(controls, FrameLayout.LayoutParams(-1, -1))
        stage.addView(controlLayer, FrameLayout.LayoutParams(-1, -1))
        val hint=ui.text("",16,Color.WHITE,true).apply {
            gravity=Gravity.CENTER
            setPadding(ui.dp(20f),ui.dp(12f),ui.dp(20f),ui.dp(12f))
            background=ui.rounded(0xcc172636.toInt(),20)
            visibility=View.GONE
        }
        controlLayer.addView(hint,FrameLayout.LayoutParams(-2,-2,Gravity.CENTER))
        VideoTaps.bind(stage,playback,VideoSwipe(activity,window!!,playback,hint){
            !trackingBack && !edgeDrag && fraction>=.99f && !closing && !dragging
        })
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            fit()
            if (returnPending && (root.width > root.height) == startedWide) {
                root.removeCallbacks(resumeReturn)
                root.postOnAnimation(resumeReturn)
            }
        }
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
            releaseOrientation()
            stopMotion()
            pausedFrame = null
            still.setImageDrawable(null)
            root.removeCallbacks(hideControls)
            playback.removeObserver(observer)
            restoreInline()
        }
    }

    // Hold a small asynchronous copy of just the source frame during the output change.
    // Neither the UI thread nor the motion waits for a readback.
    private fun bridgeFrame() {
        val texture = inline.surfaceTexture ?: return
        if (inline.width < 1 || inline.height < 1) return
        val w = minOf(480, inline.width)
        val image = android.graphics.Bitmap.createBitmap(w, maxOf(1, w * inline.height / inline.width),
            android.graphics.Bitmap.Config.ARGB_8888)
        val source = android.view.Surface(texture)
        try {
            android.view.PixelCopy.request(source, image, { result ->
                source.release()
                if (result == android.view.PixelCopy.SUCCESS && isShowing && !closing &&
                    (!handedOff || !playback.videoFrameReady)) {
                    still.setImageBitmap(image)
                    still.visibility = View.VISIBLE
                }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) { source.release() }
    }
    private fun startOutput() {
        if (closing || handedOff || !video.isAvailable) return
        video.surfaceTextureListener = null
        handedOff = true
        playback.attachVideo(video)
        if (fraction == 0f && !trackingBack) animateTo(1f)
    }

    private data class PausedFrame(val source: android.net.Uri?, val chapter: Int, val time: Long)
    private var pausedFrame: PausedFrame? = null

    // A stopped window can lose the texture while a paused decoder has no more
    // frames to send. Keep just this frame in the existing transition layer.
    fun holdPausedFrame() {
        if (closing || pausedFrame != null || !handedOff || !playback.videoFrameReady ||
            playback.wantsPlayback || !video.isAvailable || video.width < 1 || video.height < 1) return
        val scale = minOf(1f, 1280f / maxOf(video.width, video.height))
        val image = video.getBitmap(maxOf(1, (video.width * scale).roundToInt()),
            maxOf(1, (video.height * scale).roundToInt())) ?: return
        pausedFrame = PausedFrame(playback.displayItem?.uri, playback.selected, playback.position)
        still.setImageBitmap(image)
        still.visibility = View.VISIBLE
    }

    override fun onStart() {
        super.onStart()
        // This dialog is prewarmed. Only the actual entry has current window geometry.
        originalRotation = activity.window.attributes.rotationAnimation
        startedWide = PageOrientation.returnWide(activity.pageOrientation(),
            activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        ownsOrientation = true
        if (Build.VERSION.SDK_INT >= 33) installBackHandler()
        WindowCompat.getInsetsController(window!!, root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        inline.getLocationOnScreen(start)
        shade.alpha = 0f
        stage.alpha = .01f
        bridgeFrame()
        playback.addObserver(observer)
        refresh()
        if (closing) return
        reveal(true)
        // Media3 owns the listener after handoff. Never clear its listener on detach.
        if (video.isAvailable) startOutput()
        else video.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: android.graphics.SurfaceTexture,w: Int,h: Int) {
                video.postOnAnimation { if (isShowing) startOutput() }
            }
            override fun onSurfaceTextureSizeChanged(t: android.graphics.SurfaceTexture,w: Int,h: Int) {}
            override fun onSurfaceTextureUpdated(t: android.graphics.SurfaceTexture) {}
            override fun onSurfaceTextureDestroyed(t: android.graphics.SurfaceTexture) = true
        }
    }

    @RequiresApi(33)
    private fun installBackHandler() {
        val callback = if (Build.VERSION.SDK_INT >= 34) predictiveBack()
            else android.window.OnBackInvokedCallback { dismiss() }
        backHandler = callback
        onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
    }

    @RequiresApi(34)
    private fun predictiveBack() = object : android.window.OnBackAnimationCallback {
        override fun onBackStarted(event: android.window.BackEvent) {
            if (rates != null) return
            edgeSign = 0
            edgeDrag = false
            beginBack()
        }

        override fun onBackProgressed(event: android.window.BackEvent) {
            if (!trackingBack || closing) return
            dragTo(event.progress)
        }

        override fun onBackCancelled() {
            if (!trackingBack || closing) return
            trackingBack = false
            animateTo(1f)
        }

        override fun onBackInvoked() = dismiss()
    }

    private fun beginBack() {
        if (closing) return
        stopMotion()
        dragShade = shade.alpha
        dragControls = controlLayer.alpha
        trackingBack = true
        backStart = fraction
        inline.getLocationOnScreen(start)
    }

    private fun dragTo(progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        shade.alpha = dragShade * (1f - FullscreenMotion.ramp(p / .94f))
        controlLayer.alpha = dragControls * (1f - FullscreenMotion.ramp(p / .36f))
        sample(backStart * (1f - .82f * p))
    }

    // Immersive mode can deliver an edge swipe as touch input. The stage
    // can also be rotated relative to the system gesture coordinates.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (closing) return true
        if (rates != null) return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                edgeX = event.x
                edgeY = event.y
                val edge = ui.dp(18f)
                verticalEdge = stage.rotation == 90f && edgeX >= edge && edgeX <= root.width - edge
                val position = if (verticalEdge) edgeY else edgeX
                val extent = if (verticalEdge) root.height else root.width
                edgeSign = when {
                    trackingBack || fraction < .99f -> 0
                    position < edge -> 1
                    position > extent - edge -> -1
                    else -> 0
                }
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (edgeSign != 0) {
                val dx = event.x - edgeX
                val dy = event.y - edgeY
                val distance = edgeSign * (if (verticalEdge) dy else dx)
                val cross = kotlin.math.abs(if (verticalEdge) dx else dy)
                if (!edgeDrag && (cross > slop && cross >= distance || dragging)) edgeSign = 0
                if (!edgeDrag && edgeSign != 0 && distance > slop && distance > cross) {
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    edgeDrag = true
                    beginBack()
                }
                if (edgeDrag) {
                    val span = minOf(root.width, root.height) * .46f
                    dragTo(distance / span)
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        edgeSign = 0
                        edgeDrag = false
                        trackingBack = false
                        if (distance >= minOf(ui.dp(64f).toFloat(), span * .4f)) dismiss()
                        else animateTo(1f)
                    }
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                edgeSign = 0
                if (edgeDrag) {
                    edgeDrag = false
                    trackingBack = false
                    animateTo(1f)
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onStop() {
        if (Build.VERSION.SDK_INT >= 33) {
            backHandler?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backHandler = null
        }
        super.onStop()
    }

    private fun reveal(value: Boolean) {
        shown = value
        root.removeCallbacks(hideControls)
        if (value) controls.visibility = View.VISIBLE
        controls.animate().alpha(if (value) 1f else 0f).setDuration(180)
            .setInterpolator(Transitions.EASE).withEndAction {
                if (!shown) controls.visibility = View.INVISIBLE
            }.start()
        if (value && rates == null) root.postDelayed(hideControls, 3200)
    }

    private fun followVideoOrientation() {
        if (closing || !isShowing || ratio <= 0f || activity.isInMultiWindowMode) return
        val orientation = if (ratio > 1f) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        if (activity.requestedOrientation == orientation) return
        // The stage already turned during the transition. Let the OS take over
        // the real screen axes so neither horizontal edge is the Home edge.
        for (target in listOfNotNull(activity.window, window)) {
            target.attributes = target.attributes.apply {
                rotationAnimation = WindowManager.LayoutParams.ROTATION_ANIMATION_JUMPCUT
            }
        }
        activity.requestedOrientation = orientation
    }

    private fun releaseOrientation() {
        root.removeCallbacks(resumeReturn)
        returnPending = false
        if (!ownsOrientation) return
        ownsOrientation = false
        if (!activity.isDestroyed) {
            activity.window.attributes = activity.window.attributes.apply { rotationAnimation = originalRotation }
            activity.restorePageOrientation()
        }
    }

    private fun sizeStage(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || ratio <= 0) return
        val rotate = (ratio > 1) != (width > height)
        val w = if (rotate) height else width
        val h = if (rotate) width else height
        fun size(view: View, x: Int, y: Int) {
            val params = view.layoutParams
            if (params.width == x && params.height == y) return
            params.width = x
            params.height = y
        }
        val vw = minOf(w, (h * ratio).roundToInt())
        val vh = minOf(h, (w / ratio).roundToInt())
        size(stage,w,h)
        size(video,vw,vh)
        size(still,vw,vh)
        size(comments,vw,vh)
    }
    private fun fit() {
        if (root.width == 0 || root.height == 0 || ratio <= 0) return
        root.getLocationOnScreen(origin)
        transform()
    }

    private fun transform() {
        if (root.width == 0 || video.width <= 0 || video.height <= 0 || inline.width <= 0 || inline.height <= 0) return
        if (closing || trackingBack) inline.getLocationOnScreen(start)
        val remaining = 1f - fraction
        val rotate = (ratio > 1) != (root.width > root.height)
        val diagonal = if (rotate) kotlin.math.sin(Math.PI * fraction).toFloat() else 0f
        // Pull back through the diagonal without distorting the video.
        val pull = 1f - .32f * diagonal * diagonal
        stage.rotation = if (rotate) 90f * fraction else 0f
        // Both views fit the same aspect. Account for integer rounding on both axes.
        stage.scaleX = (fraction + remaining * inline.width / video.width) * pull
        stage.scaleY = (fraction + remaining * inline.height / video.height) * pull
        stage.translationX = FullscreenMotion.translation(start[0] - origin[0], stage.left,
            stage.width, video.left, video.width, inline.width, fraction)
        stage.translationY = FullscreenMotion.translation(start[1] - origin[1], stage.top,
            stage.height, video.top, video.height, inline.height, fraction)
        val live = handedOff && (playback.videoFrameReady || still.visibility == View.VISIBLE)
        stage.alpha = if (live || closing || fraction > .45f) 1f else .01f
        if (stage.alpha == 1f && (fraction > 0f || closing || trackingBack)) destination.alpha = 0f
        controlLayer.visibility = if (controlLayer.alpha > .01f) View.VISIBLE else View.INVISIBLE
        stage.invalidate()
    }

    private fun sample(next: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        val delta = now - sampledAt
        if (delta > 0) velocity = if (delta < 100) (next - fraction) / delta else 0f
        sampledAt = now
        fraction = next
        transform()
    }

    private fun stopMotion() {
        motion?.removeAllListeners()
        motion?.cancel()
        motion = null
    }

    private fun animateTo(target: Float) {
        stopMotion()
        val from = fraction
        val dim = shade.alpha
        val icons = controlLayer.alpha
        val opening = target == 1f
        val distance = maxOf(kotlin.math.abs(target - from), kotlin.math.abs(target - dim),
            kotlin.math.abs(target - icons))
        val length = ((if (opening) 400 else 260) * kotlin.math.sqrt(distance)).roundToInt()
        val tangent = if (android.os.SystemClock.uptimeMillis() - sampledAt < 90) velocity * length else 0f
        fun render(t: Float) {
            val background = FullscreenMotion.ramp(t / (if (opening) .25f else .55f))
            val overlay = FullscreenMotion.ramp(if (opening) (t - .24f) / .34f else t / .27f)
            shade.alpha = dim + (target - dim) * background
            controlLayer.alpha = icons + (target - icons) * overlay
            sample(FullscreenMotion.position(from, target, t, tangent))
        }
        if (length == 0 || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
            render(1f)
            if (!opening) closeImmediately() else followVideoOrientation()
            return
        }
        val animator = android.animation.ValueAnimator.ofFloat(0f, 1f)
        motion = animator
        animator.duration = length.toLong()
        animator.interpolator = android.view.animation.LinearInterpolator()
        animator.addUpdateListener { render(it.animatedValue as Float) }
        animator.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                motion = null
                velocity = 0f
                if (!opening) finishReturn() else followVideoOrientation()
            }
        })
        animator.start()
    }

    override fun dismiss() {
        if (rates != null) return hideRates()
        if (closing) return
        closing = true
        if (!inline.isAttachedToWindow || fraction == 0f) closeImmediately()
        else if (ownsOrientation && !activity.isInMultiWindowMode && (root.width > root.height) != startedWide) {
            stopMotion()
            returnPending = true
            root.postDelayed(resumeReturn, 450)
            activity.requestedOrientation = if (startedWide) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        else {
            inline.getLocationOnScreen(start)
            animateTo(0f)
        }
    }

    private var awaitingInline = false
    private val endReturn = Runnable {
        if (awaitingInline && isShowing) closeImmediately()
    }

    private fun finishReturn() {
        if (!inline.isAttachedToWindow || !isShowing) return closeImmediately()
        // Hand off at the exact destination. The dialog holds the final frame
        // above it while the inline texture receives the decoder output.
        awaitingInline = true
        playback.attachVideo(inline)
        // The dialog still covers the destination. Let the inline texture draw under it
        // before the window goes away. Paused decoders need not emit a new frame.
        destination.alpha = 1f
        root.postDelayed(endReturn, if (playback.playing) 250L else 100L)
        if (playback.videoFrameReady) inline.postOnAnimation(endReturn)
    }

    private fun restoreInline() {
        awaitingInline = false
        root.removeCallbacks(endReturn)
        inline.removeCallbacks(endReturn)
        if (inline.isAttachedToWindow) playback.attachVideo(inline)
        else playback.detachVideo(video)
        destination.alpha = 1f
    }

    fun closeImmediately() {
        closing = true
        stopMotion()
        releaseOrientation()
        restoreInline()
        super.dismiss()
    }

    private fun time(ms: Long) {
        clock.text = context.getString(R.string.video_time, AudiobookPage.timestamp(ms / 1000), AudiobookPage.timestamp(playback.duration / 1000))
    }

    private fun refresh() {
        if (awaitingInline && playback.videoFrameReady) {
            inline.removeCallbacks(endReturn)
            inline.postOnAnimation(endReturn)
        }
        if (ratio != playback.videoRatio && playback.videoRatio > 0) {
            ratio = playback.videoRatio
            root.requestLayout()
            if (fraction == 1f && !trackingBack && motion == null) followVideoOrientation()
        }
        if (playback.audioOnly || playback.error != null) {
            rates = null
            dismiss()
            return
        }
        val held = pausedFrame
        val discard = if (held == null) handedOff && playback.videoFrameReady
            else playback.wantsPlayback || held.source != playback.displayItem?.uri ||
                held.chapter != playback.selected || held.time != playback.position
        if (discard && still.visibility == View.VISIBLE) {
            pausedFrame = null
            still.visibility = View.INVISIBLE
            still.setImageDrawable(null)
        }
        video.keepScreenOn = playback.playing
        if (!playback.wantsPlayback && !shown) reveal(true)
        previous.isEnabled = playback.selected > 0
        next.isEnabled = playback.canSkipNext
        previous.alpha = if (previous.isEnabled) 1f else .4f
        next.alpha = if (next.isEnabled) 1f else .4f
        if (showingPause != playback.wantsPlayback) {
            showingPause = playback.wantsPlayback
            play.setImageDrawable(glyph(if (showingPause) Symbol.PAUSE else Symbol.PLAY))
            play.contentDescription = if (showingPause) "暂停" else "播放"
        }
        if (displayedSpeed != playback.speed) {
            displayedSpeed = playback.speed
            rate.text = context.getString(R.string.podcast_speed, java.text.NumberFormat.getNumberInstance().format(displayedSpeed))
        }
        slider.isEnabled = playback.canSeek
        if (!dragging) {
            slider.progress = (playback.position * 1000 / playback.duration.coerceAtLeast(1)).toInt()
            time(playback.position)
        }
    }
}
