package local.bookdoctorc

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.example.clmplayer.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Executors

/** Owns one CLM stream and the last position while the app moves between tabs. */
@androidx.annotation.OptIn(UnstableApi::class)
class ClmPlayback private constructor(context: Context) {
    data class LastListened(val item: LibraryItem, val title: String, val index: Int)

    private data class HeardAlbum(val id: String, val title: String, val item: LibraryItem)

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("clm_player", Context.MODE_PRIVATE)
    private val library = Library.get(app)
    private val controller = ClmPlayerController(app)
    private val main = Handler(Looper.getMainLooper())
    private val archiveIo = Executors.newSingleThreadExecutor()
    private val commentIo = Executors.newSingleThreadExecutor()
    @Volatile private var requestId=0L
    internal var comments: List<DanmakuLine> = emptyList()
        private set
    var commentStatus="当前章节没有内嵌弹幕"
        private set
    internal fun commentClock() = if(controller.isActive() && duration>0) controller.currentPosition() else position
    private fun loadComments(book: ClmArchive, track: ClmTrack) {
        val ticket=++requestId
        comments=emptyList()
        val meta=track.comments
        commentStatus=if(meta==null) "当前章节没有内嵌弹幕" else "正在读取弹幕…"
        if(meta==null)return
        commentIo.execute {
            if(ticket!=requestId)return@execute
            var sampled = false
            val result=runCatching {
                book.commentStream(track).use { xml ->
                    DanmakuLine.decode(meta, xml, cancelled = { ticket != requestId }, onSample = { sampled = true })
                }
            }
            main.post {
                if(ticket!=requestId || archive !== book)return@post
                comments=result.getOrDefault(emptyList())
                commentStatus=if(result.isFailure) "弹幕数据异常，视频仍可播放" else if(sampled) "当前章节 · 弹幕过密，抽样显示" else "当前章节 · "+comments.size+" 条弹幕"
                notifyChanged()
            }
        }
    }
    private val scanIo = Executors.newSingleThreadExecutor()
    private var archive: ClmArchive? = null
    private var current: LibraryItem? = null
    private var archiveRequest: CancellationSignal? = null
    private var scanRequest: CancellationSignal? = null
    private var scanningTree: Uri? = null
    private var foreground = false
    private var opening = false
    private var preparing = false
    private var hasResume = false
    private var clockStart = 0L
    private var clockWall = 0L
    private val tick = Runnable { updatePlayback() }
    private val nextScan = Runnable { refresh() }
    private val listeners = LinkedHashSet<Runnable>()
    private var heard = restoreRecents()
    private var historical = emptyList<HeardAlbum>()
    private var scanned = emptyMap<String, LibraryItem>()
    private var following = emptyMap<String, LibraryItem>()

    val catalog = AudiobookCatalog(app)
    var recentEntries: List<LibraryItem> = emptyList()
        private set
    var observer: Runnable? = null
    var entries: List<LibraryItem> = emptyList()
        private set
    var scanning = false
        private set
    var libraryReady = false
        private set
    private var resumeKey = prefs.getString("last_clm_uri", null)?.let { LibraryScanner.sourceId(Uri.parse(it)) }
    val restoringPodcast get() = !libraryReady && resumeKey != null
    var scanError: String? = null
        private set
    var error: String? = null
        private set
    var openingTitle: String? = null
        private set
    private var openingItem: LibraryItem? = null
    private var openingChapter: String? = null
    private var openingCover: Bitmap? = null
    val displayAlbum: String? get() = openingTitle ?: albumTitle
    val displayChapter: String? get() = PlaybackPresentation.chapter(opening, openingChapter, trackNames, selected)
    val displayCover: Bitmap? get() = if (opening) openingCover else cover
    val displayItem: LibraryItem? get() = openingItem ?: current
    var cover: Bitmap? = null
        private set
    internal var notificationArtwork: Bitmap? = null
        private set
    var trackNames: List<String> = emptyList()
        private set
    var selected = 0
        private set
    var duration = 0L
        private set
    var position = 0L
        private set
    var playing = false
        private set
    var speed = prefs.getFloat("global_speed", 1f).coerceIn(.5f, 2f)
        private set
    var intro = prefs.getInt("global_intro_seconds", 0).coerceIn(0, 86400)
        private set
    var outro = prefs.getInt("global_outro_seconds", 0).coerceIn(0, 86400)
        private set

