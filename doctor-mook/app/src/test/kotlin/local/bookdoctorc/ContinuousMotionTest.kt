package local.bookdoctorc

import org.junit.Assert.*
import org.junit.Test

class ContinuousMotionTest {
    @Test fun fullscreenOpeningFollowsSampledEdge() {
        val times = listOf(0, 22, 56, 91, 135, 169, 225, 271, 327, 400)
        val values = listOf(0, 5, 33, 58, 77, 87, 95, 98, 99, 100)
        times.zip(values).forEach { (ms, percent) ->
            assertEquals(percent / 100f, FullscreenMotion.position(0f, 1f, ms / 400f, 0f), .045f)
        }
    }

    @Test fun interruptedFullscreenResumesAtVisiblePosition() {
        for (from in listOf(.05f,.15f,.35f,.55f,.8f,.99f)) for (to in listOf(0f,1f)) {
            for (v in listOf(-3f,0f,3f)) {
                assertEquals(from, FullscreenMotion.position(from,to,0f,v), 0f)
                assertEquals(to, FullscreenMotion.position(from,to,1f,v), 0f)
                for (i in 0..100) assertTrue(FullscreenMotion.position(from,to,i/100f,v) in 0f..1f)
            }
        }
    }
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

    @Test fun selectingAnEarlierLayerRetracesEveryPartlyOpenedSheet() {
        for (step in 0..1000) {
            val p = step / 1000f
            assertEquals(0f, MotionGeometry.pageEnd(2, 1, p))
            assertEquals(1f, MotionGeometry.pageEnd(1, 1, p))
            assertEquals(p, MotionGeometry.pageEnd(0, 1, p))
            assertEquals(MotionGeometry.mix(p, 0f, .45f), MotionGeometry.mix(0f, p, .55f), .00001f)
        }
    }

    @Test fun leadingIconAndSubtitleStayOutsideTheMovingHeading() {
        for (step in 0..1000) {
            val p = step / 1000f
            val left = MotionGeometry.mix(180f, 64f, p)
            val iconRight = MotionGeometry.mix(80f, 64f, p) + 76f * (1 - p)
            val subtitleTop = MotionGeometry.mix(714f, 541f, p)
            val titleBottom = MotionGeometry.mix(710f, 541f, p)
            assertTrue(iconRight <= left + .001f)
            assertTrue(subtitleTop + .001f >= titleBottom)
        }
    }

    @Test fun locateClampsAtEdgesAndCentersWithoutTheDockOrMiniPlayer() {
        assertEquals(0, MotionGeometry.centeredScroll(0, 122, 1424, 400, 2000))
        assertEquals(549, MotionGeometry.centeredScroll(1000, 122, 1424, 400, 2000))
        assertEquals(2000, MotionGeometry.centeredScroll(2888, 122, 1424, 400, 2000))
        assertEquals(0, MotionGeometry.centeredScroll(80, 122, 1424, 400, -80))
        assertEquals(500, MotionGeometry.centeredScroll(500, 122, 100, 120, 600))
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
