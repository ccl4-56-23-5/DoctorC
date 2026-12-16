package local.bookdoctorc

import android.content.Context
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import com.example.clmplayer.ClmArchive
import com.example.clmplayer.LibraryItem
import com.example.clmplayer.LibraryScanner

/** Zero denotes a known audio track. A missing value means the decoder still has to decide. */
internal class ClmVideoSizes(context: Context) {
    private val store = context.getSharedPreferences("clm_video_sizes", Context.MODE_PRIVATE)
    private fun key(item: LibraryItem) = "${LibraryScanner.sourceId(item.uri)}|${item.bytes}|${item.modified}"
    private fun track(book: ClmArchive, index: Int) = "${book.id}:$index"
    fun preview(item: LibraryItem) = store.getFloat(key(item), 0f)
    fun cached(book: ClmArchive, index: Int) = store.getFloat(track(book, index), -1f)

    fun remember(item: LibraryItem, book: ClmArchive, index: Int, ratio: Float) {
        if (ratio.isFinite() && ratio >= 0)
            store.edit().putFloat(key(item), ratio).putFloat(track(book, index), ratio).apply()
    }

    // Called only on archive/catalog workers. Never extract a frame or write decrypted media.
    fun probe(book: ClmArchive, index: Int): Float {
        cached(book, index).takeIf { it >= 0 }?.let { return it }
        val entry = book.tracks[index].entry
        if (entry.mime.startsWith("audio/")) return -1f
        val result = runCatching {
            book.container.reader(entry).use { reader ->
                val source = object : MediaDataSource() {
                    private var remaining = 1024 * 1024
                    override fun getSize() = entry.length
                    override fun close() = Unit
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                        if (remaining <= 0 || position >= entry.length) return -1
                        val read = reader.readAt(position, buffer, offset, minOf(size, remaining))
                        remaining -= read.coerceAtLeast(0)
                        return read
                    }
                }
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(source)
                    val format = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                        .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                        ?: return -1f
                    fun number(name: String, fallback: Int) =
                        if (format.containsKey(name)) format.getInteger(name) else fallback
                    val width = number(MediaFormat.KEY_WIDTH, 0)
                    val height = number(MediaFormat.KEY_HEIGHT, 0)
                    val sarW = number("sar-width", 1)
                    val sarH = number("sar-height", 1)
                    if (minOf(width, height, sarW, sarH) <= 0) return -1f
                    val ratio = width.toFloat() * sarW / height / sarH
                    if (number(MediaFormat.KEY_ROTATION, 0) % 180 != 0) 1f / ratio else ratio
                } finally { extractor.release() }
            }
        }.getOrDefault(-1f)
        if (result > 0 && !store.contains(track(book, index)))
            store.edit().putFloat(track(book, index), result).apply()
        return result
    }
}
