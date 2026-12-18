package local.bookdoctorc

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

import local.bookdoctorc.MusicPage.Companion.colors
import local.bookdoctorc.MusicPage.Companion.iconButton
import local.bookdoctorc.MusicPage.Companion.image
import local.bookdoctorc.MusicPage.Companion.label
import local.bookdoctorc.MusicPage.Companion.artwork
import local.bookdoctorc.MusicPage.Companion.update
import local.bookdoctorc.MusicPage.Companion.button
import local.bookdoctorc.MusicPage.Companion.timestamp
import local.bookdoctorc.MusicPage.Companion.observe
import local.bookdoctorc.MusicPage.Companion.fallbackArt
import local.bookdoctorc.MusicPage.Companion.MODE_ICONS
import local.bookdoctorc.MusicPage.Row

internal class MusicPlayerView(private val activity: MainActivity, private val ui: ShelfUi, private val music: MusicPlayback) {
    val view = ui.column()
    val backdrop = MusicPlayerBackdrop(ui)
    private val cover = image(ui, 30)
    private val colors = colors(ui)
    private val title = label(ui, "", 26, colors.ink(), true).apply {
        letterSpacing = -.026f
        maxLines = 2
    }
    private val sub = label(ui, "", 14, colors.muted(), false)
    private val position = ui.text("", 11, colors.muted(), false)
    private val duration = ui.text("", 11, colors.muted(), false)
    private val seek = MusicTimeline(ui)
    private val action = iconButton(ui, if (ui.dark) 0xff17243a.toInt() else Color.WHITE)
    private val mode = iconButton(ui, colors.ink())
    private val artStage = DissolveLayout(activity)
    private val coverFace = FrameLayout(activity)
    private val lyrics = LyricViewport(ui, ::tapLyric) { down ->
        touching = down
        if (!down) manualUntil = SystemClock.uptimeMillis() + 3200
    }
    private val scroll = lyrics.scroll
    private val words = ui.column()
    private val rateButton = ui.action("1×") {}.apply {
        setPadding(ui.px(4), 0, 0, 0)
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        background = PaperMenu.press(ui, Color.TRANSPARENT, 20)
        val chevron = activity.getDrawable(R.drawable.rate_chevron)!!.mutate()
        chevron.setTint(colors.muted())
        setCompoundDrawablesWithIntrinsicBounds(null, null, chevron, null)
        compoundDrawablePadding = ui.px(3)
        setSingleLine()
        setAutoSizeTextTypeUniformWithConfiguration(11, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        setTextColor(colors.muted())
        setOnClickListener { SpeedSheet.open(activity, ui, music, it) }
    }
    private val lyricMotion = MotionProgress(440, Transitions.OPEN_CLOSE, ::lyricFrame)
    private var lyricsShown = false
    private var lyricsKey: String? = null
    private var renderedLyrics: List<MusicMetadata.Line>? = null
    private data class LyricRow(val at: Long?, val text: TextView, var blur: Int = -1)
    private var lyricRows = emptyList<LyricRow>()
    private val edgeBlurs by lazy {
        arrayOfNulls<RenderEffect>(5).also { effects ->
            if (Build.VERSION.SDK_INT >= 31) for (level in 1..4) {
                val radius = level * ui.px(1).toFloat()
                effects[level] = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL)
            }
        }
    }
    private var activeLine: TextView? = null
    private var followPending = false
    private var touching = false
    private var manualUntil = 0L
    private var picture: Bitmap? = null
    private var pictureKey: String? = null
    private var seeking = false
    private var modeIndex = -1
    private var paused = true
    private val listener = Runnable { sync() }

