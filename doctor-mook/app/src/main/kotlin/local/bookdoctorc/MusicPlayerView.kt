package local.bookdoctorc

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

import local.bookdoctorc.MusicPage.Companion.colors
import local.bookdoctorc.MusicPage.Companion.label
import local.bookdoctorc.MusicPage.Companion.artwork
import local.bookdoctorc.MusicPage.Companion.update
import local.bookdoctorc.MusicPage.Companion.timestamp
import local.bookdoctorc.MusicPage.Companion.observe
import local.bookdoctorc.MusicPage.Companion.fallbackArt
import local.bookdoctorc.MusicPage.Companion.MODE_ICONS

internal class MusicPlayerView(private val activity: MainActivity, private val ui: ShelfUi, private val music: MusicPlayback) {
    companion object {
        @JvmStatic fun heading(ui: ShelfUi, music: MusicPlayback): View {
            val colors = colors(ui)
            val compact = ui.context.resources.configuration.fontScale > 1.18f
            val header = ui.column().apply { gravity = Gravity.CENTER }
            val album = label(ui, "", if (compact) 13 else 15, colors.ink(), true)
            val state = label(ui, "", if (compact) 10 else 11, colors.muted(), false)
            state.fontFeatureSettings = "tnum"
            for (line in listOf(album, state)) {
                line.gravity = Gravity.CENTER
                line.includeFontPadding = false
                header.addView(line)
            }
            observe(header, music, Runnable {
                val group = music.currentPlaylist
                val status = when {
                    music.current == null -> "音乐"
                    music.problem != null -> "播放中断"
                    music.wantsPlayback -> "正在播放"
                    else -> "已暂停"
                }
                update(album, group?.title?.ifBlank { "音乐" } ?: "音乐")
                update(state, if (group != null && music.currentIndex >= 0)
                    "$status  ·  ${music.currentIndex + 1} / ${group.songs.size}" else status)
            })
            return header
        }
    }

