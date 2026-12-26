package com.example.clmplayer

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory

@UnstableApi
internal class ClmPlayerController(private val context: Context) {
    private var player: ExoPlayer? = null
    // The view belongs to the panel. The player and playback clock outlive it.
    private var output: android.view.TextureView? = null
    var audioOnly = false
        private set
    var videoRatio = 0f
        private set
    var frameReady = false
        private set
    var onFrame: (() -> Unit)? = null
    var onVideoChanged: (() -> Unit)? = null

    fun attach(view: android.view.TextureView) {
        if (output === view) return
        frameReady = false
        output = view
        player?.setVideoTextureView(view)
    }

    fun detach(view: android.view.TextureView) {
        if (output !== view) return
        output = null
        player?.clearVideoTextureView(view)
    }

    private var chain: SpeechAudioChain? = null
    private var prepared = false
    private var speed = 1f
    var onPrepared: ((Long, Long) -> Unit)? = null
    var onCompleted: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null
    var onPlayState: ((Boolean) -> Unit)? = null
    var onPlaybackIntentChanged: (() -> Unit)? = null
    var onLoading: ((Boolean) -> Unit)? = null

    data class AudioDiagnostics(val speed: Float, val pitch: Float, val inputBytes: Long, val outputBytes: Long)
    fun audioDiagnostics(): AudioDiagnostics? = player?.let { media -> chain?.let {
        AudioDiagnostics(media.playbackParameters.speed, media.playbackParameters.pitch, it.inputBytes, it.outputBytes)
    } }

    private var resumeMs: Long? = null
    private var introMs = 0L
    private var outroMs = 0L
    // Media3 handles decoder initialization failures itself. Some codecs initialize
    // but reject the first buffer. Exclude that decoder for this controller only.
    @Volatile private var failedVideoDecoder: String? = null
    private var retriedVideo = false

    fun play(archive: ClmArchive, track: ClmTrack, resumeMs: Long?, playbackSpeed: Float, introMs: Long, outroMs: Long, hint: Float) {
        retriedVideo = false
        prepared = false
        frameReady = false
        this.resumeMs = resumeMs
        this.introMs = introMs
        this.outroMs = outroMs
        speed = playbackSpeed.coerceIn(0.5f, 2f)
        if (hint >= 0) {
            videoRatio = hint
            audioOnly = hint == 0f
        }
        try {
            val media = player ?: createPlayer()
            media.playbackParameters = PlaybackParameters(speed, 1f)
            val item = MediaItem.Builder().setUri(Uri.parse("clm://${archive.id}/${track.entry.ordinal}"))
                .setMimeType(track.entry.mime).build()
            val factory = DataSource.Factory { ClmStreamDataSource(archive.container, track.entry) }
            media.setMediaSource(ProgressiveMediaSource.Factory(factory, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)).createMediaSource(item))
            media.playWhenReady = true
            onLoading?.invoke(true)
            media.prepare()
        } catch (exception: Exception) {
            stop()
            onError?.invoke(exception.message ?: "无法打开媒体")
        }
    }

    private fun createPlayer(): ExoPlayer {
        val speech = SpeechAudioChain()
        chain = speech
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context).setEnableFloatOutput(false)
                    .setEnableAudioOutputPlaybackParameters(false).setAudioProcessorChain(speech).build()
        }.setEnableAudioOutputPlaybackParameters(false).setEnableAudioFloatOutput(false)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector { mime, secure, tunneled ->
                val codecs = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneled)
                val rejected = failedVideoDecoder
                if (rejected == null || secure || tunneled || !mime.startsWith("video/")) codecs
                else codecs.filterNot { it.name == rejected }.ifEmpty { codecs }
            }
        val media = ExoPlayer.Builder(context, renderers)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(5000, 15000, 250, 750).build()).build()
        player = media
        output?.let { media.setVideoTextureView(it) }
        media.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (player !== media || output == null) return
                frameReady = true
                onFrame?.invoke()
            }
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                if (player !== media || tracks.isEmpty) return
                audioOnly = tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.containsType(C.TRACK_TYPE_VIDEO)
                if (audioOnly) {
                    videoRatio = 0f
                    onVideoChanged?.invoke()
                }
            }
            override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) {
                if (player !== media || size.width <= 0 || size.height <= 0) return
                audioOnly = false
                videoRatio = size.width * size.pixelWidthHeightRatio / size.height
                onVideoChanged?.invoke()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (player !== media) return
                // Seeking must not disable the slider halfway through a user's drag.
                onLoading?.invoke(state == Player.STATE_BUFFERING && !prepared)
                if (state == Player.STATE_READY && !prepared) {
                    prepared = true
                    val duration = media.duration.coerceAtLeast(0L)
                    val window = PlaybackWindow.create(duration, introMs, outroMs)
                    val startAt = window.startAt(resumeMs)
                    if (window.reachesOutro(startAt) && media.playWhenReady) { finish(media); return }
                    media.seekTo(startAt)
                    onPrepared?.invoke(duration, startAt)
                }
                if (state == Player.STATE_ENDED && media.playWhenReady) finish(media)
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (player === media) onPlaybackIntentChanged?.invoke()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (player === media) onPlayState?.invoke(isPlaying)
            }
            override fun onPlayerError(error: PlaybackException) {
                if (player !== media) return
                val bad = (error.cause as? MediaCodecDecoderException)?.codecInfo
                if (!retriedVideo && error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED &&
                    bad != null && !bad.secure && bad.mimeType.startsWith("video/") &&
                    runCatching { MediaCodecSelector.DEFAULT.getDecoderInfos(bad.mimeType, false, false)
                        .any { it.name != bad.name } }.getOrDefault(false)) {
                    retriedVideo = true
                    failedVideoDecoder = bad.name
                    // Reuse the source, player, surface, current position and play/pause intent.
                    media.prepare()
                    return
                }
                stop(); onError?.invoke("媒体无法播放（${error.errorCodeName}）")
            }
        })
        media.setAudioAttributes(AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).setUsage(C.USAGE_MEDIA).build(), true)
        media.setHandleAudioBecomingNoisy(true)
        media.setWakeMode(C.WAKE_MODE_LOCAL)
        media.setSeekParameters(SeekParameters.EXACT)
        media.trackSelectionParameters = media.trackSelectionParameters.buildUpon().setAudioOffloadPreferences(
            AudioOffloadPreferences.Builder().setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED).build()).build()
        media.skipSilenceEnabled = false
        return media
    }
    fun isActive(): Boolean = player != null
    fun isEnded(): Boolean = player?.playbackState == Player.STATE_ENDED
    fun canSeek(): Boolean = player?.isCurrentMediaItemSeekable == true
    fun wantsPlayback(): Boolean = player?.playWhenReady == true
    fun resume() { player?.play() }
    fun pause() { player?.pause() }
    fun seekTo(positionMs: Long) {
        player?.seekTo(positionMs.coerceAtLeast(0L))
    }
    fun setSpeed(value: Float) {
        speed = value.coerceIn(0.5f, 2f)
        player?.playbackParameters = PlaybackParameters(speed, 1f)
    }
    fun currentPosition(): Long = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
    fun completeForOutro() { player?.let(::finish) }
    fun stop() {
        val media = player
        audioOnly = false
        videoRatio = 0f
        frameReady = false
        player = null; prepared = false; chain = null
        media?.release()
        onPlayState?.invoke(false)
        onLoading?.invoke(false)
    }
    fun release() = stop()
    private fun finish(media: ExoPlayer) {
        if (player !== media) return
        media.pause()
        onCompleted?.invoke()
    }
}
