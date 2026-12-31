package local.bookdoctorc

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

internal fun wired(type: Int) = when (type) {
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY,
    AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE,
    AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> true
    else -> false
}

internal fun hasCable(app: Context) = runCatching {
    app.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .any { it.isSink && wired(it.type) }
}.getOrDefault(false)

@androidx.annotation.OptIn(UnstableApi::class)
@Suppress("DEPRECATION")
internal class DsdOutput(context: Context, private val denied: () -> Unit) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
                                enableAudioOutputPlaybackParams: Boolean): AudioSink {
        lateinit var gate: Gate
        val sink = DefaultAudioSink.Builder(context).setEnableFloatOutput(enableFloatOutput)
            .setAudioTrackProvider { config, attributes, session, ctx ->
            DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, session, ctx)
                .also { gate.attach(it) }
        }.build()
        gate = Gate(sink, denied)
        return gate
    }

    // Keep Media3's volume (including focus ducking) separate from permission to unmute.
    // A connected cable does not tell us where this particular AudioTrack is routed.
    private class Gate(sink: AudioSink, val denied: () -> Unit) : ForwardingAudioSink(sink) {
        private var track: AudioTrack? = null
        private var handler: Handler? = null
        private var requested = 1f
        private var running = false
        private var allowed = false
        private var deadline = 0L
        private val poll = Runnable { verify() }
        private val route = AudioRouting.OnRoutingChangedListener { if (it === track) verify() }

        init { super.setVolume(0f) }
        override fun setVolume(volume: Float) {
            requested = volume
            super.setVolume(if (allowed) volume else 0f)
        }
        private fun mute() {
            allowed = false
            super.setVolume(0f)
            handler?.removeCallbacks(poll)
        }
        fun attach(next: AudioTrack) {
            detach()
            next.setVolume(0f)
            track = next
            handler = Handler(checkNotNull(Looper.myLooper()))
            next.addOnRoutingChangedListener(route, handler)
            if (running) startCheck()
        }
        private fun detach() {
            mute()
            track?.removeOnRoutingChangedListener(route)
            track = null
            handler = null
        }
        override fun play() {
            running = true
            mute()
            super.play()
            startCheck()
        }
        private fun startCheck() {
            deadline = SystemClock.elapsedRealtime() + 350
            handler?.post(poll)
        }
        private fun verify() {
            val active = track ?: return
            if (!running) return
            handler?.removeCallbacks(poll)
            val outputs = runCatching {
                if (Build.VERSION.SDK_INT >= 36) active.routedDevices
                else listOfNotNull(active.routedDevice)
            }.getOrDefault(emptyList())
            if (outputs.isNotEmpty() && outputs.all { it.isSink && wired(it.type) }) {
                if (!allowed) {
                    allowed = true
                    super.setVolume(requested)
                }
                handler?.postDelayed(poll, 120)
            } else if (!allowed && outputs.isEmpty() && SystemClock.elapsedRealtime() < deadline) {
                handler?.postDelayed(poll, 10)
            } else {
                running = false
                mute()
                denied()
            }
        }
        override fun pause() { running = false; mute(); super.pause() }
        override fun flush() { detach(); super.flush() }
        override fun reset() { running = false; detach(); super.reset() }
        override fun release() { running = false; detach(); super.release() }
    }
}
