package local.bookdoctorc

import android.animation.ValueAnimator
import android.graphics.*
import android.content.Context
import android.content.res.Configuration
import android.view.animation.DecelerateInterpolator
import android.widget.SeekBar

/** Keep platform range semantics, keyboard and accessibility controls. */
internal class MusicTimeline private constructor(context: Context, private val dark: Boolean) : SeekBar(context) {
    constructor(ui: ShelfUi) : this(ui.context, ui.dark)
    constructor(context: Context) : this(context, (context.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
    private val ink = DesignHome.music(dark).accent()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var focus = 0f
    private var animation: ValueAnimator? = null
    private val dp = resources.displayMetrics.density
    private var fill: Shader? = null

    init {
        thumb = null
        progressDrawable = null
        background = null
        val edge = (9 * dp + .5f).toInt()
        setPadding(edge, 0, edge, 0)
        max = 100000
        keyProgressIncrement = 1000
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fill = LinearGradient(0f, 0f, w.coerceAtLeast(1).toFloat(), 0f,
            if (dark) 0xff88a6dd.toInt() else 0xff738fbd.toInt(), ink, Shader.TileMode.CLAMP)
    }

    fun dragging(active: Boolean) {
        if (active) stopFollowing()
        animation?.cancel()
        animation = ValueAnimator.ofFloat(focus, if (active) 1f else 0f).apply {
            duration = 160
            interpolator = DecelerateInterpolator()
            addUpdateListener { focus = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private var slide: ValueAnimator? = null
    private var visual: Float? = null
    fun stopFollowing() {
        slide?.cancel()
        visual = null
    }

    fun follow(value: Int, smooth: Boolean) {
        val start = visual ?: progress.toFloat()
        stopFollowing()
        progress = value
        if (smooth && isAttachedToWindow) {
            slide = ValueAnimator.ofFloat(start, value.toFloat()).apply {
                duration = 245
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { visual = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        focus = 0f
        stopFollowing()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val y = height / 2f
        val r = (2.5f + focus * 1.8f) * dp
        val start = paddingLeft.toFloat()
        val end = (width - paddingRight).toFloat()
        val x = start + (end - start) * ((visual ?: progress.toFloat()) / max)
        paint.shader = null
        paint.color = if (dark) 0x39dbe6ff else 0x30233754
        canvas.drawRoundRect(start - r, y - r, end + r, y + r, r, r, paint)
        if (!isEnabled) return
        paint.alpha = 255
        paint.shader = fill
        canvas.drawRoundRect(start - r, y - r, x + r, y + r, r, r, paint)
        paint.shader = null
        paint.color = ink
        paint.alpha = if (isFocused) 62 else (28 + 24 * focus).toInt()
        canvas.drawCircle(x, y, (9 + 4 * focus) * dp, paint)
        paint.color = ink
        canvas.drawCircle(x, y, (6 + 2 * focus) * dp, paint)
        paint.color = if (dark) 0xff1c2942.toInt() else Color.WHITE
        canvas.drawCircle(x, y, (2 + focus) * dp, paint)
    }
}
