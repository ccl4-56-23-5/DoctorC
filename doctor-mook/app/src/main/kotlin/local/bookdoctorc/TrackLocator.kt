package local.bookdoctorc

import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import kotlin.math.abs
import kotlin.math.roundToInt

/** Stop a programmatic scroll even when a clickable row receives DOWN. */
internal open class TrackViewport(context: android.content.Context) : GentleEdge.Scroll(context) {
    var interrupt: (() -> Unit)? = null
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) interrupt?.invoke()
        return super.dispatchTouchEvent(event)
    }
}

/** A single controller for a scroll viewport. Keys, never row indices, own the target. */
internal class TrackLocator(
    private val ui: ShelfUi, private val music: MusicPlayback, host: FrameLayout,
    private val viewport: TrackViewport, private val rows: ViewGroup,
    private val inset: Int = 0, private val materialize: ((MusicStore.Song) -> Unit)? = null
) {
    private val color = DesignHome.music(ui.dark)
    private val size = if (inset == 0) 48 else GlassDock.stripSize(ui)
    private val button = MusicPage.iconButton(ui, if (ui.dark) color.canvas() else color.accent()).apply {
        id = R.id.track_locator
        contentDescription = "定位当前曲目"
        setImageResource(R.drawable.locate_track)
        background = FloatingGlass(this, ui, { viewport }, if (ui.dark) color.accent() else 0xffd5e4ff.toInt(), false)
        elevation = ui.px(3).toFloat()
        // Rows can arrive during the first layout. Always measure this fixed overlay so
        // the first matching key gets a usable touch target in that same frame.
        visibility = View.INVISIBLE
        if(inset!=0)tag=this@TrackLocator
        setOnClickListener {
            val hostActivity=ui.context as? MainActivity
            if(inset==0 || hostActivity==null)locate() else hostActivity.locateNowPlaying()
        }
    }
    private var travel: MotionProgress? = null
    private var pulse: MotionProgress? = null
    private var pulsing: View? = null
    private var podcast: ClmPlayback? = null
    private var podcastRows: ViewGroup? = null
    private var preparePodcast: Runnable? = null
    private var podcastEnabled: java.util.function.BooleanSupplier? = null
    fun podcasts(player: ClmPlayback, list: ViewGroup, enabled: java.util.function.BooleanSupplier, prepare: Runnable) {
        podcast=player; podcastRows=list; preparePodcast=prepare; podcastEnabled=enabled
        val observer = Runnable { refresh() }
        button.addOnAttachStateChangeListener(object: View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v:View) { player.addObserver(observer); refresh(true) }
            override fun onViewDetachedFromWindow(v:View) { player.removeObserver(observer) }
        })
        if(button.isAttachedToWindow) player.addObserver(observer)
        refresh(true)
    }
    private var selected: String? = null
    private var revision = -1
    private var rowCount = -1
    private var first: View? = null
    private var pending: View.OnLayoutChangeListener? = null
    var onTarget: ((View) -> Unit)? = null
    val busy get() = travel != null || pending != null

    init {
        val diameter = if (inset == 0) ui.px(size) else GlassDock.stripSizePx(ui)
        host.addView(button, FrameLayout.LayoutParams(diameter, diameter, Gravity.BOTTOM or
            (if (inset == 0) Gravity.END else Gravity.CENTER_HORIZONTAL)).apply {
            if (inset == 0) marginEnd = ui.px(8) else leftMargin = (GlassDock.trayWidthPx(ui) - width) / 2
            bottomMargin = if (inset == 0) ui.px(9) else inset
        })
        viewport.interrupt = ::cancel
        MusicPage.observe(host, music, Runnable { refresh() })
        rows.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refresh(true) }
        host.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewDetachedFromWindow(v: View) = cancel()
            override fun onViewAttachedToWindow(v: View) = refresh(true)
        })
    }

    fun refresh(force: Boolean = false) {
        if (podcastEnabled?.asBoolean == true) {
            val key = podcast?.currentItem()?.uri?.toString()
            if (!force && key == selected) return
            selected=key
            button.contentDescription="定位当前播客"
            val palette=DesignHome.podcast(ui.dark)
            (button.background as FloatingGlass).color(if(ui.dark) palette.accent() else palette.selected(),false)
            button.imageTintList=android.content.res.ColorStateList.valueOf(if(ui.dark) palette.canvas() else palette.accent())
            button.visibility=if(key!=null) View.VISIBLE else View.INVISIBLE
            (ui.context as? MainActivity)?.alignPlayingStrip()
            return
        }
        if(button.contentDescription=="定位当前播客"){
            button.contentDescription="定位当前曲目"
            (button.background as FloatingGlass).color(if(ui.dark) color.accent() else 0xffd5e4ff.toInt(),false)
            button.imageTintList=android.content.res.ColorStateList.valueOf(if(ui.dark) color.canvas() else color.accent())
        }
        val song = music.currentInLibrary()
        val key = song?.key
        if (!force && selected == key && revision == music.revision && rowCount == rows.childCount &&
            first === rows.getChildAt(0)) return
        if (key != selected || revision != music.revision) cancel()
        first = rows.getChildAt(0)
        rowCount = rows.childCount
        selected = key
        revision = music.revision
        val present = key != null && (materialize != null || rows.isAttachedToWindow &&
            (0 until rowCount).any { rows.getChildAt(it).getTag(R.id.track_key) == key })
        button.visibility = if (present) View.VISIBLE else View.INVISIBLE
        if (inset != 0) (ui.context as? MainActivity)?.alignPlayingStrip()
    }

    fun locate() {
        cancel()
        if (podcastEnabled?.asBoolean == true) {
            val key=podcast?.currentItem()?.uri?.toString() ?: return
            viewport.fling(0)
            preparePodcast?.run()
            val list=podcastRows ?: return
            val task=Runnable {
                if (podcast?.currentItem()?.uri?.toString()==key && list.isAttachedToWindow)
                    center(key,list,R.id.motion_key)
            }
            if(list.isLayoutRequested) {
                list.addOnLayoutChangeListener(object:View.OnLayoutChangeListener{
                    override fun onLayoutChange(v:View,l:Int,t:Int,r:Int,b:Int,ol:Int,ot:Int,oright:Int,ob:Int){
                        v.removeOnLayoutChangeListener(this);task.run()
                    }
                })
            } else task.run()
            return
        }
        val song = music.currentInLibrary() ?: return
        // End any native fling before taking over the scroll position.
        viewport.fling(0)
        if ((0 until rows.childCount).none { rows.getChildAt(it).getTag(R.id.track_key) == song.key }) {
            if (materialize == null) return
            materialize.invoke(song)
        }
        if (rows.isLayoutRequested || viewport.isLayoutRequested) {
            pending = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                rows.removeOnLayoutChangeListener(pending)
                pending = null
                if (music.current?.key == song.key) center(song.key)
            }
            rows.addOnLayoutChangeListener(pending)
        } else center(song.key)
    }

    private fun center(key: String, rows:ViewGroup=this.rows, tag:Int=R.id.track_key) {
        if (!rows.isAttachedToWindow || !viewport.isAttachedToWindow) return
        val start = viewport.scrollY
        val reserve = if (inset == 0) ui.px(65) else inset + GlassDock.stripSizePx(ui) + ui.px(8)
        val middle = start + (viewport.height - reserve) / 2
        val bounds = Rect()
        var best = Int.MAX_VALUE
        var top = 0
        var target: View? = null
        for (i in 0 until rows.childCount) {
            val row = rows.getChildAt(i)
            if (row.getTag(tag) != key) continue
            row.getDrawingRect(bounds)
            viewport.offsetDescendantRectToMyCoords(row, bounds)
            val distance = abs(bounds.centerY() - middle)
            if (distance < best) {
                target = row
                best = distance
                top = bounds.top
            }
        }
        val row = target ?: return
        onTarget?.invoke(row)
        val limit = viewport.getChildAt(0).height + viewport.paddingBottom + viewport.paddingTop - viewport.height
        val end = MotionGeometry.centeredScroll(top, row.height, viewport.height, reserve, limit)
        val ring = GradientDrawable().apply {
            cornerRadius = ui.px(16).toFloat()
            setStroke(ui.px(2), this@TrackLocator.color.accent())
        }
        pulsing = row
        row.foreground = ring
        val movement = MotionProgress(Transitions.PANEL_MS, Transitions.OPEN_CLOSE) { p ->
            viewport.scrollTo(0, MotionGeometry.mix(start.toFloat(), end.toFloat(), p).roundToInt())
        }
        travel = movement
        movement.move(1f) {
            travel = null
            val highlight = MotionProgress(470, Transitions.OPEN_CLOSE) { p ->
                ring.setStroke((ui.px(2) * (1 - p)).roundToInt(), color.accent())
            }
            pulse = highlight
            highlight.move(1f) { clearRing() }
        }
    }

    private fun clearRing() {
        pulse?.stop()
        pulse = null
        pulsing?.foreground = null
        pulsing = null
    }

    private fun cancel() {
        pending?.let { rows.removeOnLayoutChangeListener(it) }
        pending = null
        travel?.stop()
        travel = null
        clearRing()
    }

    companion object {
        @JvmStatic fun wrap(ui: ShelfUi, music: MusicPlayback, scroll: TrackViewport, rows: ViewGroup): FrameLayout {
            val host = FrameLayout(ui.context)
            scroll.setPadding(0, 0, 0, ui.px(65))
            scroll.clipToPadding = false
            host.addView(scroll, FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH))
            TrackLocator(ui, music, host, scroll, rows)
            return host
        }
    }
}