    val albumId: String? get() = archive?.id
    val albumTitle: String? get() = archive?.title
    val busy: Boolean get() = opening || preparing
    val wantsPlayback: Boolean get() = controller.wantsPlayback()
    val canSeek: Boolean get() = !busy && error == null && duration > 0 &&
        (if (controller.isActive()) controller.canSeek() else hasResume)
    val canSkipNext: Boolean get() = selected + 1 < trackNames.size || nextAlbum() != null
    val tree: Uri? get() = prefs.getString("library_tree", null)?.let(Uri::parse)

    init {
        controller.onPrepared = { length, start ->
            duration = length
            position = start
            hasResume = true
            save()
            notifyChanged()
        }
        controller.onPlayState = { value ->
            if (playing != value) {
                if (playing) {
                    checkpoint()
                    if (controller.isActive() && duration > 0) position = controller.currentPosition()
                    save()
                    main.removeCallbacks(tick)
                }
                playing = value
                if (playing) {
                    clockStart = SystemClock.elapsedRealtime()
                    clockWall = System.currentTimeMillis()
                    recordHeard()
                    main.postDelayed(tick, 220)
                }
                notifyChanged()
            }
        }
        controller.onFrame = ::notifyChanged
        controller.onVideoChanged = {
            val book = archive
            val item = current
            if (book != null && item != null && !opening)
                catalog.sizes.remember(item, book, selected, controller.videoRatio)
            notifyChanged()
        }
        controller.onPlaybackIntentChanged = ::notifyChanged
        controller.onLoading = { loading -> preparing = loading; notifyChanged() }
        controller.onCompleted = ::completeTrack
        controller.onError = { message -> error = message; notifyChanged() }
        // A persisted URI and a decodable cached poster do not establish that a file is still live.
        refresh()
    }

    // A restored, paused book has no live decoder. Zero is a confirmed audio track,
    // unlike a missing size, which must retain its poster until a format is known.
    val audioOnly: Boolean get() = if (controller.isActive()) controller.audioOnly
        else !opening && archive?.let { catalog.sizes.cached(it, selected) } == 0f
    private var openingRatio = 0f
    val videoRatio: Float get() {
        if (opening) return openingRatio
        if (controller.isActive()) return controller.videoRatio
        return archive?.let { catalog.sizes.cached(it, selected).coerceAtLeast(0f) } ?: 0f
    }
    val videoFrameReady: Boolean get() = controller.frameReady
    fun attachVideo(view: android.view.TextureView) = controller.attach(view)
    fun detachVideo(view: android.view.TextureView) = controller.detach(view)

    fun setForeground(value: Boolean) {
        foreground = value
        if (value) {
            refresh()
            if (wantsPlayback) AudioMediaService.ensureRunning(app)
        } else {
            main.removeCallbacks(nextScan)
            saveCurrent()
        }
    }

    fun setTree(uri: Uri) {
        prefs.edit().putString("library_tree", uri.toString()).apply()
        refresh()
    }

