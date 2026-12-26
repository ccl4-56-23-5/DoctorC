package local.bookdoctorc

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

internal object SpeedSheet {
    fun open(activity: MainActivity, ui: ShelfUi, music: MusicPlayback, anchor: View) {
        val song = music.current ?: return
        val colors = MusicPage.colors(ui)
        val shell = ui.column().apply {
            setPadding(ui.dp(16f), ui.dp(17f), ui.dp(16f), ui.dp(12f))
            background = ContinuousShape.card(colors.card(), ui.dp(24f).toFloat())
        }
        var single = music.rates.overrideOf(song.key) != null
        val scope = ui.row()
        val details = ui.text("", 13, colors.muted(), false)
        val tabs = mutableListOf<TextView>()
        val choices = linkedMapOf<Float, TextView>()
        val back = ui.action("本曲跟随全局", {}).apply { setTextColor(colors.accent()) }
        fun paint(button: TextView, selected: Boolean) {
            button.isSelected = selected
            button.setTextColor(if (selected) colors.paper() else colors.ink())
            button.background = PaperMenu.press(ui, if (selected) colors.accent() else colors.paper(), 15)
        }
        fun render() {
            val value = if (single) music.rates.effective(song.key) else music.rates.global
            tabs.forEachIndexed { index, button -> paint(button, (index == 1) == single) }
            choices.forEach { (rate, button) -> paint(button, rate == value) }
            details.text = if (single) "只用于《${song.displayName}》" else "全局默认，其他单曲的专属倍速保留"
            details.maxLines = 2
            details.ellipsize = android.text.TextUtils.TruncateAt.END
            back.visibility = if (music.rates.overrideOf(song.key) != null) View.VISIBLE else View.GONE
        }
        fun add(parent: LinearLayout, text: String, click: () -> Unit): TextView {
            val item = ui.action(text, click).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 0)
                minWidth = 0
            }
            parent.addView(item, LinearLayout.LayoutParams(0, ui.dp(48f), 1f).apply {
                setMargins(ui.dp(3f), ui.dp(3f), ui.dp(3f), ui.dp(3f))
            })
            return item
        }
        val header = ui.row().apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(ui.text("播放倍速", 19, colors.ink(), true), LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f))
        shell.addView(header)
        shell.addView(scope)
        tabs.add(add(scope, "全局") { single = false; render() })
        tabs.add(add(scope, "单曲") { single = true; render() })
        details.setPadding(ui.dp(5f),ui.dp(9f),ui.dp(5f),ui.dp(9f))
        shell.addView(details)
        val close = activity.showSettingsMenu(shell, anchor, Runnable {})
        header.addView(ui.action("完成") { close.accept(null) }.apply { setTextColor(colors.accent()) })
        for (group in listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 1.1f).sorted().chunked(4)) {
            val row = ui.row()
            shell.addView(row)
            for (rate in group) choices[rate] = add(row, MusicRates.title(rate)) {
                if (music.current?.key != song.key) { close.accept(null); return@add }
                music.setRate(song.key, rate, single)
                close.accept(null)
            }
        }
        back.setOnClickListener {
            if (music.current?.key == song.key) music.setRate(song.key, null, true)
            close.accept(null)
        }
        shell.addView(back)
        render()
    }
}
