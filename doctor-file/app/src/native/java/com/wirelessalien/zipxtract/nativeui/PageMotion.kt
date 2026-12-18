package com.wirelessalien.zipxtract.nativeui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

/** Owns the outgoing layer and its lifetime. Only the live list handles new data. */
internal class PageMotion(
    private val host: ViewGroup,
    private val list: View,
    private val finished: () -> Unit
) {
    private var layer: ImageView? = null
    private var trip: PageTrip? = null
    private var time = 0f
    val active get() = layer != null

    fun clear() {
        layer?.let {
            UiMotion.cancel(it)
            it.setImageDrawable(null)
            host.removeView(it)
        }
        layer = null
        trip = null
        list.translationX = 0f
    }

    fun prepare(from: String, to: String, direction: Int) {
        val w = host.width
        val h = host.height
        if (from.isEmpty() || w <= 0 || h <= 0 || !host.isShown ||
            (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) {
            clear()
            return
        }
        val previous = trip?.takeIf { it.from == to && it.to == from && layer?.width == w }
        val next = previous?.reverse() ?: PageTrip(from, to, direction)
        if (previous == null) time = 0f
        // Reverse by swapping page positions. For a third destination preserve the composite.
        val bitmap = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                (host.background as? ColorDrawable)?.let { bg -> canvas.drawColor(bg.color) }
                if (previous == null) host.draw(canvas) else list.draw(canvas)
            }
        } catch (_: OutOfMemoryError) {
            clear()
            return
        } catch (_: IllegalArgumentException) {
            // Hardware-only thumbnails cannot always be drawn to a software canvas.
            clear()
            return
        }
        clear()
        trip = next
        val outgoing = ImageView(host.context).apply {
            id = com.wirelessalien.zipxtract.R.id.native_page_motion
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        layer = outgoing
        host.addView(outgoing, w, h)
        fun place(t: Float) {
            time = t
            val frame = next.frame(w, t)
            list.translationX = frame.newX.toFloat()
            outgoing.translationX = frame.oldX.toFloat()
        }
        place(time)
        list.postOnAnimation {
            if (layer !== outgoing) return@postOnAnimation
            UiMotion.timeline(outgoing, time, next.end, ::place) {
                if (layer === outgoing) {
                    clear()
                    finished()
                }
            }
        }
    }
}
