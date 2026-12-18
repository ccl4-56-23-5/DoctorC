package com.wirelessalien.zipxtract.nativeui

import kotlin.math.abs
import kotlin.math.roundToLong

/** Keep time separately from visible progress so reversing never eases twice. */
internal object MotionTimeline {
    const val FULL = 240L

    fun duration(start: Float, end: Float) =
        (FULL * abs(end - start).coerceIn(0f, 1f)).roundToLong()

    // cubic-bezier(.38, 0, .48, 1), solved in the time domain.
    fun progress(time: Float): Float {
        if (time <= 0f || time >= 1f) return time.coerceIn(0f, 1f)
        var low = 0f
        var high = 1f
        repeat(20) {
            val t = (low + high) / 2
            val x = t * (1.14f + t * (-.84f + .70f * t))
            if (x < time) low = t else high = t
        }
        val t = (low + high) / 2
        return t * t * (3 - 2 * t)
    }
}

internal data class PageTrip(val from: String, val to: String, val direction: Int, val reversed: Boolean = false) {
    fun reverse() = PageTrip(to, from, -direction, !reversed)
    val end get() = if (reversed) 0f else 1f
    fun frame(width: Int, time: Float): MotionFrames.Pages {
        val p = MotionTimeline.progress(time)
        if (!reversed) return MotionFrames.pages(width, p, direction)
        val original = MotionFrames.pages(width, p, -direction)
        return MotionFrames.Pages(original.newX, original.oldX)
    }
}
