package com.wirelessalien.zipxtract

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wirelessalien.zipxtract.activity.MediaPreviewActivity
import com.wirelessalien.zipxtract.activity.MediaPreviewIntent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MediaPreviewHeadingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun headingFollowsTheCenteredPhotoInBothDirectionsBeforeRelease() {
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "photo-heading-${System.nanoTime()}").apply { mkdir() }
        try {
            val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
            val photos = try {
                (1..3).map { index ->
                    File(folder, "photo-$index.png").apply {
                        outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                }
            } finally { bitmap.recycle() }
            val intent = runBlocking { MediaPreviewIntent.create(context, photos.first(), photos) }
            ActivityScenario.launch<MediaPreviewActivity>(intent).use { scenario ->
                lateinit var pager: RecyclerView
                fun heading(photo: Int, dragging: Boolean = false) {
                    val deadline = SystemClock.uptimeMillis() + 5000
                    var snapshot = emptyList<String>()
                    var state = RecyclerView.SCROLL_STATE_IDLE
                    while (SystemClock.uptimeMillis() < deadline) {
                        scenario.onActivity { page ->
                            val views = descendants(page.window.decorView).toList()
                            pager = views.filterIsInstance<RecyclerView>().single()
                            state = pager.scrollState
                            snapshot = views.filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
                        }
                        val expectedState = if (dragging) RecyclerView.SCROLL_STATE_DRAGGING else RecyclerView.SCROLL_STATE_IDLE
                        if ("photo-$photo.png" in snapshot && "$photo / 3" in snapshot && state == expectedState) return
                        SystemClock.sleep(40)
                    }
                    fail("Photo $photo has no matching heading, scroll state $state: $snapshot")
                }
                heading(1)
                val location = IntArray(2)
                var width = 0
                var y = 0f
                scenario.onActivity {
                    pager.getLocationOnScreen(location)
                    width = pager.width
                    y = location[1] + pager.height * .52f
                }
                assertTrue(width > 0)
                fun drag(from: Float, to: Float, during: (move: (Float) -> Unit) -> Unit) {
                    val down = SystemClock.uptimeMillis()
                    fun touch(action: Int, x: Float) {
                        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, location[0] + x * width, y, 0)
                        try {
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
                        } finally { event.recycle() }
                    }
                    touch(MotionEvent.ACTION_DOWN, from)
                    val move: (Float) -> Unit = { x ->
                        SystemClock.sleep(42)
                        touch(MotionEvent.ACTION_MOVE, x)
                    }
                    // RecyclerView starts intercepting after its touch slop is crossed.
                    move(from + (to - from) / 16f)
                    move((from + to) / 2)
                    move(to)
                    try { during(move) } finally {
                        touch(MotionEvent.ACTION_UP, to)
                    }
                }
                drag(.91f, .16f) { move ->
                    heading(2, dragging = true)
                    move(.54f)
                    move(.88f)
                    heading(1, dragging = true)
                    move(.51f)
                    move(.16f)
                    heading(2, dragging = true)
                }
                heading(2)
                drag(.91f, .16f) { heading(3, dragging = true) }
                heading(3)
                drag(.12f, .89f) { heading(2, dragging = true) }
                heading(2)
            }
        } finally { folder.deleteRecursively() }
    }

    private fun descendants(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(descendants(root.getChildAt(index)))
    }
}
