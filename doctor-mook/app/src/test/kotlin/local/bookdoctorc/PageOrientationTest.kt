package local.bookdoctorc

import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
import org.junit.Assert.*
import org.junit.Test

class PageOrientationTest {
    @Test fun rotatedPhoneDoesNotBecomeTablet() {
        // 1200 x 2608 at 480 dpi, including the system's already-rotated configuration.
        for ((w, h) in listOf(400 to 869, 869 to 400, 960 to 599)) {
            val page = PageOrientation.request(minOf(w, h), false)
            assertEquals(SCREEN_ORIENTATION_PORTRAIT, page)
            assertFalse(PageOrientation.returnWide(page, w > h))
        }
    }

    @Test fun windowedPhoneReclaimsPortraitAfterLeavingSplitScreen() {
        assertEquals(SCREEN_ORIENTATION_UNSPECIFIED, PageOrientation.request(320, true))
        assertEquals(SCREEN_ORIENTATION_PORTRAIT, PageOrientation.request(400, false))
    }

    @Test fun tabletsRetainEntryAxisAndSystemRotation() {
        for (width in listOf(600, 800, 940)) {
            val page = PageOrientation.request(width, false)
            assertEquals(SCREEN_ORIENTATION_UNSPECIFIED, page)
            assertTrue(PageOrientation.returnWide(page, true))
            assertFalse(PageOrientation.returnWide(page, false))
        }
        assertEquals(SCREEN_ORIENTATION_UNSPECIFIED, PageOrientation.request(0, false))
    }
}
