package local.bookdoctorc

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.UUID
import java.util.concurrent.Executors

/** Reports playback independently of the lifetime of Media3's audio reads. */
internal class LanPlaybackSession(
    private val lan: LanShare,
    private val rejected: (Uri, LanWire.RemoteError) -> Unit,
) {
    private data class Playback(val uri: Uri, val session: Long)

    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private val renewal = Runnable(::send)
    @Volatile private var playing: Playback? = null
    private var reported: Playback? = null
    private var sending = false
    private var failures = 0

    fun active(uri: Uri): Boolean = playing?.uri == uri

    fun update(uri: Uri?) {
        if (uri == playing?.uri) return
        playing = uri?.let { Playback(it, UUID.randomUUID().mostSignificantBits) }
        failures = 0
        send()
    }

    private fun send() {
        main.removeCallbacks(renewal)
        if (sending) return
        val previous = reported
        val current = playing
        if (previous == null && current == null) return
        sending = true
        work.execute {
            if (previous != null && previous != current) {
                runCatching { lan.audioPlayback(previous.uri, previous.session, false) }
            }
            val failure = current?.let { runCatching { lan.audioPlayback(it.uri, it.session, true) }.exceptionOrNull() }
            main.post {
                reported = current
                sending = false
                if (playing != current) {
                    send()
                    return@post
                }
                if (current != null) renewed(current, failure)
            }
        }
    }

    private fun renewed(current: Playback, failure: Throwable?) {
        val terminal = LanWire.remoteError(failure)
        if (terminal != null && (terminal.status == LanWire.AUTH || terminal.status == LanWire.MISSING)) {
            rejected(current.uri, terminal)
            return
        }
        if (failure == null) {
            if (failures > 0) Log.i("MookLan", "Shared playback lease renewed again")
            failures = 0
            main.postDelayed(renewal, 12_000)
        } else {
            if (failures == 0) Log.i("MookLan", "Shared playback lease missed: ${failure.javaClass.simpleName}")
            failures = (failures + 1).coerceAtMost(3)
            main.postDelayed(renewal, 2_000L * failures)
        }
    }
}
