package local.bookdoctorc

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore

/** One observer for the visible screen and the playback service. A move to trash
 * is normally an update, not a deletion. Keep the on-resume check for silent providers. */
internal object LibraryChanges {
    private val main = Handler(Looper.getMainLooper())
    private val clients = linkedMapOf<Runnable, Boolean>()
    private var watched = emptySet<Uri>()
    private var queued = false
    private val deliver = Runnable {
        queued = false
        // A visible activity refreshes all three libraries. The service only handles
        // the active player when the activity is in the background.
        (clients.entries.lastOrNull { it.value } ?: clients.entries.lastOrNull())?.key?.run()
    }
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (clients.isEmpty() || queued) return
            queued = true
            main.postDelayed(deliver, 400L)
        }
    }

    @JvmStatic fun listen(context: Context, listener: Runnable) {
        clients[listener] = context is MainActivity
        val resolver = context.contentResolver
        // Observe file rows for books/CLMs and audio rows for music. Never request
        // broader read access. A provider may decline subtree notifications.
        val roots = setOf(
            MediaStore.Files.getContentUri("external"),
            MediaStore.Files.getContentUri("external_primary"),
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            MusicPlayback.get(context).tree, ClmPlayback.get(context).tree
        ).filterNotNull().toSet()
        if (roots == watched) return
        if (watched.isNotEmpty()) resolver.unregisterContentObserver(observer)
        watched = roots
        for (root in roots) {
            try {
                resolver.registerContentObserver(root, true, observer)
            } catch (_: SecurityException) {
                // A revoked grant will also be checked by the normal foreground scan.
            }
        }
    }

    @JvmStatic fun stop(context: Context, listener: Runnable) {
        if (clients.remove(listener) == null || clients.isNotEmpty()) return
        main.removeCallbacks(deliver)
        queued = false
        watched = emptySet()
        context.contentResolver.unregisterContentObserver(observer)
    }
}
