package com.wirelessalien.zipxtract.nativeui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ClipData
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.DragEvent
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

/** Uses the visible shelf and actual directory viewport for the two drag directions. */
internal class TransferStationView(
    private val host: FrameLayout,
    private val list: RecyclerView,
    private val colors: Palette,
    private val scope: CoroutineScope,
    private val onStaged: () -> Unit,
    private val dropInsets: () -> Pair<Int, Int> = { 0 to 0 },
    private val destination: () -> File? = { null },
    private val onMove: (List<TransferStation.Item>, File) -> Boolean = { _, _ -> false }
) {
    private sealed interface Payload {
        data class Incoming(val paths: List<String>) : Payload
        data class Outgoing(val items: List<TransferStation.Item>) : Payload
    }

    private val context = host.context
    private fun dp(value: Int) = context.dp(value)
    private val shape = GradientDrawable()
    private val panel = FrameLayout(context).apply {
        visibility = View.GONE
        background = shape
        elevation = dp(12).toFloat()
        clipToOutline = true
        isClickable = true
    }
    private val compactCount = context.label("", 11f, colors.onAccent, true).apply {
        gravity = Gravity.CENTER
        background = colors.background(colors.blue, dp(10).toFloat())
    }
    private val compact = FrameLayout(context)
    private val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val countLabel = context.label("", 12f, colors.secondary)
    private val selectAll = actionLabel("全选", TransferStation::toggleSelectAll)
    private val clear = actionLabel("清空") { clearStation() }
    private val undo = actionLabel("撤销") {
        TransferStation.restore(cleared)
        dismissUndo()
    }
    private val undoRow = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), 0, dp(6), 0)
        addView(context.label("已清空", 13f, colors.secondary), LinearLayout.LayoutParams(0, -1, 1f))
        addView(undo, LinearLayout.LayoutParams(-2, -1))
        visibility = View.GONE
    }
    private val empty = context.label("长按已选文件后拖入", 13f, colors.secondary).apply {
        gravity = Gravity.CENTER
        setPadding(dp(10), 0, dp(10), 0)
    }
    private val thumbnails = StationThumbnails(scope)
    private val adapter = StationRows()
    private val rows = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        adapter = this@TransferStationView.adapter
        itemAnimator = null
        clipToPadding = false
        isVerticalScrollBarEnabled = true
        setPadding(dp(11), dp(4), dp(11), dp(10))
    }
    private var items = TransferStation.items.value
    private var cleared = emptyList<TransferStation.Item>()
    private var undoExpiry: Job? = null
    private var readyForSelection = false
    private var expanded = false
    private var incomingHover = false
    private var outgoingHover = false
    private var active: Payload? = null
    private var outsideSequence = false
    private var outsideTap: PointF? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var animation: ValueAnimator? = null
    private var frame = Frame(0, 0, dp(14).toFloat(), 0f)
    private var target = frame

    private data class Frame(val width: Int, val height: Int, val radius: Float, val open: Float)

    init {
        compact.addView(View(context).apply {
            background = colors.background(colors.blue, dp(3).toFloat())
        }, FrameLayout.LayoutParams(dp(4), dp(25), Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply {
            rightMargin = dp(7)
        })
        compact.addView(compactCount, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = dp(4)
            topMargin = dp(7)
        })
        wireHandle()
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(15), dp(4), dp(6), 0)
            val title = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(context.label("中转站", 19f, colors.text, true), LinearLayout.LayoutParams(-1, dp(26)))
                addView(countLabel, LinearLayout.LayoutParams(-1, dp(18)))
            }
            addView(title, LinearLayout.LayoutParams(0, -1, 1f))
            addView(selectAll, LinearLayout.LayoutParams(-2, dp(48)))
            addView(clear, LinearLayout.LayoutParams(-2, dp(48)))
        }
        body.addView(header, LinearLayout.LayoutParams(-1, dp(66)))
        val rowArea = FrameLayout(context).apply {
            addView(empty, FrameLayout.LayoutParams(-1, -1))
            addView(rows, FrameLayout.LayoutParams(-1, -1))
        }
        body.addView(rowArea, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(undoRow, LinearLayout.LayoutParams(-1, dp(44)))
        panel.addView(body, FrameLayout.LayoutParams(-1, -1))
        panel.addView(compact, FrameLayout.LayoutParams(-1, -1))
        host.addView(panel, FrameLayout.LayoutParams(0, 0, Gravity.RIGHT or Gravity.CENTER_VERTICAL))
        host.setOnDragListener { _, event -> drag(event) }
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateHandleGestureArea() }
        host.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) render()
        }
        render()
    }

    private val observation = scope.launch {
        TransferStation.items.collect {
            items = it
            adapter.submitList(it.asReversed().toList())
            render()
        }
    }

    private fun actionLabel(title: String, action: () -> Unit) =
        context.label(title, 13f, colors.blue, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
            minWidth = dp(49)
            background = colors.pressable(Color.TRANSPARENT, dp(14).toFloat())
            setOnClickListener { action() }
        }

    @SuppressLint("ClickableViewAccessibility")
    private fun wireHandle() {
        compact.setOnClickListener { openPanel() }
        var downX = 0f
        var downY = 0f
        compact.setOnTouchListener { _, event ->
            if (active != null || expanded) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    if (downX - event.rawX >= dp(20) && kotlin.math.abs(event.rawY - downY) < dp(34)) openPanel()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (kotlin.math.abs(event.rawX - downX) <= touchSlop &&
                        kotlin.math.abs(event.rawY - downY) <= touchSlop) compact.performClick()
                    true
                }
                else -> true
            }
        }
    }

    private fun openPanel() {
        expanded = true
        render()
    }

    private fun updateHandleGestureArea() {
        // The collapsed handle reserves its short edge segment for the inward swipe.
        val reserve = !expanded && active == null && frame.open == 0f &&
            panel.width in 1..dp(35) && panel.height > 0
        ViewCompat.setSystemGestureExclusionRects(panel,
            if (reserve) listOf(Rect(0, 0, panel.width, panel.height)) else emptyList())
    }

    fun closePanel(): Boolean {
        if (!expanded) return false
        expanded = false
        outsideTap = null
        render()
        return true
    }

    /** Consume the complete outside touch sequence, so its release never reaches a file or toolbar. */
    fun consumeOutsideTouch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            outsideSequence = expanded && active == null && outsidePanel(event.rawX, event.rawY)
            outsideTap = if (outsideSequence) PointF(event.rawX, event.rawY) else null
        }
        if (!outsideSequence) return false
        val start = outsideTap
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (start != null && (kotlin.math.abs(event.rawX - start.x) > touchSlop ||
                        kotlin.math.abs(event.rawY - start.y) > touchSlop)) outsideTap = null
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val close = outsideTap != null
                    outsideSequence = false
                    outsideTap = null
                    if (close) closePanel()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> outsideTap = null
            MotionEvent.ACTION_CANCEL -> {
                outsideTap = null
                outsideSequence = false
            }
        }
        return true
    }

    private fun outsidePanel(rawX: Float, rawY: Float): Boolean {
        val origin = IntArray(2).also(host::getLocationOnScreen)
        return !onPanel(rawX - origin[0], rawY - origin[1])
    }

    private fun clearStation() {
        val removed = TransferStation.clear()
        if (removed.isEmpty()) return
        cleared = removed
        undoExpiry?.cancel()
        undoExpiry = scope.launch {
            delay(5_000)
            dismissUndo()
        }
        render()
    }

    private fun dismissUndo() {
        undoExpiry?.cancel()
        undoExpiry = null
        cleared = emptyList()
        render()
    }

    fun setSelectionAvailable(available: Boolean) {
        if (readyForSelection == available) return
        readyForSelection = available
        render()
    }

    fun stage(paths: List<String>, selection: (() -> Set<String>)? = null) {
        scope.launch {
            val requested = paths.toSet()
            val added = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                TransferStation.stage(paths)
            }
            val present = TransferStation.items.value.count { it.path in requested }
            val message = when {
                present < requested.size -> "中转站已有 $present 项，另有 ${requested.size - present} 项无法加入，请检查权限"
                !added -> "所选项目已在中转站"
                else -> "已加入中转站，到目标目录拖出即可移动"
            }
            android.widget.Toast.makeText(host.context, message, android.widget.Toast.LENGTH_LONG).show()
            if (present == requested.size && selection?.invoke() == requested) onStaged()
        }
    }

    fun startIncoming(paths: List<String>): Boolean = paths.isNotEmpty() && start(Payload.Incoming(paths))

    fun suspendDrag() {
        if (active == null) return
        host.cancelDragAndDrop()
        finishDrag()
    }

    fun dispose() {
        suspendDrag()
        observation.cancel()
        undoExpiry?.cancel()
        animation?.cancel()
        host.setOnDragListener(null)
    }

    private fun start(payload: Payload): Boolean {
        if (active != null) return false
        active = payload
        if (!host.startDragAndDrop(ClipData.newPlainText("FileDoctorC", ""), shadow(payload), payload, 0)) {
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
            DragEvent.ACTION_DRAG_LOCATION -> setHovered(payload, canDrop(payload, event.x, event.y))
            DragEvent.ACTION_DRAG_EXITED -> setHovered(payload, false)
            DragEvent.ACTION_DROP -> {
                if (!canDrop(payload, event.x, event.y)) return false
                return when (payload) {
                    is Payload.Incoming -> TransferStation.stage(payload.paths).also { if (it) onStaged() }
                    is Payload.Outgoing -> destination()?.let { onMove(payload.items, it) } == true
                }
            }
            DragEvent.ACTION_DRAG_ENDED -> finishDrag()
        }
        return true
    }

    private fun finishDrag() {
        active = null
        incomingHover = false
        outgoingHover = false
        render()
    }

    private fun setHovered(payload: Payload, value: Boolean) {
        val incoming = payload is Payload.Incoming
        if (value == if (incoming) incomingHover else outgoingHover) return
        if (incoming) incomingHover = value else outgoingHover = value
        if (value) host.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        render()
    }

    private fun onPanel(x: Float, y: Float): Boolean {
        if (panel.visibility != View.VISIBLE || x < panel.left || x >= panel.right ||
            y < panel.top || y >= panel.bottom) return false
        val radii = shape.cornerRadii ?: return true
        val fromLeft = x - panel.left
        val fromRight = panel.right - x
        val cornerRadius = if (fromLeft <= fromRight) radii[0] else radii[2]
        val radius = minOf(cornerRadius, panel.width / 2f, panel.height / 2f)
        val dx = (radius - minOf(fromLeft, fromRight)).coerceAtLeast(0f)
        val dy = (radius - minOf(y - panel.top, panel.bottom - y)).coerceAtLeast(0f)
        return dx * dx + dy * dy <= radius * radius
    }

    private fun canDrop(payload: Payload, x: Float, y: Float): Boolean = when (payload) {
        is Payload.Incoming -> onPanel(x, y)
        is Payload.Outgoing -> destination() != null && !onPanel(x, y) && directoryViewport(x, y)
    }

    private fun directoryViewport(x: Float, y: Float): Boolean {
        val listPosition = IntArray(2).also(list::getLocationOnScreen)
        val hostPosition = IntArray(2).also(host::getLocationOnScreen)
        val left = listPosition[0] - hostPosition[0]
        val top = listPosition[1] - hostPosition[1]
        val (topInset, bottomInset) = dropInsets()
        return x >= left && x < left + list.width && y >= top + topInset && y < top + list.height - bottomInset
    }

    private fun render() {
        val incoming = active is Payload.Incoming
        val shown = expanded || readyForSelection || items.isNotEmpty() || active != null
        val fullWidth = host.width - host.paddingLeft - host.paddingRight
        val fullHeight = host.height - host.paddingTop - host.paddingBottom
        val available = items.count { it.job == null }
        val selected = items.count { it.job == null && it.selected }
        countLabel.text = if (selected == 0) "${items.size}个文件" else "已选${selected}项"
        selectAll.text = if (available > 0 && available == selected) "取消全选" else "全选"
        val actionsEnabled = available > 0 && active == null
        for (button in listOf(selectAll, clear)) {
            button.isEnabled = actionsEnabled
            button.alpha = if (actionsEnabled) 1f else .42f
        }
        rows.visibility = if (items.isEmpty()) View.INVISIBLE else View.VISIBLE
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        undoRow.visibility = if (cleared.isEmpty()) View.GONE else View.VISIBLE
        compactCount.text = if (incoming) "+" else items.size.coerceAtMost(99).toString()
        compactCount.visibility = if (incoming || items.isNotEmpty()) View.VISIBLE else View.INVISIBLE
        compact.contentDescription = if (incoming) "拖入中转站" else "中转站，${items.size}项"
        shape.setColor(if (incomingHover) colors.selected else colors.surface)
        shape.setStroke(dp(if (incomingHover) 2 else 1), if (incomingHover) colors.blue else colors.line)
        val next = when {
            !shown || fullWidth <= 0 || fullHeight <= 0 -> Frame(0, 0, dp(14).toFloat(), 0f)
            expanded -> Frame((fullWidth * .6f).roundToInt(), minOf(fullHeight - dp(16), dp(630)).coerceAtLeast(1),
                dp(25).toFloat(), 1f)
            incoming -> Frame(dp(66), dp(85), dp(21).toFloat(), 0f)
            else -> Frame(dp(35), dp(68), dp(14).toFloat(), 0f)
        }
        animateTo(next)
        updateHandleGestureArea()
    }

    private fun animateTo(next: Frame) {
        if (next == target) return
        target = next
        animation?.cancel()
        val start = frame
        if (next.width > 0) panel.visibility = View.VISIBLE
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 175
            interpolator = PathInterpolator(.18f, .76f, .25f, 1f)
            addUpdateListener {
                val t = it.animatedValue as Float
                frame = Frame((start.width + (next.width - start.width) * t).roundToInt(),
                    (start.height + (next.height - start.height) * t).roundToInt(),
                    start.radius + (next.radius - start.radius) * t, start.open + (next.open - start.open) * t)
                val right = frame.radius * frame.open * .6f
                val left = frame.radius
                shape.cornerRadii = floatArrayOf(left, left, right, right, right, right, left, left)
                panel.layoutParams = (panel.layoutParams as FrameLayout.LayoutParams).apply {
                    width = frame.width
                    height = frame.height
                }
                body.alpha = ((frame.open - .40f) / .60f).coerceIn(0f, 1f)
                compact.alpha = (1f - frame.open * 2.2f).coerceIn(0f, 1f)
                body.visibility = if (body.alpha > 0) View.VISIBLE else View.INVISIBLE
                compact.visibility = if (compact.alpha > 0) View.VISIBLE else View.INVISIBLE
                if (frame.width == 0 && next.width == 0) panel.visibility = View.GONE
            }
            start()
        }
    }

    private fun shadow(payload: Payload) = object : View.DragShadowBuilder() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val w = dp(if (payload is Payload.Outgoing) 143 else 76)
        private val h = dp(43)
        override fun onProvideShadowMetrics(size: Point, touch: Point) {
            size.set(w, h)
            touch.set(w / 2, h / 2)
        }

        override fun onDrawShadow(canvas: Canvas) {
            paint.color = colors.blue
            canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), dp(15).toFloat(), dp(15).toFloat(), paint)
            paint.color = colors.onAccent
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = dp(13).toFloat()
            paint.typeface = Typeface.DEFAULT_BOLD
            val text = when (payload) {
                is Payload.Incoming -> "${payload.paths.size}项"
                is Payload.Outgoing -> if (payload.items.size == 1) File(payload.items[0].path).name
                    else "${payload.items.size}项"
            }
            val shortened = TextUtils.ellipsize(text, android.text.TextPaint(paint), (w - dp(19)).toFloat(), TextUtils.TruncateAt.END)
            canvas.drawText(shortened.toString(), w / 2f, h / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
        }
    }

    private inner class StationRows : ListAdapter<TransferStation.Item, StationRows.Card>(object : DiffUtil.ItemCallback<TransferStation.Item>() {
        override fun areItemsTheSame(old: TransferStation.Item, new: TransferStation.Item) = old.id == new.id
        override fun areContentsTheSame(old: TransferStation.Item, new: TransferStation.Item) = old == new
        override fun getChangePayload(old: TransferStation.Item, new: TransferStation.Item): Any = Unit
    }) {
        inner class Card(val row: LinearLayout, val image: ImageView, val name: TextView, val detail: TextView,
                         val selectedMark: TextView, val remove: TextView) :
            RecyclerView.ViewHolder(row) {
            var thumbnail: Job? = null
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Card {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(9), 0, 0, 0)
                background = colors.pressable(colors.page, dp(14).toFloat())
                layoutParams = RecyclerView.LayoutParams(-1, dp(59)).apply { bottomMargin = dp(7) }
            }
            val image = ImageView(context).apply {
                background = colors.background(colors.surface, dp(8).toFloat())
                clipToOutline = true
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val selectedMark = context.label("✓", 11f, colors.onAccent, true).apply {
                gravity = Gravity.CENTER
                background = colors.background(colors.blue, dp(9).toFloat())
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val preview = FrameLayout(context).apply {
                addView(image, FrameLayout.LayoutParams(-1, -1))
                addView(selectedMark, FrameLayout.LayoutParams(dp(17), dp(17), Gravity.TOP or Gravity.RIGHT))
            }
            row.addView(preview, LinearLayout.LayoutParams(dp(39), dp(43)))
            val name = context.label("", 13f, colors.text, true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
            val detail = context.label("", 11f, colors.secondary).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, 0, 0)
                addView(name, LinearLayout.LayoutParams(-1, dp(21)))
                addView(detail, LinearLayout.LayoutParams(-1, dp(17)))
            }
            row.addView(labels, LinearLayout.LayoutParams(0, -1, 1f))
            val remove = context.label("×", 19f, colors.secondary).apply {
                gravity = Gravity.CENTER
                background = colors.pressable(Color.TRANSPARENT, dp(20).toFloat())
            }
            row.addView(remove, LinearLayout.LayoutParams(dp(42), -1))
            return Card(row, image, name, detail, selectedMark, remove)
        }

        override fun onBindViewHolder(holder: Card, position: Int) {
            val item = getItem(position)
            val file = File(item.path)
            holder.name.text = file.name
            bindCardState(holder, item)
            holder.thumbnail?.cancel()
            holder.thumbnail = thumbnails.bind(holder.image, file, android.system.OsConstants.S_ISDIR(item.identity.mode))
        }

        override fun onBindViewHolder(holder: Card, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) super.onBindViewHolder(holder, position, payloads)
            else bindCardState(holder, getItem(position))
        }

        private fun bindCardState(holder: Card, item: TransferStation.Item) {
            val file = File(item.path)
            val available = item.job == null
            holder.detail.text = when {
                !available -> "正在移动"
                android.system.OsConstants.S_ISDIR(item.identity.mode) -> "文件夹"
                else -> file.extension.uppercase().ifBlank { "文件" }
            }
            holder.row.contentDescription = when {
                !available -> "${file.name}，正在移动"
                item.selected -> "${file.name}，已选中，长按拖出"
                else -> "${file.name}，长按拖出"
            }
            holder.row.isEnabled = available
            holder.row.isSelected = available && item.selected
            holder.row.background = colors.pressable(if (holder.row.isSelected) colors.selected else colors.page, dp(14).toFloat())
            holder.selectedMark.visibility = if (holder.row.isSelected) View.VISIBLE else View.GONE
            holder.row.setOnClickListener(if (available) View.OnClickListener {
                if (active == null) TransferStation.toggleSelection(item.id)
            } else null)
            holder.row.setOnLongClickListener(if (available) View.OnLongClickListener {
                val batch = TransferStation.dragItems(item.id)
                batch.isNotEmpty() && start(Payload.Outgoing(batch))
            } else null)
            holder.remove.visibility = if (available) View.VISIBLE else View.INVISIBLE
            holder.remove.contentDescription = "移出中转站 ${file.name}"
            holder.remove.setOnClickListener { if (active == null) TransferStation.remove(item.id) }
        }

        override fun onViewRecycled(holder: Card) {
            holder.thumbnail?.cancel()
            Glide.with(holder.image).clear(holder.image)
            super.onViewRecycled(holder)
        }
    }
}