    init {
        val config = activity.resources.configuration
        val wide = TabletLayout.wide(ui)
        view.setPadding(0, ui.px(if (wide) 28 else 17), 0, ui.px(26))
        val side = ui.px(if (wide) minOf(414, (config.screenWidthDp - 148) / 2,
            (config.screenHeightDp * .65f).roundToInt()) else
            minOf(346, config.screenWidthDp - 64, (config.screenHeightDp * .45f).roundToInt()).coerceAtLeast(132))
        coverFace.addView(cover, FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH))
        artStage.addView(coverFace, FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH))
        // Keep both masked children at Z=0 so the renderer cannot reorder them outside the clip.
        cover.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        cover.contentDescription = "显示歌词"
        cover.setOnClickListener { toggleLyrics() }
        scroll.addView(words, FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP))
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> blurLyricEdges() }
        scroll.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) {
                padLyrics()
                if (lyricsShown) bindLyrics(true)
            }
        }
        artStage.addView(lyrics, FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH))
        val stageSize = LinearLayout.LayoutParams(side, side).apply { gravity = Gravity.CENTER_HORIZONTAL }
        val controls = ui.column()
        if (wide) {
            val console = ui.row()
            console.gravity = Gravity.CENTER_VERTICAL
            console.addView(artStage, stageSize)
            console.addView(controls, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f).apply {
                marginStart = ui.px(42); marginEnd = ui.px(18)
            })
            view.addView(console)
        } else {
            view.addView(artStage, stageSize)
            val controlWidth = ui.px(minOf(346, config.screenWidthDp - 64).coerceAtLeast(166))
            view.addView(controls, LinearLayout.LayoutParams(controlWidth, ShelfUi.WRAP, 1f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = ui.px(18)
            })
        }
        val track = ui.row().apply { gravity = Gravity.CENTER_VERTICAL }
        if (Build.VERSION.SDK_INT >= 28) title.isAccessibilityHeading = true
        val caption = ui.text("正在播放", 11, colors.accent(), true)
        caption.letterSpacing = .16f
        caption.setPadding(0,0,0,ui.px(6))
        controls.addView(caption)
        controls.addView(title)
        sub.maxLines = 2
        track.addView(sub, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f))
        track.addView(rateButton, LinearLayout.LayoutParams(ui.px(90), ui.px(44)))
        controls.addView(track)
        controls.addView(View(activity), LinearLayout.LayoutParams(1, ui.px(16), if (wide) 0f else .24f))
        listOf(position, duration).forEach {
            it.fontFeatureSettings = "tnum"
            it.textSize = 12f
        }
        position.setTextColor(colors.accent())
        seek.contentDescription = "播放进度"
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                bar.invalidate()
                if (user) {
                    seek.stopFollowing()
                    val at = music.duration * value / bar.max
                    update(position, timestamp(at))
                    if (!seeking) music.seekTo(at)
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar) { seeking = true; seek.dragging(true) }
            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                seek.dragging(false)
                music.seekTo(music.duration * bar.progress / bar.max)
            }
        })
        controls.addView(seek, LinearLayout.LayoutParams(ShelfUi.MATCH, ui.px(44)))
        val ruler = ui.row()
        ruler.addView(position, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f))
        ruler.addView(duration)
        controls.addView(ruler)
        controls.addView(View(activity), LinearLayout.LayoutParams(1, ui.px(if (wide) 38 else 32), 1f))
        val buttons = ui.row().apply { gravity = Gravity.CENTER_VERTICAL }
        mode.setOnClickListener { music.cycleMode() }
        val queue = transport(R.drawable.queue_glyph, "播放队列") {}
        queue.setOnClickListener { showQueue(queue) }
        val previous = transport(R.drawable.previous_glyph, "上一首", music::previous)
        val next = transport(R.drawable.next_glyph, "下一首") { music.next() }
        action.background = PaperMenu.press(ui, colors.accent(), 34)
        action.setImageResource(R.drawable.play_glyph)
        action.contentDescription = "播放"
        action.setOnClickListener { music.toggle() }
        val primary = ui.px(if (wide) 68 else 64)
        for (item in listOf(mode, previous, action, next, queue)) {
            if (item === action) buttons.addView(item, LinearLayout.LayoutParams(primary, primary))
            else buttons.addView(item, LinearLayout.LayoutParams(0, ui.px(48), 1f))
        }
        buttons.background = ui.rounded(colors.card(), 40)
        buttons.setPadding(ui.px(4),ui.px(5),ui.px(4),ui.px(5))
        controls.addView(buttons)
        view.setTag(R.id.player_parts, PlayerMorph.Player(backdrop, artStage, title, sub,
            rateButton, seek, position, duration, buttons, ui.dp(30f)))
        lyricFrame(0f)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                lyricMotion.stop()
                lyricMotion.set(if (lyricsShown) 1f else 0f)
            }
        })
        observe(view, music, listener)
        sync()
    }

    private fun transport(resource: Int, description: String, click: () -> Unit) =
        iconButton(ui, colors.ink()).apply {
            setImageResource(resource)
            contentDescription = description
            setOnClickListener { click() }
        }

    private fun toggleLyrics() {
        lyricsShown = !lyricsShown
        cover.isClickable = !lyricsShown
        lyrics.importantForAccessibility = if (lyricsShown) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        cover.contentDescription = if (lyricsShown) null else "显示歌词"
        cover.importantForAccessibility = if (lyricsShown) View.IMPORTANT_FOR_ACCESSIBILITY_NO
            else View.IMPORTANT_FOR_ACCESSIBILITY_YES
        if (lyricsShown) {
            touching = false
            manualUntil = 0
        }
        lyricMotion.move(if (lyricsShown) 1f else 0f, null)
        if (lyricsShown) bindLyrics(true)
    }

    private fun lyricFrame(fraction: Float) {
        artStage.pair(coverFace, lyrics, fraction)
        backdrop.reveal(fraction)
    }

    private fun seekLyric(at: Long) {
        touching = false
        manualUntil = 0L
        music.seekTo(at)
        if (!music.wantsPlayback) music.resume()
    }

    private fun tapLyric(x: Float, y: Float) {
        if (!lyricsShown) return
        val offset = y + scroll.scrollY - words.top
        for (line in lyricRows) {
            val row = line.text
            if (offset < row.top || offset >= row.bottom) continue
            val layout = row.layout ?: continue
            val textY = offset - row.top - row.totalPaddingTop
            val textX = x - words.left - row.left - row.totalPaddingLeft
            if (textY >= 0 && textY < layout.height) {
                val index = layout.getLineForVertical(textY.toInt())
                if (textX >= layout.getLineLeft(index) && textX <= layout.getLineRight(index)) {
                    line.at?.let(::seekLyric) ?: toggleLyrics()
                    return
                }
            }
            break
        }
        toggleLyrics()
    }

    private fun padLyrics() {
        val centered = (scroll.height / 2 - ui.px(22)).coerceAtLeast(0)
        words.setPadding(ui.px(14), centered, ui.px(14), centered)
    }

    private fun blurLyricEdges() {
        if (Build.VERSION.SDK_INT < 31 || scroll.height <= 0) return
        val edge = ui.px(43).toFloat()
        for (line in lyricRows) {
            val center = (line.text.top + line.text.bottom) / 2f - scroll.scrollY
            val distance = minOf(center, scroll.height - center)
            val level = ((1f - distance / edge) * 4f).roundToInt().coerceIn(0, 4)
            if (level == line.blur) continue
            line.blur = level
            line.text.setRenderEffect(edgeBlurs[level])
        }
    }

    private fun bindLyrics(reveal: Boolean = false) {
        val song = music.current
        val key = song?.let { "${it.key}|${it.modified}|${it.bytes}" }
        val metadata = song?.let(music::cached)
        val lines = metadata?.lyrics
        val message = when {
            song == null || metadata?.lyricsComplete == true -> "这首曲目没有内嵌歌词"
            metadata == null -> "正在读取内嵌歌词…"
            else -> "这首曲目没有内嵌歌词"
        }
        if (key != lyricsKey || lines !== renderedLyrics || words.childCount == 0) {
            lyricsKey = key
            renderedLyrics = lines
            words.removeAllViews()
            scroll.scrollTo(0, 0)
            activeLine = null
            if (lines.isNullOrEmpty()) {
                lyricRows = emptyList()
                words.addView(ui.text(message, 14, colors.muted(), false).apply {
                    gravity = Gravity.CENTER
                    minHeight = ui.px(44)
                })
                song?.let(music::request)
            } else {
                lyricRows = lines.map { line ->
                    val at = line.millis
                    val row = ui.text(line.text, if (TabletLayout.wide(ui)) 20 else 17, colors.muted(), false)
                    row.gravity = Gravity.CENTER
                    row.setLineSpacing(ui.px(3).toFloat(), 1f)
                    row.setPadding(0, ui.px(9), 0, ui.px(9))
                    row.minimumHeight = ui.px(45)
                    words.addView(row, LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP))
                    if (at != null) {
                        row.contentDescription = timestamp(at) + " " + line.text
                        row.setOnClickListener { seekLyric(at) }
                    }
                    LyricRow(at, row)
                }
            }
            padLyrics()
        } else if (lines.isNullOrEmpty()) {
            update(words.getChildAt(0) as TextView, message)
        }
        val active = lyricRows.lastOrNull { it.at != null && it.at <= music.position }?.text
        val changed = activeLine !== active
        if (changed) {
            activeLine?.setTextColor(colors.muted())
            activeLine?.setTypeface(null, Typeface.NORMAL)
            active?.setTextColor(colors.ink())
            active?.setTypeface(null, Typeface.BOLD)
            activeLine = active
        }
        followPending = active != null && (reveal || changed || followPending)
        if (active != null && followPending && !touching && SystemClock.uptimeMillis() >= manualUntil) {
            followPending = false
            scroll.post {
                if (lyricsShown && activeLine === active) {
                    val target = (active.top + active.height / 2 - scroll.height / 2).coerceAtLeast(0)
                    if (reveal) scroll.scrollTo(0, target) else scroll.smoothScrollTo(0, target)
                    blurLyricEdges()
                }
            }
        } else if (reveal) scroll.post { blurLyricEdges() }
    }

    private fun showQueue(anchor: View) {
        val shell = ui.column()
        shell.setPadding(ui.px(13), ui.px(8), ui.px(13), ui.px(12))
        shell.background = ui.rounded(colors.card(), 24)
        val header = ui.row()
        header.gravity = Gravity.CENTER_VERTICAL
        header.addView(ui.text("播放队列", 18, colors.ink(), true), LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f))
        shell.addView(header)
        val queueScroll = TrackViewport(activity)
        val body = ui.column()
        queueScroll.addView(body)
        val height = minOf(activity.resources.configuration.screenHeightDp / 2, 368)
        shell.addView(TrackLocator.wrap(ui, music, queueScroll, body), LinearLayout.LayoutParams(ShelfUi.MATCH, ui.px(height)))
        val close = activity.showSettingsMenu(shell, anchor, Runnable {})
        header.addView(button(ui, colors, "关闭", { close.accept(null) }))
        var rows = emptyList<Row>()
        var members = emptyList<MusicStore.Song>()
        observe(shell, music, Runnable {
            val current = music.currentList()
            if (current !== members) {
                members = current
                body.removeAllViews()
                rows = members.map { song ->
                    Row(ui, colors, song) { item, _ -> if (music.open(item.key)) close.accept(null) }.also { body.addView(it.view) }
                }
            }
            rows.forEach { it.refresh(music) }
        })
    }

    private fun sync() {
        val selected = music.current
        val label = MusicRates.title(music.speed)
        update(rateButton, label)
        rateButton.contentDescription = "播放倍速 " + label + if (selected != null && music.rates.overrideOf(selected.key) != null) " 单曲" else " 全局"
        val bitmap = music.cover
        val key = selected?.folderId
        if (music.coverHandoff(bitmap) != CoverHandoff.HOLD && (key != pictureKey || picture !== bitmap)) {
            picture = bitmap
            pictureKey = key
            artwork(cover, bitmap, key)
            backdrop.show(bitmap, key?.let(::fallbackArt) ?: 0)
        }
        update(title, music.title)
        update(sub, music.problem ?: music.artist)
        if (!seeking) {
            update(position, timestamp(music.position))
            val progress = if (music.duration > 0)
                (music.position * seek.max / music.duration).toInt().coerceIn(0, seek.max) else 0
            if (seek.progress != progress) {
                val smooth = music.playing && progress > seek.progress &&
                    (progress - seek.progress) * music.duration / seek.max < 1500
                seek.follow(progress, smooth)
            }
        }
        val ready = music.duration > 0
        update(duration, timestamp(music.duration))
        val stopped = !music.wantsPlayback
        if (paused != stopped) {
            paused = stopped
            action.setImageResource(if (paused) R.drawable.play_glyph else R.drawable.pause_glyph)
            action.contentDescription = if (paused) "播放" else "暂停"
        }
        if (seek.isEnabled != ready) seek.isEnabled = ready
        if (modeIndex != music.modeIndex()) {
            modeIndex = music.modeIndex()
            mode.setImageResource(MODE_ICONS[modeIndex])
            mode.contentDescription = "播放模式 · " + music.currentModeName()
        }
        if (lyricsShown) bindLyrics()
    }
}
