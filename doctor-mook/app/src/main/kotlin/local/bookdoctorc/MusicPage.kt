package local.bookdoctorc

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.widget.ImageButton
import android.view.ViewTreeObserver
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.example.clmplayer.LibraryItem
import java.util.Locale
import kotlin.math.roundToInt

internal fun ShelfUi.px(value: Int) = dp(value.toFloat())

internal class MusicPage(
    private val activity: MainActivity, private val ui: ShelfUi, private val content: LinearLayout,
    private val viewport: TrackViewport, private val music: MusicPlayback, host: FrameLayout
) {
    internal val colors = colors(ui)
    private val picksHeader = ui.text("猜你想听", 17, colors.ink(), true)
    private val rail = HorizontalScrollView(activity)
    private val posters = ui.row()
    private val picks = ArrayList<Pick>()
    private val featured = FrameLayout(activity)
    private val podcast = ClmPlayback.get(activity)
    private val podcastObserver = Runnable { refreshFeature() }
    private val playlists = ui.row()
    private val songs = ui.column()
    private val cue = ui.text("", 12, colors.muted(), false)
    private val more = button(ui, colors, "继续浏览曲目 ↓", ::append)
    private val visibleRows = ArrayList<Row>()
    private var highlighted: View? = null
    private var generation = -1
    private var bag: List<MusicStore.Song> = emptyList()
    private var index = 0
    private var last: String? = null
    private var pendingAppend = false
    private var preparingPlaylist = false
    private val recentArt = cardImage(ui)
    private val recentCaption = label(ui, "", 12, colors.accent(), false)
    private val recentTitle = label(ui, "", 15, colors.ink(), true)
    private val recentCount = label(ui, "", 12, colors.muted(), false)
    private var recentBinding: ArtBinding? = null
    private var recentPodcastArt: Bitmap? = null
    private var recentPlaylistId: String? = null
    private val playlistArt = ArrayList<ArtBinding>()
    private val listener = Runnable { render() }
    private val locator = TrackLocator(ui, music, host, viewport, songs, GlassDock.stripBottomPx(ui)) { song ->
        // Bring the actual track forward in this shuffle, even after the 240-row window has advanced.
        val remaining = bag.drop(index).filterNot { it.key == song.key }
        bag = listOf(song) + remaining
        index = 0
        append()
    }.apply {
        onTarget = { row ->
            highlighted = row
            refreshArtwork()
        }
    }

    init {
        DesignHome.header(activity, ui, DesignHome.music(ui.dark), content, "音乐", false, "搜索曲目") { search(it) }
        val wide = TabletLayout.wide(ui)
        val library = if (wide) ui.column() else content
        val tracks = if (wide) ui.column() else content
        if (wide) {
            val columns = ui.row()
            columns.gravity = Gravity.TOP
            columns.addView(library, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f).apply { marginEnd = ui.px(28) })
            columns.addView(tracks, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1.05f))
            content.addView(columns)
        }
        library.addView(picksHeader)
        rail.isHorizontalScrollBarEnabled = false
        rail.addView(posters, FrameLayout.LayoutParams(ShelfUi.WRAP, ShelfUi.WRAP))
        library.addView(rail, LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP).apply { topMargin = ui.px(9) })
        rail.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) sizePosters(right - left)
        }
        buildFeature()
        library.addView(featured, LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP).apply { topMargin = ui.px(10) })
        featured.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                podcast.addObserver(podcastObserver)
                refreshFeature()
            }
            override fun onViewDetachedFromWindow(v: View) = podcast.removeObserver(podcastObserver)
        })
        ui.spacer(library, 13)
        library.addView(ui.text("歌单", 17, colors.ink(), true))
        ui.spacer(library, 6)
        val albumScroll = HorizontalScrollView(activity)
        albumScroll.isHorizontalScrollBarEnabled = false
        albumScroll.addView(playlists, FrameLayout.LayoutParams(ShelfUi.WRAP, ShelfUi.WRAP))
        library.addView(albumScroll)
        cue.setPadding(0, ui.px(8), 0, ui.px(8))
        library.addView(cue)
        ui.spacer(tracks, if (wide) 0 else 9)
        tracks.addView(ui.text("曲目", 17, colors.ink(), true))
        tracks.addView(songs)
        tracks.addView(more, LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP))
        observe(content, music, listener)
        render()
    }

    fun scrolled() {
        refreshArtwork()
        if (visibleRows.size > 240) scheduleTrim()
        if (locator.busy || pendingAppend || viewport.scrollY <= 0 || music.tracks.size < 2) return
        val remaining = content.height + viewport.paddingBottom - viewport.height - viewport.scrollY
        if (remaining < maxOf(ui.px(320), viewport.height * 2 / 3)) {
            pendingAppend = true
            content.post {
                pendingAppend = false
                if (content.isAttachedToWindow && !locator.busy) append()
            }
        }
    }

    private fun render() {
        if (generation != music.revision) {
            generation = music.revision
            populatePicks()
            val oldRows = visibleRows.toList()
            playlists.removeAllViews()
            playlistArt.clear()
            val width = ui.px(((activity.resources.configuration.screenWidthDp - 56) / 3).coerceIn(82, 140))
            for (playlist in music.playlists) {
                val tile = ui.column()
                val first = playlist.songs.first()
                val cover = cardImage(ui)
                tile.addView(cover, LinearLayout.LayoutParams(width, (width * .8f).roundToInt()))
                val title = label(ui, playlist.title, 13, colors.ink(), true)
                title.setPadding(0, ui.px(6), 0, 0)
                tile.setTag(R.id.motion_heading, title)
                tile.setTag(R.id.motion_art, cover)
                tile.addView(title)
                tile.addView(ui.text(playlist.songs.size.toString() + " 首", 11, colors.muted(), false))
                Transitions.attachPress(tile, 0.96f)
                tile.setOnClickListener { openPlaylist(playlist.id, it) }
                playlists.addView(tile, LinearLayout.LayoutParams(width, ShelfUi.WRAP).apply { marginEnd = ui.px(9) })
                playlistArt += ArtBinding(first, cover)
            }
            songs.removeAllViews()
            visibleRows.clear()
            val tracks = music.tracks.associateBy { it.key }
            oldRows.asSequence().mapNotNull { row ->
                tracks[row.song.key]?.let { song ->
                    if (row.song.revision == song.revision && row.song.folderId == song.folderId) row else songRow(song)
                }
            }.forEach(::addRow)
            bag = emptyList()
            index = 0
            if (visibleRows.isEmpty()) append()
        }
        refreshFeature()
        val status = when {
            music.libraryProblem != null -> music.libraryProblem
            music.scanning && music.tracks.isEmpty() -> "正在读取音乐目录…"
            music.tracks.isEmpty() -> "在「我的」选择音乐文件夹"
            else -> null
        }
        update(cue, status.orEmpty())
        cue.visibility = if (status == null) View.GONE else View.VISIBLE
        more.visibility = if (music.tracks.size > 1) View.VISIBLE else View.GONE
        refreshArtwork()
    }

    private fun refreshArtwork() {
        picks.forEach { it.refresh() }
        recentBinding?.refresh(music)
        playlistArt.forEach { it.refresh(music) }
        val key = music.current?.key
        if (highlighted?.parent !== songs || highlighted?.getTag(R.id.track_key) != key) {
            highlighted = visibleRows.firstOrNull { it.song.key == key }?.view
        }
        visibleRows.forEach { it.refresh(music, it.view === highlighted) }
    }

    private inner class Pick(val song: MusicStore.Song, fallback: String) {
        val card = FrameLayout(activity)
        private val cover = image(ui, 0)
        private val art = ArtBinding(song, cover, large = true, fallback = fallback)
        private val title = label(ui, song.displayName, 15, Color.WHITE, true)
        private val artist = label(ui, song.folder.substringAfterLast('/'), 11, 0xffdae7fa.toInt(), false)

        init {
            card.background = ui.cardShape(0xff182438.toInt())
            card.clipToOutline = true
            artwork(cover, null, fallback)
            card.addView(cover, FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH))
            card.addView(View(activity).apply {
                background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                    intArrayOf(0xfa0a1629.toInt(), 0xa7142339.toInt(), 0x10142339, 0x00142339))
            }, FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH))
            val words = ui.column()
            words.addView(title)
            ui.spacer(words, 2)
            words.addView(artist)
            card.addView(words, FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP, Gravity.BOTTOM).apply {
                setMargins(ui.px(13), 0, ui.px(13), ui.px(14))
            })
            val play = ImageView(activity).apply {
                background = ui.rounded(0x80122237.toInt(), 16)
                setImageResource(R.drawable.play_glyph)
                scaleType = ImageView.ScaleType.CENTER
            }
            card.addView(play, FrameLayout.LayoutParams(ui.px(30), ui.px(30), Gravity.TOP or Gravity.END).apply {
                setMargins(0, ui.px(11), ui.px(11), 0)
            })
            card.setTag(R.id.track_key, song.key)
            card.setTag(R.id.motion_art, cover)
            card.setTag(R.id.track_parts, PlayerMorph.Row(cover, title, artist, null, ui.dp(18f), false))
            card.setOnClickListener { playSong(activity, music, song, it) }
            Transitions.attachPress(card, .985f)
        }

        fun refresh() {
            art.refresh(music)
            art.tags?.let {
                update(title, it.title)
                update(artist, it.artist)
            }
        }
    }

    private fun sizePosters(width: Int) {
        if (width <= 0) return
        val gap = ui.px(10)
        val cardWidth = when (picks.size) {
            1 -> width
            2 -> (width - gap) / 2
            else -> minOf(ui.px(190), ((width - 2 * gap) / 2.23f).roundToInt())
        }
        val height = if (picks.size == 1) ui.px(182) else (cardWidth * 1.26f).roundToInt().coerceIn(ui.px(150), ui.px(224))
        picks.forEachIndexed { i, pick ->
            pick.card.layoutParams = LinearLayout.LayoutParams(cardWidth, height).apply {
                if (i > 0) marginStart = gap
            }
        }
    }

    private fun populatePicks() {
        val heard = music.history.take(30)
        val skipped = heard.mapTo(HashSet()) { it.key }
        val current = music.current?.key
        if (current != null) skipped.add(current)
        val affinity = heard.groupingBy { it.folderId }.eachCount()
        val day = System.currentTimeMillis() / 86400000L
        val order = compareBy<MusicStore.Song>({ it.key !in skipped }, { it.key != current },
            { affinity[it.folderId] ?: 0 }, { kotlin.random.Random(it.key.hashCode().toLong() xor day).nextInt() })
        val best = java.util.PriorityQueue(12, order)
        for (song in music.tracks) {
            if (best.size == 12 && order.compare(song, best.peek()) <= 0) continue
            if (best.size == 12) best.poll()
            best.add(song)
        }
        posters.removeAllViews()
        picks.clear()
        for (song in best.sortedWith(order.reversed())) {
            val pick = Pick(song, "pick-" + (picks.size % FALLBACK.size))
            picks.add(pick)
            posters.addView(pick.card)
        }
        rail.visibility = if (picks.isEmpty()) View.GONE else View.VISIBLE
        picksHeader.visibility = rail.visibility
        sizePosters(rail.width.takeIf { it > 0 } ?: ui.px(350))
    }

    private fun buildFeature() {
        featured.background = ui.cardShape(colors.control())
        featured.clipToOutline = true
        val row = ui.row()
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(ui.px(10), ui.px(10), ui.px(14), ui.px(10))
        row.addView(recentArt, LinearLayout.LayoutParams(ui.px(44), ui.px(44)))
        val stack = ui.column()
        stack.addView(recentCaption)
        stack.addView(recentTitle)
        row.addView(stack, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f).apply { marginStart = ui.px(12) })
        recentCount.setPadding(ui.px(6), 0, 0, 0)
        row.addView(recentCount)
        row.addView(ui.text("  ›", 19, colors.accent(), true))
        featured.addView(row, FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP))
        featured.setTag(R.id.motion_heading, recentTitle)
        featured.setTag(R.id.motion_art, recentArt)
        featured.setTag(R.id.motion_panel, featured.background)
        Transitions.attachPress(featured, .98f)
        featured.setOnClickListener { anchor ->
            if (activity.playingModule() == ModuleTabs.PODCAST) activity.showNowPlaying(anchor)
            else recentPlaylistId?.let { openPlaylist(it, anchor) }
        }
    }

    private fun refreshFeature() {
        val description: String
        if (activity.playingModule() == ModuleTabs.PODCAST) {
            val album = podcast.displayAlbum.orEmpty()
            val cover = podcast.displayCover
            if (recentBinding != null || recentPodcastArt !== cover || recentArt.drawable == null) {
                recentPodcastArt = cover
                recentArt.scaleType = ImageView.ScaleType.FIT_CENTER
                podcastArtwork(recentArt, cover)
            }
            recentBinding = null
            recentPlaylistId = null
            update(recentCaption, "最近播放 · 播客")
            update(recentTitle, album)
            update(recentCount, if (podcast.openingTitle == null) "第${podcast.selected + 1}章" else "")
            description = "最近播放，打开播客《$album》" + podcast.displayChapter.orEmpty()
        } else {
            val heard = music.current ?: music.history.firstOrNull()
            val playlist = heard?.let { item -> music.playlists.firstOrNull { it.id == item.folderId } }
            if (playlist == null || (!music.isActive && podcast.error != null)) {
                featured.visibility = View.GONE
                return
            }
            recentPodcastArt = null
            recentPlaylistId = playlist.id
            val first = playlist.songs.first()
            if (recentBinding?.matches(first) != true) {
                recentArt.scaleType = ImageView.ScaleType.CENTER_CROP
                recentArt.setImageDrawable(null)
                recentBinding = ArtBinding(first, recentArt).also { it.refresh(music) }
            }
            update(recentCaption, "最近播放 · 音乐")
            update(recentTitle, playlist.title)
            update(recentCount, "${playlist.songs.size}首")
            description = "最近播放，打开歌单 " + playlist.title
        }
        if (featured.contentDescription != description) featured.contentDescription = description
        featured.visibility = View.VISIBLE
    }

    private fun songRow(song: MusicStore.Song) = Row(ui, colors, song) { item, origin ->
        highlighted = origin
        playSong(activity, music, item, origin)
        refreshArtwork()
    }

    private fun addRow(row: Row) {
        visibleRows.add(row)
        songs.addView(row.view)
    }

    private fun append() {
        val source = music.tracks
        if (source.isEmpty() || (source.size == 1 && visibleRows.isNotEmpty())) return
        val added = minOf(source.size, 10)
        if (visibleRows.isEmpty() && bag.isEmpty() && music.initialSongs.isNotEmpty()) {
            val tracks = source.associateBy { it.key }
            val first = music.initialSongs.mapNotNull { tracks[it.key] }
            val firstKeys = first.mapTo(HashSet()) { it.key }
            bag = first + source.filterNot { it.key in firstKeys }.shuffled()
            index = 0
        }
        repeat(added) {
            if (index >= bag.size) {
                val shuffled = source.shuffled().toMutableList()
                if (shuffled.size > 1 && shuffled.first().key == last) {
                    val first = shuffled[0]
                    shuffled[0] = shuffled[1]
                    shuffled[1] = first
                }
                bag = shuffled
                index = 0
            }
            val song = bag[index++]
            addRow(songRow(song))
            last = song.key
        }
        if (visibleRows.size > 240) scheduleTrim()
        refreshArtwork()
    }

    // Never rebase scrollY while OverScroller still publishes absolute offsets from the old list.
    private fun scheduleTrim() {
        content.removeCallbacks(trimRows)
        content.postDelayed(trimRows, 200)
    }
    private val trimRows = object : Runnable {
        override fun run() {
            if (!content.isAttachedToWindow) return
            if (viewport.touching || viewport.isCoasting || locator.busy) { scheduleTrim(); return }
            trimOffscreen()
        }
    }
    private fun trimOffscreen() {
        val trim = visibleRows.size - 240
        if (trim > 0) {
            val before = viewport.scrollY
            var height = 0
            for (i in 0 until trim) {
                val head = visibleRows.first().view
                if (head.height == 0 || height + head.height > before) break
                val removed = visibleRows.removeAt(0)
                height += removed.view.height
                songs.removeViewAt(0)
            }
            viewport.scrollTo(0, (before - height).coerceAtLeast(0))
        }
        refreshArtwork()
    }

    private fun openPlaylist(id: String, anchor: View) {
        val list = music.playlists.firstOrNull { it.id == id } ?: return
        if (preparingPlaylist) return
        preparingPlaylist = true
        music.preparePlaylistPreviews(list.songs) {
            preparingPlaylist = false
            if (!activity.canOpenMusicPlaylist(anchor)) return@preparePlaylistPreviews
            val current = music.playlists.firstOrNull { it.id == id } ?: return@preparePlaylistPreviews
            showPlaylist(current, anchor)
        }
    }

    private fun showPlaylist(list: MusicStore.Playlist, anchor: View) {
        val id = list.id
        val body = ui.column()
        val cover = cardImage(ui)
        val art = ArtBinding(list.songs.first(), cover, large = true)
        body.addView(cover, LinearLayout.LayoutParams(ShelfUi.MATCH, ui.px(177)))
        val heading = label(ui, list.title, 22, colors.ink(), true)
        heading.setPadding(0, ui.px(10), 0, 0)
        body.addView(heading)
        body.setTag(R.id.motion_heading, heading)
        body.setTag(R.id.motion_art, cover)
        val controls = ui.row()
        controls.gravity = Gravity.CENTER_VERTICAL
        controls.addView(ui.text("${list.songs.size} 首", 12, colors.muted(), false),
            LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f))
        val sort = ui.action("", null).apply { setTextColor(colors.accent()) }
        val order = ui.action("", null).apply { setTextColor(colors.accent()) }
        controls.addView(sort)
        controls.addView(order)
        body.addView(controls)
        val rows = ui.column()
        body.addView(rows)
        body.setTag(R.id.track_list, rows)
        var ordering: List<MusicStore.Song> = emptyList()
        var entries: List<Row> = emptyList()
        fun redraw() {
            val current = music.playlists.firstOrNull { it.id == id }?.songs.orEmpty()
            if (current != ordering) {
                ordering = current
                rows.removeAllViews()
                entries = ordering.map { song ->
                    Row(ui, colors, song) { item, origin -> playSong(activity, music, item, origin) }.also { rows.addView(it.view) }
                }
            }
            sort.text = if (music.byAdded) "添加时间" else "文件名"
            order.text = if (music.descending) "降序 ↓" else "升序 ↑"
            art.refresh(music)
            entries.forEach { it.refresh(music) }
        }
        sort.setOnClickListener {
            activity.choose("歌曲排序", arrayOf("文件名", "添加时间"), if (music.byAdded) 1 else 0, sort) { value ->
                music.setSort(value == 1, music.descending)
            }
        }
        order.setOnClickListener { music.setSort(music.byAdded, !music.descending) }
        observe(body, music, Runnable(::redraw))
        redraw()
        activity.musicSurface("歌单", body, anchor, true, null, null)
    }

    private fun search(anchor: View) {
        val page = ui.column()
        val field = activity.input("曲目、文件名或歌单", "").apply {
            setTextColor(colors.ink())
            setHintTextColor(colors.muted())
            highlightColor = colors.control()
        }
        page.addView(field)
        val scroll = TrackViewport(activity)
        val rows = ui.column()
        scroll.addView(rows)
        page.addView(TrackLocator.wrap(ui, music, scroll, rows), LinearLayout.LayoutParams(ShelfUi.MATCH, 0, 1f))
        fun matches(text: String) {
            rows.removeAllViews()
            val term = text.trim()
            val matching = music.playlists.asSequence().flatMap { it.songs.asSequence() }.filter { song ->
                val tags = music.cachedPreview(song)
                term.isEmpty() || sequenceOf(song.name, song.folder, tags?.title.orEmpty(), tags?.artist.orEmpty())
                    .any { it.contains(term, true) }
            }.withCurrent(150, music.current?.key)
            if (matching.isEmpty()) rows.addView(ui.text("没有找到曲目", 13, colors.muted(), false))
            for (song in matching) {
                val row = Row(ui, colors, song) { selected, origin ->
                    (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0)
                    playSong(activity, music, selected, origin)
                }
                rows.addView(row.view)
                row.refresh(music)
                observe(row.view, music, Runnable { row.refresh(music) })
            }
        }
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { matches(s.toString()) }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        matches("")
        var shownRevision = music.revision
        observe(page, music, Runnable {
            if (shownRevision != music.revision) {
                shownRevision = music.revision
                matches(field.text.toString())
            }
        })
        activity.musicSurface("搜索音乐", page, anchor, false, null, Runnable { activity.focusSearch(field) })
    }

    internal class ArtBinding(private val song: MusicStore.Song, private val view: ImageView,
                             private val large: Boolean = false, private val fallback: String = song.folderId) {
        var tags: MusicMetadata.Preview? = null
            private set
        private var largeCover: Bitmap? = null
        private val bounds = Rect()

        fun matches(other: MusicStore.Song): Boolean =
            song.revision == other.revision && song.folderId == other.folderId

        fun refresh(model: MusicPlayback) {
            if (large && largeCover == null) {
                model.cachedArtwork(song)?.let {
                    largeCover = it
                    view.setImageBitmap(it)
                }
            }
            val latest = model.cachedPreview(song)
            if (latest != null && tags !== latest) {
                tags = latest
                if (largeCover == null) artwork(view, latest.thumbnail, fallback)
            }
            val preview = tags
            if (preview != null && (!large || largeCover != null || preview.thumbnail == null)) return
            if (!view.isAttachedToWindow || !view.getLocalVisibleRect(bounds)) return
            if (preview == null) model.requestPreview(song) else model.requestArtwork(song)
        }
    }

    internal class Row(ui: ShelfUi, colors: AudiobookPage.Colors, val song: MusicStore.Song,
                      click: (MusicStore.Song, View) -> Unit) {
        val view = ui.row()
        private val cover = cardImage(ui)
        private val title = label(ui, song.displayName, 15, colors.ink(), true)
        private val artist = label(ui, song.folder.substringAfterLast('/'), 12, colors.muted(), false)
        private val length = label(ui, "", 11, colors.muted(), false)
        var listened: Long? = null
        internal val artwork = ArtBinding(song, cover)
        private val activeRow = DesignHome.cardSurface(ui, colors.control(), 0)
        private val idleRow = DesignHome.cardSurface(ui, Color.TRANSPARENT, 0)
        private val currentColor = colors.accent()
        private val normalColor = colors.ink()
        init {
            view.gravity = Gravity.CENTER_VERTICAL
            view.minimumHeight = ui.px(61)
            view.setPadding(ui.px(6), ui.px(6), ui.px(10), ui.px(6))
            view.background = idleRow
            Transitions.attachPress(view, .982f)
            view.addView(cover, LinearLayout.LayoutParams(ui.px(44), ui.px(44)))
            val words = ui.column()
            words.addView(title)
            words.addView(artist)
            view.addView(words, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f).apply { marginStart = ui.px(12) })
            view.addView(length, LinearLayout.LayoutParams(ShelfUi.WRAP, ShelfUi.WRAP).apply {
                marginStart = ui.px(8)
            })
            view.setTag(R.id.track_key, song.key)
            view.setTag(R.id.track_parts, PlayerMorph.Row(cover, title, artist, length, ui.dp(11f), false))
            view.setOnClickListener { click(song, view) }
        }
        fun refresh(model: MusicPlayback, chosen: Boolean = true) {
            artwork.refresh(model)
            val tags = artwork.tags
            update(title, tags?.title ?: song.displayName)
            update(artist, tags?.artist ?: song.folder.substringAfterLast('/'))
            update(length, (listened ?: tags?.duration)?.takeIf { it > 0 }?.let(::timestamp).orEmpty())
            // Keep the previous music selection for return, without presenting
            // it as playing alongside an active podcast.
            val active = chosen && model.isActive && model.current?.key == song.key
            if (view.isSelected != active) {
                view.isSelected = active
                view.background = if (active) activeRow else idleRow
            }
            val ink = if (active) currentColor else normalColor
            if (title.currentTextColor != ink) title.setTextColor(ink)
        }
    }

    class Mini(private val activity: MainActivity, private val ui: ShelfUi, private val music: MusicPlayback,
               private val podcast: ClmPlayback) {
        val view = ui.row()
        val artworkView = image(ui, 19)
        private val title = label(ui, "", 14, 0xfff8faff.toInt(), true)
        private val source = label(ui, "", 11, 0xffc4d1e6.toInt(), false)
        private val play = ui.action("▶", null)
        private var bitmap: Bitmap? = null
        private var artKey: String? = null
        private var stripMusic: Boolean? = null
        private val glass=FloatingGlass(view,ui,{activity.glassStage()},0xff253653.toInt(),true)
        var fold=0f
            private set
        private var compact=false
        private var animator: android.animation.ValueAnimator?=null
        private val expand=Runnable { morph(false) }
        fun scrolling(){
            if(view.visibility!=View.VISIBLE)return
            view.invalidate()
            view.removeCallbacks(expand)
            morph(true)
            view.postDelayed(expand,155)
        }
        private fun morph(ball:Boolean){
            if(compact==ball)return
            compact=ball
            animator?.cancel()
            animator=android.animation.ValueAnimator.ofFloat(fold,if(ball)1f else 0f).apply{
                duration=if(ball)210L else 420L
                interpolator=if(ball)android.view.animation.DecelerateInterpolator(1.7f)
                    else android.view.animation.DecelerateInterpolator(1.65f)
                addUpdateListener{
                    fold=it.animatedValue as Float
                    val t=fold.coerceIn(0f,1f)
                    val inner=(GlassDock.stripSizePx(ui)-ui.px(38))/2
                    view.setPadding((ui.px(7)*(1-t)+inner*t).toInt(),0,(ui.px(4)*(1-t)+inner*t).toInt(),0)
                    play.layoutParams=play.layoutParams.apply{width=(ui.px(48)*(1-t)).toInt()}
                    play.alpha=(1-2*t).coerceAtLeast(0f)
                    play.isEnabled=t<.6f
                    title.alpha=play.alpha;source.alpha=play.alpha
                    activity.alignPlayingStrip()
                }
                start()
            }
        }
        init {
            view.gravity = Gravity.CENTER_VERTICAL
            view.setPadding(ui.px(7), 0, ui.px(4), 0)
            view.background = glass
            view.elevation = ui.px(3).toFloat()
            val target = ui.row()
            target.gravity = Gravity.CENTER_VERTICAL
            val artworkSlot = FrameLayout(activity)
            artworkSlot.addView(artworkView, FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH))
            target.addView(artworkSlot, LinearLayout.LayoutParams(ui.px(38), ui.px(38)))
            val text = ui.column()
            text.addView(title)
            text.addView(source)
            target.addView(text, LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1f).apply { marginStart = ui.px(10) })
            view.addView(target, LinearLayout.LayoutParams(0, ShelfUi.MATCH, 1f))
            view.setTag(R.id.motion_heading, title)
            view.setTag(R.id.motion_art, artworkView)
            view.setTag(R.id.track_parts, PlayerMorph.Row(artworkView, title, source, play, ui.dp(19f), true))
            target.setContentDescription("展开播放器")
            target.setOnClickListener { activity.showNowPlaying(view) }
            play.setTextColor(0xffc6dcff.toInt())
            play.gravity = Gravity.CENTER
            play.setPadding(0, 0, 0, 0)
            play.background = PaperMenu.press(ui, Color.TRANSPARENT, 24)
            view.addView(play, LinearLayout.LayoutParams(ui.px(48), ShelfUi.MATCH))
            play.setOnClickListener {
                when (activity.playingModule()) {
                    ModuleTabs.MUSIC -> music.toggle()
                    ModuleTabs.PODCAST -> podcast.toggle()
                }
            }
        }
        fun sync() {
            val playing = activity.playingModule()
            val isMusic = playing == ModuleTabs.MUSIC
            val item: LibraryItem? = podcast.displayItem
            val visible = playing >= 0
            view.visibility = if (visible) View.VISIBLE else View.GONE
            if (!visible) return
            if (stripMusic != isMusic) {
                stripMusic = isMusic
                val color = if (isMusic) DesignHome.music(true) else DesignHome.podcast(true)
                glass.color(color.paper(),true)
                play.setTextColor(color.accent())
                source.setTextColor(if (isMusic) 0xffdce6f7.toInt() else 0xffeee8dd.toInt())
            }
            val picture = if (isMusic) music.cover else podcast.displayCover
            val key = if (isMusic) music.current?.folderId
                else item?.folderId ?: "podcast"
            if ((!isMusic || music.coverHandoff(picture) != CoverHandoff.HOLD) && (artKey != key || bitmap !== picture)) {
                bitmap = picture
                artKey = key
                val poster = !isMusic && picture != null && picture.width != picture.height
                artworkView.scaleType = if (poster) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                artworkView.clipToOutline = !poster
                artworkView.background = if (poster) null else ui.rounded(0xff2a4357.toInt(), 19)
                if (isMusic) artwork(artworkView, picture, key) else podcastArtwork(artworkView, picture)
            }
            update(title, if (isMusic) music.title else podcast.displayChapter ?: podcast.displayAlbum.orEmpty())
            update(source, if (isMusic) music.problem ?: ("音乐 · " + music.artist)
                else "播客 · " + (if (podcast.displayChapter == null) item?.folder else podcast.displayAlbum).orEmpty())
            val paused = !(if (isMusic) music.wantsPlayback else podcast.wantsPlayback)
            if (play.tag != paused) {
                play.tag = paused
                play.text = ""
                val glyph = activity.getDrawable(if (paused) R.drawable.play_glyph else R.drawable.pause_glyph)!!.mutate()
                glyph.setTint(0xffe1edff.toInt())
                glyph.setBounds(0, 0, ui.px(25), ui.px(25))
                play.setPadding(ui.px(12), 0, ui.px(11), 0)
                play.setCompoundDrawables(glyph, null, null, null)
            }
            val description = if (paused) "播放" else "暂停"
            if (play.contentDescription != description) play.contentDescription = description
        }
    }

    companion object {
        private fun Sequence<MusicStore.Song>.withCurrent(limit: Int, key: String?): List<MusicStore.Song> {
            val result = take(limit).toMutableList()
            if (key != null && result.size == limit && result.none { it.key == key }) {
                firstOrNull { it.key == key }?.let(result::add)
            }
            return result
        }

        internal val MODE_ICONS = intArrayOf(R.drawable.music_mode_sequence, R.drawable.music_mode_repeat,
            R.drawable.music_mode_local, R.drawable.music_mode_all)
        private val FALLBACK = intArrayOf(R.drawable.mook_music_0, R.drawable.mook_music_1, R.drawable.mook_music_2, R.drawable.mook_music_3)

        @JvmStatic fun colors(ui: ShelfUi): AudiobookPage.Colors = DesignHome.audio(DesignHome.music(ui.dark))
        @JvmStatic fun wall(ui: ShelfUi) = DesignHome.music(ui.dark).wall()

        @JvmStatic fun history(activity: MainActivity, ui: ShelfUi, music: MusicPlayback, target: LinearLayout,
                               songs: List<MusicStore.Song>, times: Map<String, Long>) {
            val colors = DesignHome.audio(DesignHome.history(ui.dark))
            if (songs.isEmpty()) target.addView(ui.text("暂无音乐记录", 15, colors.muted(), false))
            for (song in songs) {
                val row = Row(ui, colors, song) { item, origin -> playSong(activity, music, item, origin) }
                row.listened = times[song.key]
                target.addView(row.view)
                observe(row.view, music, Runnable { row.refresh(music) })
                row.refresh(music)
            }
        }

        private fun playSong(activity: MainActivity, music: MusicPlayback, song: MusicStore.Song, origin: View) {
            if (music.open(song.key)) activity.showNowPlaying(origin) else activity.toast("这首曲目的源文件已移出音乐目录")
        }

        internal fun observe(view: View, music: MusicPlayback, listener: Runnable) {
            val scroll = ViewTreeObserver.OnScrollChangedListener { listener.run() }
            val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> listener.run() }
            fun attach() {
                music.addObserver(listener)
                view.viewTreeObserver.addOnScrollChangedListener(scroll)
                view.addOnLayoutChangeListener(layout)
                listener.run()
            }
            if (view.isAttachedToWindow) attach()
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = attach()
                override fun onViewDetachedFromWindow(v: View) {
                    music.removeObserver(listener)
                    view.viewTreeObserver.removeOnScrollChangedListener(scroll)
                    view.removeOnLayoutChangeListener(layout)
                }
            })
        }

        @JvmStatic fun iconButton(ui: ShelfUi, ink: Int) = ImageButton(ui.context).apply {
            scaleType = ImageView.ScaleType.CENTER
            imageTintList = ColorStateList.valueOf(ink)
            background = PaperMenu.press(ui, Color.TRANSPARENT, 18)
            Transitions.attachPress(this, 0.92f)
            isFocusable = true
        }

        internal fun cardImage(ui: ShelfUi) = image(ui, 0).apply {
            background = ui.cardShape(0xff2a4357.toInt())
        }

        internal fun image(ui: ShelfUi, radius: Int) = ImageView(ui.context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = ui.rounded(0xff2a4357.toInt(), radius)
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        internal fun artwork(view: ImageView, bitmap: Bitmap?, key: String?) {
            if (bitmap != null) view.setImageBitmap(bitmap)
            else view.setImageResource(key?.let(::fallbackArt) ?: 0)
        }

        private fun podcastArtwork(view: ImageView, bitmap: Bitmap?) {
            if (bitmap != null) view.setImageBitmap(bitmap)
            else view.setImageDrawable(InsetDrawable(view.context.getDrawable(R.drawable.nav_podcast), .22f))
        }

        internal fun fallbackArt(key: String) = FALLBACK[(key.hashCode() and Int.MAX_VALUE) % FALLBACK.size]

        internal fun label(ui: ShelfUi, text: String, sp: Int, color: Int, bold: Boolean) = ui.text(text, sp, color, bold).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        internal fun button(ui: ShelfUi, colors: AudiobookPage.Colors, text: String, onClick: (() -> Unit)?): TextView =
            AudiobookPage.button(ui, colors, text) { onClick?.invoke() }

        internal fun update(view: TextView, value: String) { if (view.text != value) view.text = value }

        internal fun timestamp(millis: Long): String {
            val seconds = millis.coerceAtLeast(0) / 1000
            return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
        }
    }
}
