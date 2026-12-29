package local.bookdoctorc

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import local.bookdoctorc.MusicPage.Companion.label
import local.bookdoctorc.MusicPage.Companion.update

/** Geometry is applied to the viewport only. The catalogue and playback order stay untouched. */
internal data class CollectionWindow(val height: Int, val before: Int, val after: Int) {
    companion object {
        fun measure(count: Int, row: Int, limit: Int): CollectionWindow {
            val lines = when (count) {
                0 -> 0
                1 -> 1
                2, 3 -> 3
                else -> 5
            }
            val height = minOf(limit, row * lines)
            val spare = (height - row).coerceAtLeast(0)
            return CollectionWindow(height, spare / 2, spare - spare / 2)
        }
    }
}

internal class MusicCollectionSheet(
    private val activity: MainActivity, private val ui: ShelfUi, private val music: MusicPlayback
) {
    private val colors = MusicPage.colors(ui)
    private val name = label(ui, "", 19, colors.ink(), true)
    private val progress = label(ui, "", 12, colors.muted(), false)
    private var songs = emptyList<MusicStore.Song>()
    private var position = -1
    private var revision = -1
    private var recenter = true
    private var window = CollectionWindow(0, 0, 0)
    private lateinit var close: () -> Unit
    private val adapter = Tracks()
    private val list = object : ListView(activity) {
        private val cap = ui.px(minOf(activity.resources.configuration.screenHeightDp / 2, 376))

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val available = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) cap
                else minOf(cap, MeasureSpec.getSize(heightSpec))
            val rowHeight = if (songs.isEmpty()) 0 else this@MusicCollectionSheet.adapter.rowHeight(widthSpec)
            val size = CollectionWindow.measure(songs.size, rowHeight, available)
            if (window != size) {
                window = size
                recenter = true
            }
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(size.height, MeasureSpec.EXACTLY))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            if (recenter && position in songs.indices) {
                recenter = false
                setSelectionFromTop(position + 1, window.before)
            }
            super.onLayout(changed, l, t, r, b)
        }
    }

    fun show(anchor: View) {
        val shell = ui.column()
        shell.setPadding(ui.px(12), ui.px(12), ui.px(12), ui.px(12))
        shell.background = ContinuousShape.card(colors.card(), ui.dp(24f).toFloat())
        val header = ui.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.px(7), 0, 0, ui.px(10))
        }
        if (android.os.Build.VERSION.SDK_INT >= 28) name.isAccessibilityHeading = true
        progress.fontFeatureSettings = "tnum"
        val stack = ui.column()
        stack.addView(name)
        stack.addView(progress)
        header.addView(stack, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f))
        fun action(icon: Int, label: String, run: Runnable) {
            header.addView(PlayerControls.button(ui, icon, label, colors.accent(),
                Color.TRANSPARENT, 48, 23, run), LinearLayout.LayoutParams(ui.px(48), ui.px(48)))
        }
        action(R.drawable.locate_track, "定位当前曲目") {
            if (position in songs.indices) {
                list.smoothScrollToPositionFromTop(position + 1, window.before, 260)
            }
        }
        action(R.drawable.collection_close, "关闭") { close() }
        shell.addView(header)
        shell.addView(View(activity).apply { setBackgroundColor(colors.border()) },
            LinearLayout.LayoutParams(ShelfUi.MATCH, ui.px(1)).apply { bottomMargin = ui.px(6) })
        list.divider = null
        list.selector = ColorDrawable(Color.TRANSPARENT)
        list.overScrollMode = View.OVER_SCROLL_NEVER
        list.isVerticalScrollBarEnabled = false
        list.adapter = adapter
        shell.addView(list, LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP))
        refresh()
        MusicPage.observe(shell, music, Runnable(::refresh))
        val dismiss = activity.showSettingsMenu(shell, anchor, Runnable {})
        close = { dismiss.accept(null) }
    }

    private fun refresh() {
        val group = music.currentPlaylist
        val members = group?.songs.orEmpty()
        val index = music.currentIndex
        if (songs !== members) {
            // An equivalent rescan should not interrupt browsing.
            recenter = recenter || revision != music.revision || position != index
            songs = members
            revision = music.revision
            adapter.notifyDataSetChanged()
        }
        if (position != index || recenter) {
            position = index
            recenter = true
            update(name, group?.title?.ifBlank { "当前合集" }
                ?: if (music.preparingLibrary) music.libraryProblem ?: "正在读取完整合集…" else "曲目已移出音乐目录")
            update(progress, if (index in songs.indices) "当前合集  ·  ${index + 1} / ${songs.size}" else "")
            list.requestLayout()
        }
        for (i in 0 until list.childCount) {
            (list.getChildAt(i).tag as? MusicPage.Row)?.let(::paintRow)
        }
    }

    private fun paintRow(row: MusicPage.Row) {
        row.refresh(music)
        if (row.view.isActivated && row.view.foreground == null) {
            row.view.foreground = activity.getDrawable(R.drawable.collection_mark)?.mutate()?.apply {
                setTint(colors.accent())
            }
            row.view.foregroundGravity = Gravity.START or Gravity.CENTER_VERTICAL
        } else if (!row.view.isActivated && row.view.foreground != null) {
            row.view.foreground = null
        }
    }

    // Two non-interactive spacers permit exact centering even at either end.
    private inner class Tracks : BaseAdapter() {
        private var measuredHeight = 0
        fun rowHeight(widthSpec: Int): Int {
            if (measuredHeight == 0) {
                val sample = MusicPage.Row(ui, colors, songs.first()) { _, _ -> }.view
                sample.measure(widthSpec, View.MeasureSpec.UNSPECIFIED)
                measuredHeight = sample.measuredHeight
            }
            return measuredHeight
        }

        override fun getCount() = if (songs.isEmpty()) 0 else songs.size + 2
        override fun getItem(index: Int) = songs.getOrNull(index - 1)
        override fun getItemId(index: Int) = index.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(index: Int) = if (isEnabled(index)) 0 else 1
        override fun areAllItemsEnabled() = false
        override fun isEnabled(index: Int) = index in 1..songs.size

        override fun getView(index: Int, recycled: View?, parent: ViewGroup): View {
            val song = getItem(index) ?: return (recycled ?: View(activity)).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = AbsListView.LayoutParams(ShelfUi.MATCH, if (index == 0) window.before else window.after)
            }
            val row = recycled?.tag as? MusicPage.Row ?: MusicPage.Row(ui, colors, song) { item, _ ->
                if (music.open(item.key)) close()
            }.also {
                it.view.tag = it
                it.view.layoutParams = AbsListView.LayoutParams(ShelfUi.MATCH, measuredHeight)
            }
            row.bind(song)
            paintRow(row)
            return row.view
        }
    }
}