    val view = ui.column()
    val backdrop = MusicPlayerBackdrop(ui)
    private val cover = MusicPage.cardImage(ui)
    private val colors = colors(ui)
    private val title = label(ui, "", if (activity.resources.configuration.screenWidthDp < 352) 22 else 26, colors.ink(), true).apply {
        letterSpacing = -.018f
        PlayerControls.wrapMetadata(this)
    }
    private val sub = label(ui, "", 14, colors.muted(), false)
    private val position = ui.text("", 11, colors.muted(), false)
    private val duration = ui.text("", 11, colors.muted(), false)
    private val seek = MusicTimeline(ui)
    private val primarySize = if (activity.resources.configuration.screenWidthDp < 352) 62 else 72
    private val action = PlayerControls.button(ui, R.drawable.play_glyph, "播放",
        if (ui.dark) colors.paper() else Color.WHITE, colors.accent(), primarySize, 35, music::toggle).apply {
        val shades = if (ui.dark) intArrayOf(0xffd8e8ff.toInt(), colors.accent(), 0xff8dafe5.toInt())
            else intArrayOf(0xff5678a8.toInt(), colors.accent(), 0xff243c60.toInt())
        val disk = GradientDrawable(GradientDrawable.Orientation.TL_BR, shades).apply {
            shape = GradientDrawable.OVAL
            setStroke(1, 0x40ffffff)
        }
        background = RippleDrawable(ColorStateList.valueOf(0x38ffffff), disk, null)
        elevation = ui.dp(5f).toFloat()
        if (Build.VERSION.SDK_INT >= 28) outlineSpotShadowColor = colors.accent()
    }
    private val previous = PlayerControls.button(ui, R.drawable.previous_glyph, "上一首",
        colors.ink(), Color.TRANSPARENT, 56, 32, music::previous)
    private val next = PlayerControls.button(ui, R.drawable.next_glyph, "下一首",
        colors.ink(), Color.TRANSPARENT, 56, 32) { music.next() }
    private val modeHint = ui.text("", 12, colors.accent(), true).apply {
        gravity = Gravity.CENTER
        isSingleLine = true
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val hideMode = Runnable {
        modeHint.animate().alpha(0f).setDuration(140).setInterpolator(Transitions.EASE)
            .withEndAction { modeHint.text = "" }.start()
    }
    private val mode = PlayerControls.button(ui, MODE_ICONS[music.modeIndex()], "播放模式",
        colors.accent(), Color.TRANSPARENT, 48, 24) {
        music.cycleMode()
        modeHint.removeCallbacks(hideMode)
        modeHint.animate().cancel()
        modeHint.alpha = 1f
        modeHint.text = music.currentModeName()
        modeHint.postDelayed(hideMode, 1600L)
    }
    private val queue = PlayerControls.button(ui, R.drawable.queue_glyph, "当前合集",
        colors.accent(), Color.TRANSPARENT, 48, 24, ::openQueue)
    private val artStage = DissolveLayout(activity)
    private val coverFace = FrameLayout(activity)
    private val lyrics = LyricViewport(ui, ::tapLyric) { down ->
        touching = down
        if (!down) manualUntil = SystemClock.uptimeMillis() + 3200
    }
    private val scroll = lyrics.scroll
    private val words = ui.column()
    private val rateButton = ui.action("1×") {}.apply {
        gravity = Gravity.CENTER
        background = android.graphics.drawable.InsetDrawable(
            PaperMenu.press(ui, if (ui.dark) 0x263e649a else 0x85ffffff.toInt(), 16), 0, ui.px(8), 0, ui.px(8))
        setPadding(ui.px(10), 0, ui.px(9), 0)
        val chevron = activity.getDrawable(R.drawable.rate_chevron)!!.mutate()
        chevron.setTint(colors.accent())
        setCompoundDrawablesWithIntrinsicBounds(null, null, chevron, null)
        compoundDrawablePadding = ui.px(3)
        setSingleLine()
        setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        setTextColor(colors.accent())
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
        val compact = config.screenHeightDp < 740 || config.fontScale > 1.2f
        view.setPadding(0, ui.px(if (wide) 28 else if (compact) 8 else 17), 0, ui.px(if (compact) 12 else 24))
        val side = ui.px(if (wide) minOf(414, (config.screenWidthDp - 148) / 2,
            (config.screenHeightDp * .65f).roundToInt()) else
            minOf(346, config.screenWidthDp - 64, (config.screenHeightDp * (if (compact) .39f else .45f)).roundToInt()).coerceAtLeast(132))
        view.clipChildren = false
        view.clipToPadding = false
        // Keep the two dissolve layers at the same Z. Only their common stage casts a shadow.
        artStage.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                cover.background.setBounds(0, 0, view.width, view.height)
                cover.background.getOutline(outline)
                outline.alpha = if (ui.dark) .6f else .42f
            }
        }
        if (Build.VERSION.SDK_INT >= 28) {
            artStage.outlineAmbientShadowColor = if (ui.dark) Color.BLACK else 0xff314d75.toInt()
            artStage.outlineSpotShadowColor = artStage.outlineAmbientShadowColor
        }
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
        val controls = ui.column().apply { clipChildren = false }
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
            val controlWidth = ui.px(minOf(346, config.screenWidthDp - 56).coerceAtLeast(252))
            view.addView(controls, LinearLayout.LayoutParams(controlWidth, ShelfUi.WRAP, 1f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = ui.px(if (compact) 14 else 24)
            })
        }
        val track = ui.row().apply { gravity = Gravity.CENTER_VERTICAL }
        if (Build.VERSION.SDK_INT >= 28) title.isAccessibilityHeading = true
        controls.addView(title)
        PlayerControls.wrapMetadata(sub)
        track.addView(sub, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f))
        track.addView(rateButton, LinearLayout.LayoutParams(ui.px(78), ui.px(48)).apply { marginStart = ui.px(8) })
        controls.addView(track)
        controls.addView(View(activity), LinearLayout.LayoutParams(1, ui.px(if (compact) 4 else 12), if (wide) 0f else .36f))
        listOf(position, duration).forEach {
            it.fontFeatureSettings = "tnum"
            it.textSize = 12f
            it.letterSpacing = .025f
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
        controls.addView(seek, LinearLayout.LayoutParams(ShelfUi.MATCH, ui.px(48)))
        val ruler = ui.row()
        ruler.setPadding(seek.paddingLeft, 0, seek.paddingRight, 0)
        ruler.addView(position, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f))
        ruler.addView(modeHint, LinearLayout.LayoutParams(ShelfUi.WRAP, ShelfUi.WRAP))
        duration.gravity = Gravity.END
        ruler.addView(duration, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f))
        controls.addView(ruler)
        controls.addView(View(activity), LinearLayout.LayoutParams(1, ui.px(if (compact) 16 else 30), if (wide) 0f else .64f))
        val buttons = ui.row().apply { gravity = Gravity.CENTER_VERTICAL }
        val primary = ui.px(primarySize)
        for (item in listOf(mode, previous, action, next, queue)) {
            if (item === action) buttons.addView(item, LinearLayout.LayoutParams(primary, primary))
            else buttons.addView(item, LinearLayout.LayoutParams(0,
                ui.px(if (item === previous || item === next) 56 else 48), 1f))
        }
        buttons.clipChildren = false
        controls.addView(buttons)
        view.setTag(R.id.player_parts, PlayerMorph.Player(backdrop, artStage, title, sub,
            rateButton, seek, position, duration, buttons, cover))
        lyricFrame(0f)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                modeHint.removeCallbacks(hideMode)
                modeHint.animate().cancel()
                modeHint.text = ""
                lyricMotion.stop()
                lyricMotion.set(if (lyricsShown) 1f else 0f)
            }
        })
        observe(view, music, listener)
        sync()
    }

    private fun openQueue() { showQueue(queue) }

    private fun toggleLyrics() {
        lyricsShown = !lyricsShown
        lyrics.importantForAccessibility = if (lyricsShown) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        cover.contentDescription = if (lyricsShown) null else "显示歌词"
        cover.importantForAccessibility = if (lyricsShown) View.IMPORTANT_FOR_ACCESSIBILITY_NO
            else View.IMPORTANT_FOR_ACCESSIBILITY_YES
        if (lyricsShown) {
            touching = false
            manualUntil = 0
        }
        if (lyricsShown) bindLyrics(true)
        lyricMotion.move(if (lyricsShown) 1f else 0f, null)
    }

    private fun lyricFrame(fraction: Float) {
        val mask = ArtworkMotion.dissolve(fraction)
        artStage.pair(coverFace, lyrics, mask)
        cover.isClickable = !lyricsShown || mask == 0f
        artStage.elevation = ui.px(12) * ArtworkMotion.shadow(fraction)
        backdrop.reveal(mask)
    }

    private fun seekLyric(at: Long) {
        touching = false
        manualUntil = 0L
        music.seekTo(at)
        if (!music.wantsPlayback) music.resume()
    }

    private fun tapLyric(x: Float, y: Float) {
        if (!lyricsShown) return toggleLyrics()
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

    private fun showQueue(anchor: View) = MusicCollectionSheet(activity, ui, music).show(anchor)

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
        update(title, if (selected != null) music.title else "音乐")
        update(sub, if (selected != null) music.problem ?: music.artist
            else if (music.scanning) "正在恢复曲目…" else "曲目不可用，请检查音乐文件夹")
        PlayerControls.available(action, selected != null)
        PlayerControls.available(previous, selected != null && music.canSkipPrevious)
        PlayerControls.available(next, selected != null && music.canSkipNext)
        PlayerControls.available(queue, selected != null && music.currentInLibrary() != null)
        PlayerControls.available(rateButton, selected != null)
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
            PlayerControls.playing(action, !paused)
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