    private fun compactOldBookmarks() {
        val empty = prefs.all.mapNotNull { (name, value) ->
            if (value is String && name.startsWith("resume:") &&
                ClmBookmark.obsoleteChapter(name.removePrefix("resume:"), value)) name else null
        }
        val db = library.writableDatabase
        // Retire older imported fallbacks before removing their local fresh overrides.
        db.beginTransaction()
        try {
            db.delete("migration_clm_resume", "album LIKE '%:%' AND progress LIKE '%|fresh'", null)
            for (name in empty) db.delete("migration_clm_resume", "album=?", arrayOf(name.removePrefix("resume:")))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        val edit = prefs.edit()
        empty.forEach { edit.remove(it) }
        edit.putBoolean("compact_chapters_v1", true).apply()
    }

    fun refresh() {
        val uri = tree
        if (scanRequest != null && scanningTree == uri) return
        scanRequest?.cancel()
        val cancellation = CancellationSignal()
        scanRequest = cancellation
        scanningTree = uri
        main.removeCallbacks(nextScan)
        scanning = true
        scanError = null
        val cold = !libraryReady
        val last = resumeKey
        val recent = heard
        notifyChanged()
        scanIo.execute {
            val past = if (cold && recent.size < RECENT_LIMIT) historicalRecents() else null
            val result = runCatching {
                if (cold && !prefs.getBoolean("compact_chapters_v1", false)) compactOldBookmarks()
                val imported = ModuleTransfer.availablePodcasts(app, library.readableDatabase, cancellation)
                (imported + if (uri == null) emptyList() else LibraryScanner.scan(app, uri, cancellation))
                    .distinctBy { LibraryStorage.identity(app, it.uri) }
            }
            if (cold) result.getOrNull()?.let { sources ->
                val available = sources.associateBy(::sourceId)
                val featured = available[last] ?: (recent + past.orEmpty()).firstNotNullOfOrNull { available[sourceId(it.item)] }
                runCatching { catalog.warmShelf(sources, featured, cancellation) }
            }
            if (cancellation.isCanceled) return@execute
            main.post {
                if (scanRequest !== cancellation) return@post
                scanRequest = null
                scanningTree = null
                scanning = false
                libraryReady = true
                if (past != null) historical = past
                result.fold(
                    onSuccess = { sources ->
                        if (cold || entries != sources) {
                            entries = sources
                            scanned = sources.associateBy { sourceId(it) }
                            following = buildMap {
                                for (index in 0 until sources.lastIndex) {
                                    val album = sources[index]
                                    val next = sources[index + 1]
                                    if (album.folderId == next.folderId) put(sourceId(album), next)
                                }
                            }
                            rebuildRecents()
                            discardMissing()
                            val book = archive
                            val item = current
                            if (book != null && item != null) {
                                val refreshed = scanned[sourceId(item)] ?: item
                                if (sameRevision(refreshed, item)) catalog.remember(refreshed, book.title, book.cover)
                            }
                        }
                        if (displayItem == null) scanned[resumeKey]?.let {
                            resumeKey = null
                            open(it, auto = false)
                        }
                    },
                    onFailure = { scanError = it.localizedMessage ?: "无法扫描目录" }
                )
                notifyChanged()
                if (foreground) main.postDelayed(nextScan, 30_000)
            }
        }
    }

    fun open(item: LibraryItem) {
        val source = scanned[sourceId(item)] ?: return
        resumeKey = null
        val loaded = current
        val sameArchive = loaded != null && sourceId(source) == sourceId(loaded) && sameRevision(source, loaded)
        if (!opening && sameArchive) {
            MusicPlayback.claimPodcast(app)
            if (!wantsPlayback && !busy) toggle()
        } else open(source, auto = true)
    }

    private fun discardMissing() {
        val pending = openingItem
        if (pending != null && sourceId(pending) !in scanned) {
            archiveRequest?.cancel()
            archiveRequest = null
            clearOpening()
        }
        val item = current ?: return
        if (sourceId(item) in scanned) return
        saveCurrent()
        controller.stop()
        archive?.close()
        archive = null
        current = null
        requestId++
        comments = emptyList()
        cover = null
        notificationArtwork = null
        trackNames = emptyList()
        error = null
        duration = 0L
        position = 0L
        selected = 0
        hasResume = false
        // A restore may reconnect the record, but never autoplay it.
        if (pending == null) resumeKey = sourceId(item)
    }

    private fun open(item: LibraryItem, auto: Boolean, fresh: Boolean = false) {
        archiveRequest?.cancel()
        val cancellation = CancellationSignal()
        archiveRequest = cancellation
        saveCurrent()
        val preview = catalog.preview(item)
        val known = heard.firstOrNull { sourceId(it.item) == sourceId(item) && sameRevision(it.item, item) }
        openingItem = item
        openingTitle = known?.title?.takeIf(String::isNotBlank) ?: preview.title
        openingChapter = if (fresh) null else known?.let {
            val resume = prefs.getString("resume:" + it.id, null)?.substringBefore('|')?.toIntOrNull()
            if (resume != null && resume == prefs.getInt("heard_track:" + it.id, -1))
                prefs.getString("heard_chapter:" + it.id, null) else null
        }
        openingCover = preview.cover ?: catalog.smallPreview(item).cover
        opening = true
        openingRatio = catalog.sizes.preview(item)
        controller.stop()
        if (auto) {
            MusicPlayback.claimPodcast(app)
            AudioMediaService.ensureRunning(app)
        }
        error = null
        notifyChanged()
        archiveIo.execute {
            val loaded = runCatching {
                val book = ClmArchiveReader.read(app, item.uri, cancellation)
                try {
                    val previous = bookmark(book.id)?.takeIf { it.index in book.tracks.indices }
                    val index = if (fresh) 0 else previous?.index ?: 0
                    val hint = catalog.sizes.probe(book, index)
                    cancellation.throwIfCanceled()
                    main.post {
                        if (archiveRequest === cancellation && hint > 0) {
                            openingRatio = hint
                            notifyChanged()
                        }
                    }
                    Loaded(book, CoverDecoder.decode(book.cover, 1200)?.apply { prepareToDraw() },
                        CoverDecoder.decode(book.cover, AudiobookCatalog.NOTIFICATION_SIDE)?.apply { prepareToDraw() },
                        book.tracks.map { chapterTitle(it.name) })
                } catch (error: Exception) {
                    book.close()
                    throw error
                }
            }
            main.post {
                if (archiveRequest !== cancellation) {
                    loaded.getOrNull()?.let { (book, image, small) ->
                        book.close()
                        image?.recycle()
                        small?.recycle()
                    }
                    return@post
                }
                archiveRequest = null
                clearOpening()
                loaded.fold(onSuccess = { (book, image, small, names) ->
                    archive?.close()
                    archive = book
                    cover = image
                    notificationArtwork = small
                    current = item
                    val revision = scanned[sourceId(item)]?.takeIf { sameRevision(it, item) } ?: item
                    catalog.remember(revision, book.title, book.cover)
                    trackNames = names
                    val previous = bookmark(book.id)?.takeIf { it.index in book.tracks.indices }
                    selected = previous?.index ?: 0
                    position = previous?.offset ?: 0L
                    hasResume = previous?.offset != null
                    duration = PlaybackPresentation.restoredLength(
                        hasResume, selected, prefs.getInt("heard_track:" + book.id, -1),
                        prefs.getLong("heard_duration:" + book.id, 0L), position
                    )
                    if (auto) playTrack(if (fresh) 0 else selected) else loadComments(book, book.tracks[selected])
                }, onFailure = { error = it.localizedMessage ?: "无法打开 CLM" })
                notifyChanged()
            }
        }
    }

    private data class Loaded(val book: ClmArchive, val cover: Bitmap?, val small: Bitmap?, val titles: List<String>)

    private fun clearOpening() {
        opening = false
        openingItem = null
        openingTitle = null
        openingChapter = null
        openingCover = null
    }

    fun toggle() {
        if (opening) return
        if (wantsPlayback) pause() else resume()
    }

    internal fun pause() {
        if (opening) {
            archiveRequest?.cancel()
            archiveRequest = null
            clearOpening()
        }
        saveCurrent()
        controller.pause()
        notifyChanged()
    }

    internal fun resume() {
        if (opening || archive == null || wantsPlayback) return
        MusicPlayback.claimPodcast(app)
        AudioMediaService.ensureRunning(app)
        if (controller.isActive()) {
            if (controller.isEnded() || window().reachesOutro(position)) completeTrack()
            else {
                controller.resume()
                notifyChanged()
            }
        } else {
            playTrack(selected)
        }
    }

    private fun bookmark(key: String): ClmBookmark? = ClmBookmark.parse(
        prefs.getString("resume:$key", null) ?: ModuleTransfer.resume(library.readableDatabase, key)
    )

    fun selectTrack(index: Int) = playTrack(index)

    private fun playTrack(index: Int) {
        val book = archive ?: return
        if (opening || index !in book.tracks.indices) return
        MusicPlayback.claimPodcast(app)
        AudioMediaService.ensureRunning(app)
        saveCurrent()
        controller.pause()
        // saveCurrent also promotes the last pre-upgrade album bookmark before we leave it.
        val offset = if (index == selected) position.takeIf { hasResume }
            else bookmark(ClmBookmark.key(book.id, index))?.takeIf { it.index == index }?.offset
        selected = index
        loadComments(book, book.tracks[index])
        position = offset ?: 0
        hasResume = offset != null
        duration = 0
        error = null
        save()
        controller.play(book, book.tracks[index], offset, speed, intro * 1000L, outro * 1000L, catalog.sizes.cached(book, index))
        val neighbor = index + 1
        if (neighbor in book.tracks.indices && catalog.sizes.cached(book, neighbor) < 0)
            archiveIo.execute { catalog.sizes.probe(book, neighbor) }
        notifyChanged()
    }

    fun previous() {
        if (selected > 0) selectTrack(selected - 1)
    }

    private fun completeTrack() {
        // Only actual completion (including the configured outro) retires this bookmark.
        controller.pause()
        // An imported progress row must not reappear once the preference is gone.
        albumId?.let { id ->
            library.writableDatabase.delete("migration_clm_resume", "album IN (?,?)",
                arrayOf(id, ClmBookmark.key(id, selected)))
        }
        duration = 0L
        position = 0L
        hasResume = false
        save(completed = true)
        if (canSkipNext) next() else {
            controller.stop()
            notifyChanged()
        }
    }

    fun next() {
        val book = archive ?: return
        if (opening) return
        val next = nextTrackIndex(selected, book.tracks.size)
        if (next != null) {
            selectTrack(next)
            return
        }
        nextAlbum()?.let { open(it, auto = true, fresh = true) }
    }

    private fun nextAlbum(): LibraryItem? = current?.let { following[sourceId(it)] }

    fun seekTo(value: Long) {
        if (!canSeek) return
        position = value.coerceIn(0, duration)
        hasResume = true
        controller.seekTo(position)
        save()
        if (wantsPlayback && window().reachesOutro(position)) controller.completeForOutro()
        notifyChanged()
    }

    fun updateSettings(newSpeed: Float, headSeconds: Int, tailSeconds: Int) {
        speed = newSpeed.coerceIn(.5f, 2f)
        intro = headSeconds.coerceIn(0, 86400)
        outro = tailSeconds.coerceIn(0, 86400)
        prefs.edit().putFloat("global_speed", speed).putInt("global_intro_seconds", intro)
            .putInt("global_outro_seconds", outro).apply()
        controller.setSpeed(speed)
        notifyChanged()
    }

    private fun window() = PlaybackWindow.create(duration, intro * 1000L, outro * 1000L)

    private fun updatePlayback() {
        if (!playing) return
        position = controller.currentPosition()
        if (SystemClock.elapsedRealtime() - clockStart >= 5000) {
            checkpoint()
            save()
        }
        if (window().reachesOutro(position)) controller.completeForOutro()
        else {
            notifyChanged()
            main.postDelayed(tick, 220)
        }
    }

    private fun checkpoint() {
        val book = archive ?: return
        val uri = current?.uri ?: return
        val now = SystemClock.elapsedRealtime()
        var start = clockWall
        val end = start + (now - clockStart).coerceAtLeast(0)
        val zone = ZoneId.systemDefault()
        while (start < end) {
            val date = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
            val stop = minOf(end, date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
            library.addListeningTime(book.id, uri.toString(), book.title, date.toString(), stop - start)
            start = stop
        }
        clockStart = now
        clockWall = System.currentTimeMillis()
    }

    fun saveCurrent() {
        if (playing) checkpoint()
        if (controller.isActive() && duration > 0) position = controller.currentPosition()
        save()
    }

    private fun save(completed: Boolean = false) {
        val id = albumId ?: return
        val mark = ClmBookmark(selected, position.takeIf { hasResume })
        val update = prefs.edit()
        mark.write(id) { key, value -> update.putString("resume:$key", value) }
        if (hasResume && duration > 0 && prefs.getInt("heard_track:" + id, -1) == selected) {
            update.putLong("heard_duration:" + id, duration)
        }
        // Finish the removal before advancing or stopping the last stream. An immediate
        // process exit otherwise leaves the previous on-disk position available on restart.
        if (completed) update.commit() else update.apply()
    }

    fun restored() {
        heard = restoreRecents()
        rebuildRecents()
        refresh()
    }

    fun currentItem(): LibraryItem? = current

    fun lastListened(): LastListened? {
        val item = recentEntries.firstOrNull() ?: return null
        val key = sourceId(item)
        val record = heard.firstOrNull { sourceId(it.item) == key }
            ?: historical.firstOrNull { sourceId(it.item) == key } ?: return null
        val legacyTrack = prefs.getString("resume:" + record.id, null)
            ?.substringBefore('|')?.toIntOrNull() ?: 0
        val index = prefs.getInt("heard_track:" + record.id, legacyTrack).coerceAtLeast(0)
        return LastListened(item, record.title.ifBlank { catalog.smallPreview(item).title }, index)
    }

    fun listenedPercent(item: LibraryItem): Int? {
        val loaded = current
        if (loaded != null && sourceId(loaded) == sourceId(item) && duration > 0 && hasResume) {
            return (position * 100.0 / duration).toInt().coerceIn(0, 100)
        }
        val id = (heard.firstOrNull { sourceId(it.item) == sourceId(item) }
            ?: historical.firstOrNull { sourceId(it.item) == sourceId(item) })?.id ?: return 0
        val length = prefs.getLong("heard_duration:" + id, 0L)
        val millis = prefs.getString("resume:" + id, null)?.split('|')?.getOrNull(1)?.toLongOrNull()
        return if (length > 0 && millis != null) (millis * 100.0 / length).toInt().coerceIn(0, 100) else null
    }

    fun addObserver(listener: Runnable) { listeners.add(listener) }
    fun removeObserver(listener: Runnable) { listeners.remove(listener) }

    private fun notifyChanged() {
        observer?.run()
        listeners.toList().forEach { it.run() }
    }

    private fun recordHeard() {
        val book = archive ?: return
        val current = current ?: return
        val item = scanned[sourceId(current)] ?: current
        prefs.edit().putString("last_clm_uri", item.uri.toString())
            .putString("last_clm_name", item.name)
            .putString("last_clm_folder", item.folder)
            .putString("heard_chapter:" + book.id, trackNames.getOrNull(selected)?.take(512))
            .putInt("heard_track:" + book.id, selected)
            .putLong("heard_duration:" + book.id, duration).apply()
        MusicPlayback.get(app).podcastStarted()
        val record = HeardAlbum(book.id, book.title.take(512), item)
        if (record == heard.firstOrNull()) return
        heard = (listOf(record) + heard.filterNot {
            it.id == book.id || sourceId(it.item) == sourceId(item)
        }).take(RECENT_LIMIT)
        val rows = JSONArray()
        for (album in heard) rows.put(JSONObject()
            .put("id", album.id).put("title", album.title)
            .put("uri", album.item.uri.toString()).put("name", album.item.name)
            .put("folder", album.item.folder).put("bytes", album.item.bytes)
            .put("modified", album.item.modified).put("folderId", album.item.folderId))
        prefs.edit().putString("recent_albums", rows.toString()).apply()
        rebuildRecents()
    }

    private fun restoreRecents(): List<HeardAlbum> {
        val json = runCatching { JSONArray(prefs.getString("recent_albums", "[]") ?: "[]") }.getOrNull()
            ?: return emptyList()
        return (0 until minOf(json.length(), RECENT_LIMIT)).mapNotNull { index ->
            val album = json.optJSONObject(index) ?: return@mapNotNull null
            val uri = Uri.parse(album.optString("uri"))
            val id = album.optString("id")
            if (uri.scheme != "content" || id.isBlank()) return@mapNotNull null
            val folder = album.optString("folder", "打开的文件")
            HeardAlbum(id, album.optString("title"), LibraryItem(
                uri, album.optString("name", "CLM"), folder, album.optLong("bytes"),
                album.optLong("modified"), album.optString("folderId", folder)))
        }
    }

    private fun historicalRecents() = runCatching {
        library.listeningDurations(null).mapNotNull { row ->
            val uri = Uri.parse(row.uri())
            if (uri.scheme != "content" || row.millis() <= 0) null
            else HeardAlbum(row.id(), row.title(), LibraryItem(uri, row.title(), "打开的文件", 0))
        }
    }.getOrDefault(emptyList())

    private fun rebuildRecents() {
        val ids = HashSet<String>()
        val sources = HashSet<String>()
        val recent = ArrayList<LibraryItem>(RECENT_LIMIT)
        for (album in heard + historical) {
            val key = sourceId(album.item)
            if (album.id in ids || key in sources) continue
            val item = scanned[key] ?: continue
            ids.add(album.id)
            sources.add(key)
            if (sameRevision(item, album.item)) catalog.seedTitle(item, album.title)
            recent.add(item)
            if (recent.size == RECENT_LIMIT) break
        }
        if (recentEntries != recent) recentEntries = recent
    }

    fun historyItem(uriText: String): LibraryItem? = scanned[LibraryScanner.sourceId(Uri.parse(uriText))]

    private fun sameRevision(first: LibraryItem, second: LibraryItem): Boolean =
        (first.bytes == 0L || second.bytes == 0L || first.bytes == second.bytes) &&
            (first.modified == 0L || second.modified == 0L || first.modified == second.modified)

    private fun sourceId(item: LibraryItem): String = LibraryScanner.sourceId(item.uri)

    companion object {
        private const val RECENT_LIMIT = 12
        private var shared: ClmPlayback? = null

        @JvmStatic fun get(context: Context): ClmPlayback =
            shared ?: ClmPlayback(context.applicationContext).also { shared = it }
    }
}
