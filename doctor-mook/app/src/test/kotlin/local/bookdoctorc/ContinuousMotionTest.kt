package local.bookdoctorc

import org.junit.Assert.*
import org.junit.Test

class ContinuousMotionTest {
    @Test fun reversalUsesSameOutlineAndCoordinates() {
        for (step in 0..1000) {
            val p = step / 1000f
            assertEquals(MotionGeometry.mix(743f, -12f, p), MotionGeometry.mix(-12f, 743f, 1f - p), .0001f)
        }
    }

    @Test fun trackArtExpandsThroughTheEntireFlight() {
        for (start in listOf(82f, 88f, 113f)) for (finish in listOf(330f, 592f, 828f)) {
            var previous = start
            for (i in 1..1000) {
                val p = i / 1000f
                val side = MotionGeometry.mix(start, finish, p)
                assertTrue(side > previous)
                assertEquals(side, MotionGeometry.mix(finish, start, 1f - p), .0002f)
                previous = side
            }
        }
    }

    @Test fun captionArcReturnsToExactRowAndPlayerPositions() {
        for (overlap in listOf(69f, 80f, 100f)) {
            assertEquals(0f, MotionGeometry.separation(overlap, 55f, 0f), 0f)
            assertEquals(0f, MotionGeometry.separation(overlap, 55f, 1f), 0f)
            assertEquals(0f, MotionGeometry.separation(overlap, -120f, .5f), 0f)
            var previous = 0f
            for (i in 1..1000) {
                val p = i / 1000f
                val bend = MotionGeometry.separation(overlap, 55f, p)
                assertTrue(bend >= 0 && kotlin.math.abs(previous - bend) < 1f)
                previous = bend
            }
        }
    }

    @Test fun transportStaysBelowCaptionsOnTheEntireArc() {
        for (i in 0..1000) {
            val p = i / 1000f
            val bend = MotionGeometry.separation(80f, 55f, p) * .68f
            val height = MotionGeometry.mix(122f, 1424f, p)
            val subtitleBottom = MotionGeometry.mix(98f, 905f, p) + bend
            val seekTop = height - MotionGeometry.bottomInset(416f, bend, p) - 66f * p
            assertTrue(seekTop > subtitleBottom)
        }
    }

    @Test fun adjacentPagesNeverExposeWallOrOverlap() {
        for (direction in listOf(-1,1)) for (step in 0..100) {
            val p = step / 100f
            val to = 721f * direction
            val a = MotionGeometry.pageX(0f, to, 721, false, p)
            val b = MotionGeometry.pageX(to, to, 721, true, p)
            assertEquals(721 * direction, b - a)
        }
    }

    @Test fun retargetKeepsVisibleSlicesAndClearsAllSiblings() {
        val width = 720
        for (selected in listOf(-420f, 168f, 300f)) {
            for (x in listOf(-420f, 168f, 300f)) {
                assertEquals(x.toInt(), MotionGeometry.pageX(x, selected, width, x == selected, 0f))
                val end = MotionGeometry.pageX(x, selected, width, x == selected, 1f)
                assertEquals(if (x == selected) 0 else width, kotlin.math.abs(end))
            }
        }
        assertTrue(MotionGeometry.travelTime(345, 32f, width) < MotionGeometry.travelTime(345, 719f, width))
    }

    @Test fun measuredSelectionTracksIrregularSlotsInBothDirections() {
        for (sign in listOf(-1f,1f)) {
            val dock = DockGeometry()
            dock.reset(3)
            dock.cell(0,10f*sign,126f*sign)
            dock.cell(1,126f*sign,254f*sign)
            dock.cell(2,254f*sign,371f*sign)
            for (i in 0..200) {
                val position = i / 100f
                assertEquals(position, dock.at(dock.center(position)), .00001f)
            }
        }
    }
}
