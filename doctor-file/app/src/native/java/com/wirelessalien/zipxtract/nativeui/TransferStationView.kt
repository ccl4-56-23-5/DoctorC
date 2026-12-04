package com.wirelessalien.zipxtract.nativeui

import android.animation.ValueAnimator
import android.content.ClipData
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

/** A single window-level drag target uses the visible panel and directory bounds. */
internal class TransferStationView(
    private val host: FrameLayout,
    private val list: View,
    private val colors: Palette,
    scope: CoroutineScope,
    private val onStaged: () -> Unit,
    private val dropInsets: () -> Pair<Int, Int> = { 0 to 0 },
    private val destination: () -> File? = { null },
    private val onMove: (TransferStation.Group, File) -> Boolean = { _, _ -> false }
) {
    private sealed interface Payload {
        val count: Int
        data class Incoming(val paths: List<String>) : Payload { override val count get() = paths.size }
        data class Outgoing(val group: TransferStation.Group, val panelLeft: Int) : Payload {
            override val count get() = group.paths.size
        }
    }

    private val context = host.context
    private val density = host.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()

    private val shape = GradientDrawable()
    private val panel = FrameLayout(context).apply {
        visibility = View.GONE
        background = shape
        elevation = dp(12).toFloat()
        clipToOutline = true
    }
    private val compact = text("中转站", 12f, true).apply {
        gravity = Gravity.CENTER
        setOnClickListener { expanded = true; render() }
    }
    private val expandedContent = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val header = text("中转站", 17f, true).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(16), 0)
        contentDescription = "收起中转站"
        setOnClickListener { closePanel() }
    }
    private val cards = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), 0, dp(8), dp(8))
    }
    private val indicator = text("放到当前目录", 15f, true).apply {
        gravity = Gravity.CENTER
        visibility = View.GONE
        elevation = dp(8).toFloat()
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private var groups = TransferStation.groups.value
    private var hasSelection = false
    private var expanded = false
    private var active: Payload? = null
    private var hovered = false
    private var animation: ValueAnimator? = null
    private var width = 0
    private var height = 0
    private var radius = dp(18).toFloat()
    private var targetWidth = 0
    private var targetHeight = 0

    init {
        expandedContent.addView(header, LinearLayout.LayoutParams(-1, dp(48)))
        val scroll = ScrollView(context).apply {
            isFillViewport = false
            addView(cards, FrameLayout.LayoutParams(-1, -2))
        }
        expandedContent.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        panel.addView(expandedContent, FrameLayout.LayoutParams(-1, -1))
        panel.addView(compact, FrameLayout.LayoutParams(-1, -1))
        host.addView(indicator, FrameLayout.LayoutParams(dp(162), dp(44), Gravity.CENTER))
        host.addView(panel, FrameLayout.LayoutParams(0, 0, Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply {
            rightMargin = dp(10)
        })
        host.setOnDragListener { _, event -> drag(event) }
        host.addOnSizeChanged { render() }
    }

    private val observation = scope.launch {
        TransferStation.groups.collect {
            groups = it
            if (groups.isEmpty()) expanded = false
            renderCards()
            render()
        }
    }

    private fun text(value: String, size: Float, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(colors.text)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    fun setSelectionAvailable(available: Boolean) {
        if (hasSelection == available) return
        hasSelection = available
        render()
    }

    fun startIncoming(paths: List<String>): Boolean = paths.isNotEmpty() && start(Payload.Incoming(paths))

    fun closePanel(): Boolean {
        if (!expanded) return false
        expanded = false
        render()
        return true
    }

    fun suspendDrag() {
        if (active != null) {
            host.cancelDragAndDrop()
            finishDrag()
        }
    }

    fun dispose() {
        suspendDrag()
        observation.cancel()
        animation?.cancel()
        host.setOnDragListener(null)
    }

    private fun start(payload: Payload): Boolean {
        if (active != null) return false
        active = payload
        if (!host.startDragAndDrop(ClipData.newPlainText("FileDoctorC", ""), shadow(payload.count), payload, 0)) {
            active = null
            return false
        }
        render()
        return true
    }

    private fun drag(event: DragEvent): Boolean {
        val payload = active ?: return false
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> return event.localState === payload
            DragEvent.ACTION_DRAG_LOCATION -> setHovered(canDrop(payload, event.x, event.y))
            DragEvent.ACTION_DRAG_EXITED -> setHovered(false)
            DragEvent.ACTION_DROP -> {
                if (!canDrop(payload, event.x, event.y)) return false
                return when (payload) {
                    is Payload.Incoming -> TransferStation.stage(payload.paths).also { accepted ->
                        if (accepted) {
                            expanded = false
                            onStaged()
                        }
                    }
                    is Payload.Outgoing -> destination()?.let { onMove(payload.group, it) } == true
                }
            }
            DragEvent.ACTION_DRAG_ENDED -> finishDrag()
        }
        return true
    }

    private fun finishDrag() {
        active = null
        hovered = false
        render()
    }

    private fun setHovered(value: Boolean) {
        if (hovered == value) return
        hovered = value
        if (value) host.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        render()
    }

    private fun canDrop(payload: Payload, x: Float, y: Float): Boolean {
        if (payload is Payload.Incoming) {
            val bounds = Rect()
            panel.getHitRect(bounds)
            return bounds.contains(x.toInt(), y.toInt())
        }
        payload as Payload.Outgoing
        if (destination() == null || x >= payload.panelLeft - dp(8)) return false
        val listLocation = IntArray(2)
        val hostLocation = IntArray(2)
        list.getLocationOnScreen(listLocation)
        host.getLocationOnScreen(hostLocation)
        val left = listLocation[0] - hostLocation[0] + list.paddingLeft
        val top = listLocation[1] - hostLocation[1]
        val (topInset, bottomInset) = dropInsets()
        return x >= left && x < left + list.width - list.paddingLeft - list.paddingRight &&
            y >= top + topInset && y < top + list.height - bottomInset
    }

    private fun renderCards() {
        cards.removeAllViews()
        if (groups.isEmpty()) {
            cards.addView(text("长按已选文件后拖入", 13f).apply {
                setTextColor(colors.secondary)
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(-1, dp(48)))
            return
        }
        for (group in groups.asReversed()) {
            val name = File(group.paths.first()).name
            val description = if (group.paths.size == 1) name else "$name 等 ${group.paths.size} 项"
            val row = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = colors.background(colors.selected, dp(13).toFloat())
            }
            val card = text(if (group.job == null) description else "正在移动 · $description", 14f).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(4), 0)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                contentDescription = if (group.job == null) "$description，长按拖出" else text
                if (group.job == null) setOnLongClickListener {
                    start(Payload.Outgoing(group, panel.left))
                }
            }
            row.addView(card, LinearLayout.LayoutParams(0, -1, 1f))
            row.addView(text("×", 21f).apply {
                gravity = Gravity.CENTER
                contentDescription = "移出中转站 $description"
                visibility = if (group.job == null) View.VISIBLE else View.INVISIBLE
                setOnClickListener { TransferStation.remove(group.id) }
            }, LinearLayout.LayoutParams(dp(44), -1))
            cards.addView(row, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(5) })
        }
    }

    private fun render() {
        val incoming = active is Payload.Incoming
        val outgoing = active is Payload.Outgoing
        val showCards = expanded && !incoming && !outgoing
        val count = groups.sumOf { it.paths.size }
        compact.text = when {
            incoming -> "拖入\n中转站"
            count > 0 -> "$count\n中转站"
            else -> "中转站"
        }
        compact.contentDescription = if (incoming) "拖入中转站" else "中转站，$count 项"
        compact.isClickable = !incoming && !outgoing
        compact.visibility = if (showCards) View.INVISIBLE else View.VISIBLE
        expandedContent.visibility = if (showCards) View.VISIBLE else View.INVISIBLE
        indicator.visibility = if (outgoing && destination() != null) View.VISIBLE else View.GONE
        indicator.setTextColor(if (hovered) colors.onAccent else colors.text)
        indicator.background = colors.background(if (hovered) colors.blue else colors.surface, dp(16).toFloat())
        shape.setColor(if (incoming && hovered) colors.blue else colors.surface)
        shape.setStroke(dp(if (incoming) 2 else 1), if (incoming) colors.blue else colors.line)
        compact.setTextColor(if (incoming && hovered) colors.onAccent else colors.text)
        val visible = hasSelection || groups.isNotEmpty() || active != null
        val availableWidth = (host.width - host.paddingLeft - host.paddingRight - dp(20)).coerceAtLeast(dp(72))
        val availableHeight = (host.height - host.paddingTop - host.paddingBottom - dp(20)).coerceAtLeast(dp(72))
        val wantedWidth = if (showCards) dp(236) else if (incoming) dp(90) else dp(50)
        val wantedHeight = if (showCards) dp(56 + 55 * groups.size.coerceIn(1, 4))
            else if (incoming) dp(72) else dp(54)
        animateBounds(if (visible) minOf(wantedWidth, availableWidth) else 0,
            if (visible) minOf(wantedHeight, availableHeight) else 0,
            dp(if (showCards || incoming) 20 else 24).toFloat())
    }

    private fun animateBounds(toWidth: Int, toHeight: Int, toRadius: Float) {
        if (targetWidth == toWidth && targetHeight == toHeight) return
        targetWidth = toWidth
        targetHeight = toHeight
        animation?.cancel()
        if (toWidth > 0) panel.visibility = View.VISIBLE
        val startWidth = width
        val startHeight = height
        val startRadius = radius
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 205
            interpolator = PathInterpolator(.2f, .75f, .25f, 1f)
            addUpdateListener {
                val t = it.animatedValue as Float
                width = (startWidth + (toWidth - startWidth) * t).roundToInt()
                height = (startHeight + (toHeight - startHeight) * t).roundToInt()
                radius = startRadius + (toRadius - startRadius) * t
                shape.cornerRadius = radius
                val lp = panel.layoutParams as FrameLayout.LayoutParams
                lp.width = width
                lp.height = height
                panel.layoutParams = lp
                if (width == 0 && toWidth == 0) panel.visibility = View.GONE
            }
            start()
        }
    }

    private fun shadow(count: Int) = object : View.DragShadowBuilder() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val w = dp(77)
        private val h = dp(44)
        override fun onProvideShadowMetrics(size: Point, touch: Point) {
            size.set(w, h)
            touch.set(w / 2, h / 2)
        }
        override fun onDrawShadow(canvas: Canvas) {
            val frame = RectF(0f, 0f, w.toFloat(), h.toFloat())
            paint.color = colors.blue
            canvas.drawRoundRect(frame, dp(15).toFloat(), dp(15).toFloat(), paint)
            paint.color = colors.onAccent
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = dp(15).toFloat()
            paint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText("$count 项", w / 2f, h / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
        }
    }

    private fun View.addOnSizeChanged(action: () -> Unit) {
        addOnLayoutChangeListener { _, l, t, r, b, previousL, previousT, previousR, previousB ->
            if (r - l != previousR - previousL || b - t != previousB - previousT) action()
        }
    }
}
