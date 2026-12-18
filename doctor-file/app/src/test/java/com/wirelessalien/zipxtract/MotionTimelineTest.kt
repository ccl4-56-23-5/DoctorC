package com.wirelessalien.zipxtract

import com.wirelessalien.zipxtract.nativeui.MotionTimeline
import com.wirelessalien.zipxtract.nativeui.PageTrip
import org.junit.Assert.*
import org.junit.Test

class MotionTimelineTest {
    @Test fun curveFollowsBezierAtEverySample() {
        for (i in 0..1000) {
            val t = i / 1000f
            val r = 1 - t
            val x = 3*r*r*t*.38f + 3*r*t*t*.48f + t*t*t
            assertEquals(3*r*t*t + t*t*t, MotionTimeline.progress(x), .00001f)
        }
    }

    @Test fun returningUsesOnlyElapsedTime() {
        assertEquals(240L, MotionTimeline.duration(0f, 1f))
        assertEquals(120L, MotionTimeline.duration(.5f, 0f))
        assertEquals(0L, MotionTimeline.duration(0f, 0f))
    }

    @Test fun reversalPreservesBothPageOffsetsIncludingOddWidths() {
        for (width in listOf(1, 319, 1080, 1441)) for (direction in listOf(-1, 1)) {
            val trip = PageTrip("files", "archive", direction)
            val back = trip.reverse()
            assertEquals(trip, back.reverse())
            assertEquals(0, back.frame(width, back.end).newX)
            for (i in 0..1000) {
                val frame = trip.frame(width, i/1000f)
                val reversed = back.frame(width, i/1000f)
                assertEquals(frame.newX, reversed.oldX)
                assertEquals(frame.oldX, reversed.newX)
            }
        }
    }
}
