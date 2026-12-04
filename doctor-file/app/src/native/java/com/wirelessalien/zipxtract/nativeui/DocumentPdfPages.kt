package com.wirelessalien.zipxtract.nativeui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.webkit.WebResourceResponse
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.sqrt

/** Serves only document metadata and visible page bitmaps to the local PDF view. */
internal class DocumentPdfPages(private val file: File) {
    private var pdf: PdfRenderer? = null
    private var failure: String? = null
    private var closed = false

    @Synchronized
    fun respond(url: Uri): WebResourceResponse? {
        if (closed) return null
        if (pdf == null && failure == null) open()
        val renderer = pdf
        if (url.path == "/render/document") {
            if (renderer == null) return json(JSONObject().put("error", failure ?: "unreadable"))
            if (renderer.pageCount == 0) return json(JSONObject().put("error", "unreadable"))
            return renderer.openPage(0).use {
                json(JSONObject().put("pages", renderer.pageCount).put("width", it.width).put("height", it.height))
            }
        }
        if (renderer == null) return null
        return when (url.path) {
            "/render/sizes" -> {
                val first = url.getQueryParameter("from")?.toIntOrNull() ?: return null
                val last = url.getQueryParameter("to")?.toIntOrNull() ?: return null
                if (first !in 1..renderer.pageCount || last !in first..renderer.pageCount || last - first >= 80) return null
                val sizes = JSONArray()
                for (number in first..last) {
                    sizes.put(renderer.openPage(number - 1).use { JSONArray().put(it.width).put(it.height) })
                }
                json(JSONObject().put("sizes", sizes))
            }
            "/render/page" -> {
                val number = url.getQueryParameter("n")?.toIntOrNull() ?: return null
                val width = url.getQueryParameter("w")?.toIntOrNull() ?: return null
                if (number !in 1..renderer.pageCount || width <= 0) return null
                image(renderer, number - 1, width, url.getQueryParameter("night") == "1")
            }
            else -> null
        }
    }

    private fun open() {
        var descriptor: ParcelFileDescriptor? = null
        try {
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            pdf = PdfRenderer(descriptor)
        } catch (_: SecurityException) {
            descriptor?.close()
            failure = "password"
        } catch (_: Exception) {
            descriptor?.close()
            failure = "unreadable"
        }
    }

    @Synchronized
    fun close() {
        closed = true
        pdf?.close()
        pdf = null
    }

    private fun image(renderer: PdfRenderer, index: Int, requestedWidth: Int, night: Boolean): WebResourceResponse =
        renderer.openPage(index).use { page ->
            val ratio = page.height.toDouble() / page.width.coerceAtLeast(1)
            val memoryBound = sqrt(2_800_000 / ratio.coerceAtLeast(.01)).toInt()
            val heightBound = (4096 / ratio.coerceAtLeast(.01)).toInt()
            val width = minOf(requestedWidth, memoryBound, heightBound, 2048).coerceAtLeast(1)
            val height = (width * ratio).toInt().coerceIn(1, 4096)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.WHITE)
                val scale = minOf(width.toFloat() / page.width, height.toFloat() / page.height)
                val transform = Matrix().apply { setScale(scale, scale) }
                page.render(bitmap, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                if (night) tintForNight(bitmap)
                val buffer = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, buffer)
                WebResourceResponse("image/png", null, ByteArrayInputStream(buffer.toByteArray()))
            } finally {
                bitmap.recycle()
            }
        }

    private fun tintForNight(bitmap: Bitmap) {
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            for (x in row.indices) row[x] = row[x] xor 0x00ffffff
            bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1)
        }
    }

    private fun json(obj: JSONObject) =
        WebResourceResponse("application/json", "UTF-8", ByteArrayInputStream(obj.toString().toByteArray()))
}
