package com.wirelessalien.zipxtract.nativeui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.util.LruCache
import android.util.Xml
import android.widget.ImageView
import com.bumptech.glide.Glide
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile

/** Small, bounded previews decoded only for visible cards. */
internal class StationThumbnails(private val scope: CoroutineScope) {
    private data class Key(val path: String, val modified: Long, val bytes: Long)
    private val cache = LruCache<Key, Bitmap>(24)
    private val previewDispatcher = Dispatchers.IO.limitedParallelism(2)

    fun bind(view: ImageView, requested: File, directory: Boolean): Job? {
        val file = AndroidFolderAccess.file(requested)
        val glide = Glide.with(view)
        glide.clear(view)
        val extension = file.extension.lowercase(Locale.ROOT)
        val kind = if (directory) "folder" else when {
            CategoryCatalog.matches("图片", file.name) -> "image"
            CategoryCatalog.matches("视频", file.name) -> "video"
            CategoryCatalog.matches("压缩包", file.name) -> "archive"
            else -> "document"
        }
        val icon = Art.drawable(view.context, kind)
        view.setImageDrawable(icon)
        if (kind == "image" || kind == "video") {
            val model = if (AndroidFolderAccess.isProtected(file)) AndroidFolderAccess.uri(view.context, file) ?: file else file
            val request = glide.load(model).disallowHardwareConfig().centerCrop().override(144, 154)
                .placeholder(icon).error(icon)
            if (kind == "video") request.frame(300_000L)
            request.into(view)
            return null
        }
        if (directory || extension !in previewExtensions) return null
        return scope.launch {
            val bitmap = withContext(previewDispatcher) {
                runCatching {
                    val key = Key(file.path, file.lastModified(), file.length())
                    cache.get(key) ?: readPreview(view.context, file, extension, key.bytes)?.also { cache.put(key, it) }
                }.getOrNull()
            }
            if (bitmap != null) view.setImageBitmap(bitmap)
        }
    }

    private fun readPreview(context: Context, file: File, ext: String, bytes: Long): Bitmap? = when (ext) {
        "pdf" -> AndroidFolderAccess.descriptor(file).use { input ->
            PdfRenderer(input).use { pdf ->
                if (pdf.pageCount == 0) null else pdf.openPage(0).use { page ->
                    val height = (128L * page.height / page.width.coerceAtLeast(1)).toInt().coerceIn(104, 180)
                    Bitmap.createBitmap(128, height, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.WHITE)
                        val scale = minOf(width.toFloat() / page.width, height.toFloat() / page.height)
                        val transform = android.graphics.Matrix().apply { setScale(scale, scale) }
                        page.render(this, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }
        "txt", "md", "log", "csv", "rtf" -> readLines(file)?.let { draw(it, false) }
        else -> if (!AndroidFolderAccess.remote(file)) readOffice(file, ext)
        else if (bytes in 1L..maxOfficeBytes.toLong()) {
            val staged = File.createTempFile("station-thumb-", ".$ext", context.cacheDir)
            try {
                val copied = AndroidFolderAccess.input(file).use { input ->
                    staged.outputStream().use { output -> LimitedInput(input, maxOfficeBytes + 1).copyTo(output) }
                }
                if (copied == bytes) readOffice(staged, ext) else null
            } finally {
                staged.delete()
            }
        } else null
    }

    private fun readOffice(file: File, ext: String): Bitmap? =
        ZipFile(file).use { zip ->
            embedded(zip) ?: sampleOffice(zip, ext)?.let { draw(it, ext in slides) }
        }

    private fun readLines(file: File): List<String>? =
        LimitedInput(AndroidFolderAccess.input(file), 8192).bufferedReader().useLines { lines ->
            lines.map(String::trim).filter(String::isNotBlank).take(10).toList().takeIf { it.isNotEmpty() }
        }

    private fun embedded(zip: ZipFile): Bitmap? {
        val entry = zip.entries().asSequence().firstOrNull {
            it.name.lowercase(Locale.ROOT) in thumbnailEntries && it.size in 1..2_000_000
        } ?: return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, options) }
        val largest = maxOf(options.outWidth, options.outHeight)
        if (largest !in 1..8192) return null
        options.inJustDecodeBounds = false
        while (largest / options.inSampleSize.coerceAtLeast(1) > 256) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val thumbnail = zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        // Some document templates ship a white placeholder in the thumbnail part.
        for (y in 0 until thumbnail.height step maxOf(1, thumbnail.height / 24)) {
            for (x in 0 until thumbnail.width step maxOf(1, thumbnail.width / 24)) {
                val pixel = thumbnail.getPixel(x, y)
                if (Color.alpha(pixel) >= 32 && minOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) < 227) {
                    return thumbnail
                }
            }
        }
        return null
    }

    private fun sampleOffice(zip: ZipFile, ext: String): List<String>? {
        val candidates = when (ext) {
            in slides -> listOf("ppt/slides/slide1.xml")
            in spreadsheets -> listOf("xl/sharedStrings.xml", "xl/worksheets/sheet1.xml")
            else -> listOf("word/document.xml")
        }
        for (name in candidates) {
            val entry = zip.getEntry(name) ?: continue
            val snippets = mutableListOf<String>()
            LimitedInput(zip.getInputStream(entry), 160_000).use { stream ->
                val parser = Xml.newPullParser().apply { setInput(stream, null) }
                // A large document can end the bounded sample in the middle of its XML.
                runCatching {
                    var event = parser.eventType
                    while (event != XmlPullParser.END_DOCUMENT && snippets.size < 12) {
                        if (event == XmlPullParser.START_TAG && parser.name in setOf("t", "v")) {
                            val snippet = parser.nextText().trim().take(100)
                            if (snippet.isNotEmpty()) snippets += snippet
                        }
                        event = parser.next()
                    }
                }
            }
            if (snippets.isNotEmpty()) return snippets
        }
        return null
    }

    private fun draw(lines: List<String>, landscape: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(128, 142, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xffe8edf5.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val top = if (landscape) 25f else 5f
        val bottom = if (landscape) 116f else 137f
        canvas.drawRoundRect(5f, top, 123f, bottom, 5f, 5f, paint)
        canvas.save()
        canvas.clipRect(13f, top + 5f, 116f, bottom - 5f)
        paint.color = 0xff2d4264.toInt()
        paint.textSize = 10f
        paint.typeface = Typeface.DEFAULT
        for ((index, line) in lines.withIndex()) {
            canvas.drawText(line, 13f, top + 16f + index * 12f, paint)
        }
        canvas.restore()
        return bitmap
    }

    private class LimitedInput(input: InputStream, private var left: Int) : FilterInputStream(input) {
        override fun read(): Int {
            if (left == 0) return -1
            val value = super.read()
            if (value >= 0) left--
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (left == 0) return -1
            val count = super.read(buffer, offset, minOf(left, length))
            if (count > 0) left -= count
            return count
        }
    }

    private companion object {
        const val maxOfficeBytes = 16 * 1024 * 1024
        val slides = setOf("pptx", "pptm", "ppsx", "potx")
        val spreadsheets = setOf("xlsx", "xlsm", "xltx")
        val previewExtensions = slides + spreadsheets + setOf("docx", "docm", "dotx", "pdf", "txt", "md", "log", "csv", "rtf")
        val thumbnailEntries = setOf("docprops/thumbnail.jpeg", "docprops/thumbnail.jpg",
            "docprops/thumbnail.png", "docprops/thumbnail.webp")
    }
}
