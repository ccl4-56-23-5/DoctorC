package local.bookdoctorc

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.datasource.DefaultDataSource
import com.example.clmplayer.StorageVisibility
import java.io.File
import java.util.concurrent.Executors
import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random

/** Only the live decoder has a position. Imported records never seed a new session. */
internal fun musicPosition(live: Long?): Long = live?.coerceAtLeast(0L) ?: 0L

// Only a user opening the live track may bypass selection. Queue navigation,
// repeat and explicit recovery must still be able to start the same URI again.
internal fun reuseMusicSession(key: String, active: Boolean, selected: String?, media: String?, state: Int) =
    active && key == selected && key == media &&
        (state == Player.STATE_READY || state == Player.STATE_BUFFERING)

// Media3's float pipeline bypasses Sonic. Keep the software time stretcher for all non-unit speeds.
internal fun floatMusic(speed: Float, failed: Boolean) = speed == 1f && !failed

internal fun retryMusicOutput(floating: Boolean, code: Int) = floating && when (code) {
    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED -> true
    else -> false
}

internal fun previousTrack(keys: Sequence<String>, current: String?, exists: (String) -> Boolean) =
    keys.firstOrNull { it != current && exists(it) }

@androidx.annotation.OptIn(UnstableApi::class)
internal class MusicPlayback private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("music", Context.MODE_PRIVATE)
    val rates = MusicRates(app)
    val speed: Float get() = rates.effective(current?.key)
    fun setRate(key: String, rate: Float?, single: Boolean) {
        if (current?.key != key) return
        if (rate == null) rates.follow(key) else rates.choose(key, rate, single)
        val player = engine
        val song = current
        if (player != null && song != null && isSelectedMedia(player) &&
            player.playbackState in listOf(Player.STATE_READY, Player.STATE_BUFFERING)) {
            if (floatMusic(speed, failedFloat) != floating) {
                reopen(song, player.currentPosition, player.playWhenReady)
            } else player.setPlaybackSpeed(speed)
        }
        changed()
    }

    private val browseSeed = if (prefs.contains("browse_seed")) prefs.getLong("browse_seed", 0L)
        else Random.nextLong().also { prefs.edit().putLong("browse_seed", it).apply() }
    private val db = Library.get(app)
    private val main = Handler(Looper.getMainLooper())
    private val scanWork = Executors.newSingleThreadExecutor()
    private val statsWork = Executors.newSingleThreadExecutor()
    private val metadataWork = Executors.newFixedThreadPool(2)
    private val playlistWork = Executors.newSingleThreadExecutor()
    private val metadataDisk = MusicMetadataStore.get(app)
    private val queue = MusicQueue()
    private val observers = LinkedHashSet<Runnable>()
    private val pending = HashSet<MusicStore.Revision>()
    private val pendingPreviews = HashSet<MusicStore.Revision>()
    private val pendingArtwork = HashSet<MusicStore.Revision>()
    private val artworkUnavailable = LruCache<MusicStore.Revision, Boolean>(256)
    private val previews = object : LruCache<MusicStore.Revision, MusicMetadata.Preview>(24 * 1024 * 1024) {
        override fun sizeOf(key: MusicStore.Revision, value: MusicMetadata.Preview): Int =
            512 + (value.thumbnail?.allocationByteCount ?: 0) + 2 * (value.title.length + value.artist.length)
    }
    private val artwork = object : LruCache<MusicStore.Revision, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: MusicStore.Revision, value: Bitmap): Int = value.allocationByteCount
    }
    private val info = object : LruCache<MusicStore.Revision, MusicMetadata.Info>(12 * 1024 * 1024) {
        override fun sizeOf(key: MusicStore.Revision, value: MusicMetadata.Info): Int =
            1024 + (value.art?.allocationByteCount ?: 0) + (value.thumbnail?.takeIf { it !== value.art }?.allocationByteCount ?: 0) + value.lyrics.sumOf { 48 + it.text.length * 2 }
    }
    private var selectedKey: MusicStore.Revision? = null
    private var selectedInfo: MusicMetadata.Info? = null
    private var listeningSince = 0L
    private var listeningWall = 0L
    private var listeningSong: String? = null
    var listeningRevision = 0
        private set
    private var notificationCover: Bitmap? = null
    private var notificationSource: Bitmap? = null
    private val stats = HashMap<String, MusicStore.Song>()
    private val previous = ArrayDeque<String>()
    private var scan: CancellationSignal? = null
    private var source = prefs.getString("tree", null)?.let(Uri::parse)
    private var counted = false
    private var statsAt = 0L
    private var restoredInitial = false
    private var restoreIndexedSongs = true
    private val tick = Runnable { pulse() }
    private var engine: ExoPlayer? = null
    private var floating = false
    private var failedFloat = false
    private var catalog = MusicCatalog(emptyList(), false, false, browseSeed)
    private var earlyOrder: List<MusicStore.Song>? = null
    val preparingLibrary get() = earlyOrder != null
    val tracks get() = catalog.songs
    val initialSongs get() = earlyOrder ?: catalog.first
    val playlists get() = catalog.albums
    val libraryReady get() = restoredInitial
    var recommendations = emptyList<MusicStore.Song>()
        private set
    fun available(key: String) = key in catalog.byUri
    val currentPlaylist get() = if (preparingLibrary) null else currentInLibrary()?.let { catalog.byFolder[it.folderId] }
    var recentSong: MusicStore.Song? = null
        private set
    val recentPlaylist get() = recentSong?.let { catalog.byFolder[it.folderId] }
    val currentIndex get() = if (preparingLibrary) -1 else catalog.queue.positions[current?.key]?.second ?: -1
    var history: List<MusicStore.Song> = emptyList()
        private set
    var current: MusicStore.Song? = null
        private set
    var scanning = false
        private set
    var problem: String? = null
        private set
    var libraryProblem: String? = null
        private set
    var revision = 0
        private set
    var byAdded = prefs.getBoolean("sort_added", false)
        private set
    var descending = prefs.getBoolean("descending", false)
        private set
    var mode = runCatching { MusicQueue.Mode.valueOf(prefs.getString("mode", "SEQUENCE")!!) }.getOrDefault(MusicQueue.Mode.SEQUENCE)
        private set

    val tree: Uri? get() = source
    // UI ownership changes immediately. Persist ownership only once audio starts,
    // so a failed open, a background scan or restoring both libraries cannot steal it.
    var isActive = prefs.getBoolean("active", false)
        private set
    val restoringSong get() = isActive && current == null && !restoredInitial && prefs.contains("last")
    val playing: Boolean get() = engine?.isPlaying == true
    val wantsPlayback: Boolean get() = engine?.let { it.playWhenReady && it.playbackState != Player.STATE_ENDED && it.playbackState != Player.STATE_IDLE } == true
    val busy: Boolean get() = engine?.playbackState == Player.STATE_BUFFERING
    val duration: Long get() = engine?.duration?.takeIf { it > 0 } ?: current?.let { cachedPreview(it)?.duration } ?: 0
    val position: Long get() = musicPosition(engine?.currentPosition)
    val cover: Bitmap? get() = current?.let { cachedArtwork(it) ?: cachedPreview(it)?.thumbnail }
    // Resolve from the live revision, never from the song that completed a background read.
    fun coverHandoff(image: Bitmap?): CoverHandoff {
        val song = current ?: return CoverHandoff.CLEAR
        val key = song.revision
        return CoverHandoff.resolve(true, image != null, cached(song) != null,
            key in pending || key in pendingPreviews)
    }
    val notificationArtwork: Bitmap? get() {
        val source = cover
        if (source !== notificationSource) {
            notificationSource = source
            notificationCover = source?.let {
                val scale = 256f / maxOf(it.width, it.height)
                if (scale >= 1) it else Bitmap.createScaledBitmap(it, (it.width * scale).toInt().coerceAtLeast(1),
                    (it.height * scale).toInt().coerceAtLeast(1), true)
            }
        }
        return notificationCover
    }
    val title: String get() = current?.let { cachedPreview(it)?.title ?: it.displayName }.orEmpty()
    val artist: String get() = current?.let { cachedPreview(it)?.artist ?: it.folder.substringAfterLast('/') }.orEmpty()
    val album: String get() = current?.folder?.substringAfterLast('/').orEmpty()
    val canSkipNext: Boolean get() = chooseNext(false) != null
    private fun previousKey() = previousTrack(previous.asReversed().asSequence(), current?.key) { find(it) != null }
    val canSkipPrevious: Boolean get() = currentIndex > 0 || previousKey() != null

    fun addObserver(observer: Runnable) { observers.add(observer) }
    fun removeObserver(observer: Runnable) { observers.remove(observer) }
    private fun changed() { observers.toList().forEach(Runnable::run) }

    fun setTree(uri: Uri) {
        if (source != uri) {
            restoreIndexedSongs = false
        }
        source = uri
        prefs.edit().putString("tree", uri.toString()).apply()
        refresh(true)
    }

    private var moving = false

    fun beginMove(): Boolean {
        if (moving) return false
        moving = true
        scan?.cancel()
        scan = null
        pause()
        current = null
        engine?.release()
        engine = null
        return true
    }

    fun finishMove() {
        moving = false
        previous.clear()
        stats.clear()
        earlyOrder = null
        restoredInitial = false
        restoreIndexedSongs = true
        refresh(true)
    }

    fun refresh(force: Boolean = false) {
        if (moving) return
        if (scan != null && !force) return
        scan?.cancel()
        val signal = CancellationSignal()
        val directory = source
        scan = signal
        scanning = true
        libraryProblem = null
        val warmFirstPage = !restoredInitial
        val keepIndexOnError = restoreIndexedSongs
        val added = byAdded
        val reverse = descending
        val last = prefs.getString("last", null)
        changed()
        scanWork.execute {
            val database = db.writableDatabase
            // A provider can spend seconds enumerating large folders. Check just the
            // previous first screen before starting the recursive scan. Never expose
            // the unverified index to a view, queue, search, or playback control.
            if (warmFirstPage && keepIndexOnError && directory?.authority == "com.android.externalstorage.documents") {
                runCatching {
                    val candidates = MusicStore.startupCandidates(database, last)
                    fun verified(song: MusicStore.Song): Boolean {
                        signal.throwIfCanceled()
                        return StorageVisibility.matchesLocal(app.contentResolver, directory, song.uri,
                            song.bytes, song.modified, signal)
                    }
                    // The last track affects both the recent playlist and recommendation weights.
                    // Check it before ranking, including after restore from the system trash.
                    val cached = if (last == null) candidates else candidates.filter { it.key != last || verified(it) }
                    if (cached.isEmpty()) return@runCatching
                    val index = MusicCatalog(cached, added, reverse, browseSeed)
                    val heard = cached.filter { it.lastPlayed > 0 }.sortedByDescending { it.lastPlayed }
                    val suggested = index.recommendations(heard, last).take(5)
                    val checked = coverOrder(index, heard, last, suggested).filter { it.key == last || verified(it) }
                    if (checked.isEmpty()) return@runCatching
                    val ready = MusicCatalog(checked, added, reverse, browseSeed)
                    val first = index.first.filter { it.key in ready.byUri }
                    val picks = suggested.filter { it.key in ready.byUri }
                    val images = readCovers(checked, signal)
                    val data = ready.byUri[last]?.let { metadataDisk.read(it) }
                    main.post {
                        if (scan !== signal || restoredInitial || added != byAdded || reverse != descending) return@post
                        bindCovers(images, ready.byUri[last], data)
                        publishSongs(ready, heard, picks, first)
                    }
                }
                if (signal.isCanceled) return@execute
            }
            val result = runCatching { MusicStore.scan(app, database, directory, signal) }
            if (signal.isCanceled) return@execute
            val songs = result.getOrElse { if (keepIndexOnError) MusicStore.songs(database) else emptyList() }
            val records = playedRecords(database).sortedByDescending { it.lastPlayed }
            val snapshot = MusicCatalog(songs, added, reverse, browseSeed)
            val picks = snapshot.recommendations(records, last)
            val warm = if (warmFirstPage)
                readCovers(coverOrder(snapshot, records, last, picks), signal) else emptyList()
            if (signal.isCanceled) return@execute
            val currentData = if (warmFirstPage) snapshot.byUri[last]?.let { metadataDisk.read(it) } else null
            main.post {
                if (scan !== signal) return@post
                scan = null
                scanning = false
                bindCovers(warm, snapshot.byUri[last], currentData)
                if (result.isFailure) libraryProblem = "无法扫描音乐目录，请在「我的」重新授权"
                else restoreIndexedSongs = true
                if (result.isFailure && preparingLibrary) changed() else publishSongs(snapshot, records, picks)
            }
        }
    }

    private fun coverOrder(snapshot: MusicCatalog, records: List<MusicStore.Song>, last: String?,
                           picks: List<MusicStore.Song>): List<MusicStore.Song> {
        val recent = PlaybackPresentation.recentMusic(records.asSequence().map { it.key }, last, snapshot.byUri.keys)
        return (listOfNotNull(snapshot.byUri[last], snapshot.byUri[recent]) + picks.take(5) +
            snapshot.albums.take(6).map { it.songs.first() } + snapshot.first).distinctBy { it.key }
    }

    private fun readCovers(songs: List<MusicStore.Song>, signal: CancellationSignal) = songs.mapNotNull { song ->
        if (signal.isCanceled || previews.get(song.revision) != null) null
        else metadataDisk.readPreview(song)?.let { song.revision to it }
    }

    private fun bindCovers(images: List<Pair<MusicStore.Revision, MusicMetadata.Preview>>,
                           song: MusicStore.Song?, data: MusicMetadata.Info?) {
        images.forEach { (key, preview) -> if (previews.get(key) == null) previews.put(key, preview) }
        if (song == null || data == null) return
        if (data.lyricsComplete) rememberInfo(song.revision, data)
        else data.art?.let { artwork.put(song.revision, it) }
    }

    private fun playedRecords(database: android.database.sqlite.SQLiteDatabase): List<MusicStore.Song> =
        runCatching { MusicStore.history(database) }.getOrDefault(emptyList())

    private fun publishSongs(snapshot: MusicCatalog, records: List<MusicStore.Song>,
                             picks: List<MusicStore.Song>, first: List<MusicStore.Song>? = null) {
        if (snapshot.added != byAdded || snapshot.descending != descending) {
            refresh(true)
            return
        }
        for (item in records) {
            val session = stats[item.key]
            if (session == null || session.lastPlayed <= item.lastPlayed) stats[item.key] = item
        }
        if ((first != null) != preparingLibrary || !catalog.sameOrder(snapshot)) {
            revision++
            recommendations = if (preparingLibrary && first == null) {
                MusicCatalog.finishRecommendations(recommendations.map { it.key }, picks.map { it.key },
                    snapshot.byUri.keys).map(snapshot.byUri::getValue)
            } else picks
        }
        earlyOrder = first
        catalog = snapshot
        val played = stats.values.filter { it.lastPlayed > 0 }.sortedByDescending { it.lastPlayed }
        if (played != history) history = played
        // Browsing, a pending selection or a podcast must never replace the last heard song.
        recentSong = find(PlaybackPresentation.recentMusic(
            history.asSequence().map { it.key }, prefs.getString("last", null), catalog.byUri.keys))
        restoredInitial = true
        val selected = current
        if (selected != null && !available(selected.key)) {
            // A decoder may still own a readable descriptor after a move to the trash.
            save()
            main.removeCallbacks(tick)
            listeningSong = null
            current = null
            val old = engine
            engine = null
            old?.release()
            selectedInfo = null
            selectedKey = null
            counted = false
            problem = null
        }
        current = find(current?.key ?: prefs.getString("last", null))
        previous.removeAll { !available(it) }
        current?.let(::request)
        changed()
    }

    fun setSort(added: Boolean, descending: Boolean) {
        byAdded = added
        this.descending = descending
        prefs.edit().putBoolean("sort_added", added).putBoolean("descending", descending).apply()
        if (preparingLibrary) return refresh(true)
        val before = catalog
        val heard = history
        val key = current?.key
        scanWork.execute {
            val sorted = MusicCatalog(before.songs, added, descending, browseSeed)
            val picks = sorted.recommendations(heard, key)
            main.post {
                if (before === catalog && byAdded == added && this.descending == descending)
                    publishSongs(sorted, emptyList(), picks)
            }
        }
        changed()
    }

    fun modeIndex(): Int = mode.ordinal
    fun currentModeName(): String = mode.label
    fun cycleMode() = setMode((mode.ordinal + 1) % MusicQueue.Mode.entries.size)
    fun setMode(index: Int) {
        mode = MusicQueue.Mode.entries[index]
        prefs.edit().putString("mode", mode.name).apply()
        changed()
    }

    fun cached(song: MusicStore.Song): MusicMetadata.Info? {
        val key = song.revision
        return selectedInfo?.takeIf { key == selectedKey } ?: info.get(key)
    }

    fun cachedPreview(song: MusicStore.Song): MusicMetadata.Preview? =
        previews.get(song.revision) ?: cached(song)?.preview

    fun cachedArtwork(song: MusicStore.Song): Bitmap? = artwork.get(song.revision) ?: cached(song)?.art

    fun preparePlaylistPreviews(songs: List<MusicStore.Song>, ready: () -> Unit) {
        val missing = songs.asSequence().take(16).filter { cachedPreview(it) == null }.toList()
        if (missing.isEmpty()) {
            ready()
            return
        }
        playlistWork.execute {
            val saved = missing.mapNotNull { song ->
                runCatching { metadataDisk.readPreview(song) }.getOrNull()?.let { song to it }
            }
            main.post {
                for ((song, preview) in saved) {
                    if (cachedPreview(song) == null) previews.put(song.revision, preview)
                }
                ready()
            }
        }
    }

    fun requestPreview(song: MusicStore.Song) {
        val key = song.revision
        if (cachedPreview(song) != null || key in pending || pendingPreviews.size >= 18 || !pendingPreviews.add(key)) return
        metadataWork.execute {
            val saved = runCatching { metadataDisk.readPreview(song) }.getOrNull()
            val extracted = if (saved == null) runCatching { MusicMetadata.read(app, song, metadataDisk) }.getOrNull() else null
            val preview = saved ?: extracted?.preview ?:
                MusicMetadata.Preview(song.displayName, song.folder.substringAfterLast('/'), 0, null)
            main.post {
                previews.put(key, preview)
                pendingPreviews.remove(key)
                if (extracted != null && current?.revision == key) rememberInfo(key, extracted)
                if (current?.revision == key) request(song)
                changed()
            }
        }
    }

    fun requestArtwork(song: MusicStore.Song) {
        val key = song.revision
        if (cachedArtwork(song) != null || key in pending || artworkUnavailable.get(key) != null ||
            pendingArtwork.size >= 8 || !pendingArtwork.add(key)) return
        metadataWork.execute {
            val cover = runCatching { metadataDisk.readArtwork(song) }.getOrNull()
            main.post {
                pendingArtwork.remove(key)
                if (cover == null) artworkUnavailable.put(key, true) else artwork.put(key, cover)
                changed()
            }
        }
    }

    fun request(song: MusicStore.Song) {
        val key = song.revision
        val isCurrent = current?.revision == key
        if (isCurrent && selectedKey != key) {
            selectedKey = key
            selectedInfo = info.get(key)
        }
        if (cached(song) != null || key in pendingPreviews || !pending.add(key)) return
        metadataWork.execute {
            val data = runCatching { MusicMetadata.read(app, song, metadataDisk) }.getOrElse {
                MusicMetadata.Info(song.displayName, song.folder.substringAfterLast('/'), null, 0, emptyList())
            }
            main.post {
                rememberInfo(key, data)
                pending.remove(key)
                changed()
            }
        }
    }

    private fun rememberInfo(key: MusicStore.Revision, data: MusicMetadata.Info) {
        if (current?.revision == key) {
            selectedKey = key
            selectedInfo = data
        }
        info.put(key, data)
        if (data.preview.thumbnail != null || previews.get(key)?.thumbnail == null) previews.put(key, data.preview)
        if (data.art != null) artworkUnavailable.remove(key)
    }

    private val needCable = "DSD请连接有线耳机或USB音频设备"

    private fun blockDsd() {
        pause()
        problem = needCable
        changed()
    }

    private fun buildPlayer(dsd: Boolean): ExoPlayer {
        floating = floatMusic(speed, failedFloat)
        lateinit var player: ExoPlayer
        val output = if (!dsd) DefaultRenderersFactory(app) else DsdOutput(app) {
            main.post { if (engine === player && current?.isDsd == true) blockDsd() }
        }
        output.setEnableAudioFloatOutput(floating)
        player = ExoPlayer.Builder(app, output).build()
        return configure(player)
    }

    private fun configure(engine: ExoPlayer): ExoPlayer = engine.apply {
        val player = this
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        setHandleAudioBecomingNoisy(true)
        setWakeMode(C.WAKE_MODE_LOCAL)
        addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (this@MusicPlayback.engine !== player) return
                if (isPlaying) {
                    if (!isActive || !isSelectedMedia(player)) return
                    current?.let {
                        prefs.edit().putBoolean("active", true).putString("last", it.key)
                            .putString("last_title", title).apply()
                        recentSong = find(it.key)
                        queue.mark(it.key)
                        listeningSong = it.key
                        listeningSince = SystemClock.elapsedRealtime()
                        listeningWall = System.currentTimeMillis()
                        if (!counted) save(true)
                    }
                    counted = true
                    main.removeCallbacks(tick)
                    main.postDelayed(tick, 250)
                } else {
                    main.removeCallbacks(tick)
                    save()
                    listeningSong = null
                }
                changed()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (this@MusicPlayback.engine !== player || state != player.playbackState || !isSelectedMedia(player)) return
                if (state == Player.STATE_ENDED && isActive && counted) {
                    save()
                    if (!next()) pause()
                }
                changed()
            }

            override fun onPlayWhenReadyChanged(value: Boolean, reason: Int) {
                if (this@MusicPlayback.engine === player) changed()
            }
            override fun onPlayerError(error: PlaybackException) {
                if (this@MusicPlayback.engine !== player || !isSelectedMedia(player)) return
                val song = current ?: return
                if (retryMusicOutput(floating, error.errorCode)) {
                    val resume = player.playWhenReady
                    val at = player.currentPosition
                    main.post {
                        if (this@MusicPlayback.engine !== player || current?.key != song.key ||
                            player.playerError !== error) return@post
                        failedFloat = true
                        reopen(song, at, resume && player.playWhenReady && isActive)
                    }
                    return
                }
                problem = if (song.isDsd) "请使用未压缩的单声道或立体声DSF/DFF" else "无法播放这首曲目"
                changed()
            }
        })
    }

    private fun pulse() {
        if (!playing) return
        if (android.os.SystemClock.elapsedRealtime() - statsAt > 5_000) save()
        changed()
        main.postDelayed(tick, 250)
    }

    fun open(key: String): Boolean {
        if (moving) return false
        val player = engine
        if (player != null && reuseMusicSession(key, isActive, current?.key,
                player.currentMediaItem?.mediaId, player.playbackState)) return true
        val song = find(key) ?: return false
        select(song, push = true)
        return true
    }

    private fun isSelectedMedia(player: Player): Boolean =
        current?.let { player.currentMediaItem?.mediaId == it.key } == true

    private fun select(song: MusicStore.Song, push: Boolean) {
        if (moving) return
        activate()
        val old = current
        if (old?.key != song.key && push && old != null) previous.addLast(old.key)
        save()
        engine?.pause()
        failedFloat = false
        current = song
        if (song.isDsd || old?.isDsd == true || floating != floatMusic(speed, false)) {
            releaseEngine()
        }
        problem = null
        counted = false
        request(song)
        if (song.isDsd && !hasCable(app)) {
            blockDsd()
            return
        }
        prepare(song, 0, true)
    }

    private fun releaseEngine() {
        val old = engine
        engine = null
        main.removeCallbacks(tick)
        listeningSong = null
        old?.release()
    }

    // A change of sample representation is not a new play. Keep history, queue and paused state.
    private fun reopen(song: MusicStore.Song, at: Long, play: Boolean) {
        save()
        releaseEngine()
        if (song.isDsd && !hasCable(app)) return blockDsd()
        prepare(song, at.coerceAtLeast(0), play)
    }

    private fun prepare(song: MusicStore.Song, at: Long, play: Boolean) {
        val player = engine ?: buildPlayer(song.isDsd).also { engine = it }
        val item = MediaItem.Builder().setUri(song.uri).setMediaId(song.key).build()
        if (song.isDsd) {
            val floatSource = floating
            val source = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(app),
                androidx.media3.extractor.ExtractorsFactory { arrayOf(DsdExtractor(floatSource)) })
            player.setMediaSource(source.createMediaSource(item))
        } else player.setMediaItem(item)
        if (at > 0) player.seekTo(at)
        player.setPlaybackSpeed(speed)
        player.prepare()
        if (play) {
            AudioMediaService.ensureRunning(app)
            player.play()
        }
        changed()
    }

    private fun activate() {
        isActive = true
        ClmPlayback.get(app).pause()
    }

    private fun deactivated() {
        if (!isActive) return
        isActive = false
        pause()
        changed()
    }

    fun podcastStarted() {
        deactivated()
        if (prefs.getBoolean("active", false)) prefs.edit().putBoolean("active", false).apply()
    }

    fun pause() { engine?.pause(); save() }
    fun resume() {
        if (moving) return
        val song = current ?: return
        if (song.isDsd) {
            if (!hasCable(app)) return blockDsd()
            problem = null
        }
        val player = engine
        if (player == null || player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
            select(song, push = false)
        } else {
            activate()
            AudioMediaService.ensureRunning(app)
            player.play()
            changed()
        }
    }

    fun toggle() { if (wantsPlayback) pause() else resume() }
    fun seekTo(position: Long) {
        if (moving) return
        val song = current ?: return
        if (engine == null) {
            if (song.isDsd && !hasCable(app)) return blockDsd()
            select(song, push = false)
        }
        engine?.seekTo(position.coerceIn(0, duration.takeIf { it > 0 } ?: Long.MAX_VALUE))
        save()
        changed()
    }

    fun next(): Boolean {
        val next = chooseNext(true) ?: return false
        select(next, push = true)
        return true
    }

    fun previous() {
        val key = previousKey()
        while (previous.isNotEmpty()) {
            if (previous.removeLast() != key) continue
            val song = find(key) ?: break
            select(song, push = false)
            return
        }
        val song = currentPlaylist?.songs?.getOrNull(currentIndex - 1) ?: return
        select(song, push = false)
    }

    fun currentInLibrary(): MusicStore.Song? = find(current?.key)

    private fun find(key: String?): MusicStore.Song? = catalog.byUri[key]
    private fun chooseNext(commit: Boolean): MusicStore.Song? {
        if (preparingLibrary) return null
        val id = current?.key ?: return null
        val choice = queue.next(catalog.queue, id, mode, { key -> stats[key]?.plays ?: find(key)?.plays ?: 0 }, commit)
        return find(choice)
    }

    fun flushRecords() { statsWork.submit {}.get() }

    fun save(started: Boolean = false) {
        val song = current ?: return
        val player = engine ?: return
        saveListening()
        if (!isSelectedMedia(player)) return
        val at = 0L // Keep plays and listening time, never a song bookmark.
        val previous = stats[song.key] ?: song
        stats[song.key] = previous.copy(plays = previous.plays + if (started) 1 else 0,
            position = at, lastPlayed = if (started) System.currentTimeMillis() else previous.lastPlayed)
        if (started) history = stats.values.filter { it.lastPlayed > 0 }.sortedByDescending { it.lastPlayed }
        statsAt = android.os.SystemClock.elapsedRealtime()
        statsWork.execute { runCatching { MusicStore.record(db.writableDatabase, song.key, started, at) } }
    }

    private fun saveListening() {
        val uri = listeningSong ?: return
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - listeningSince
        if (elapsed <= 0) return
        val start = listeningWall
        listeningWall += elapsed
        listeningSince = now
        val zone = ZoneId.systemDefault()
        statsWork.execute {
            runCatching {
                var from = start
                val end = start + elapsed
                while (from < end) {
                    val day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
                    val next = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    val until = minOf(end, next)
                    MusicStore.addTime(db.writableDatabase, day.toString(), uri, until - from)
                    from = until
                }
            }.onSuccess {
                main.post {
                    listeningRevision++
                    changed()
                }
            }
        }
    }

    companion object {
        private var instance: MusicPlayback? = null
        @JvmStatic fun get(context: Context): MusicPlayback = instance ?: MusicPlayback(context).also { instance = it }
        fun claimPodcast(context: Context) { get(context).deactivated() }
    }
}
