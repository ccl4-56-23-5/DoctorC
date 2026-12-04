package com.wirelessalien.zipxtract

import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.swipeUp
import androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.wirelessalien.zipxtract.activity.DocumentPreviewActivity
import com.wirelessalien.zipxtract.activity.MainActivity
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class AndroidDirectoryNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun fileHubNavigatesToOwnExternalDataAndSharedMedia() {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
            "appops set --uid ${context.packageName} MANAGE_EXTERNAL_STORAGE allow"
        )).use { it.readBytes() }
        val fixtureName = "fd42-storage-${System.nanoTime()}.txt"
        val dataMarker = File(checkNotNull(context.getExternalFilesDir(null)), fixtureName)
        val mediaParent = checkNotNull(context.externalMediaDirs.firstOrNull { it?.isDirectory == true })
        val mediaMarker = File(mediaParent, fixtureName)
        val dataText = "FileDoctorC own external data marker"
        val mediaText = "FileDoctorC shared media marker"
        try {
            dataMarker.writeText(dataText)
            mediaMarker.writeText(mediaText)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                onView(allOf(withContentDescription("文件"), isDisplayed())).perform(click())
                tapRow(scenario, "我的手机")
                tapRow(scenario, "Android")
                awaitTitle(scenario, "Android")
                val entries = visibleRows(scenario)
                assertTrue(entries.containsAll(listOf("data", "media", "obb")))

                tapRow(scenario, "data")
                awaitTitle(scenario, "data")
                val direct = "FileDoctorC 文件夹"
                val own = awaitRow(scenario, direct, context.packageName)
                tapRow(scenario, own)
                if (awaitRow(scenario, fixtureName, "files") == "files") tapRow(scenario, "files")
                tapRow(scenario, fixtureName)
                awaitPreviewBody(dataText)
                pressBack()
                awaitTitle(scenario, "files")
                backToAndroid(scenario)

                tapRow(scenario, "media")
                awaitTitle(scenario, "media")
                tapRow(scenario, mediaParent.name)
                tapRow(scenario, fixtureName)
                awaitPreviewBody(mediaText)
                pressBack()
                awaitTitle(scenario, mediaParent.name)
                backToAndroid(scenario)

                tapRow(scenario, "obb")
                awaitTitle(scenario, "obb")
                await("obb page displays its available state") {
                    var hasRows = false
                    scenario.onActivity { hasRows = (it.recycler.adapter?.itemCount ?: 0) > 1 }
                    hasRows
                }
            }
        } finally {
            dataMarker.delete()
            mediaMarker.delete()
        }
    }

    private fun backToAndroid(scenario: ActivityScenario<MainActivity>) {
        var title = checkNotNull(screenTitle(scenario))
        repeat(3) {
            if (title == "Android") return
            val previous = title
            pressBack()
            await("return to parent of $previous") {
                val current = screenTitle(scenario)
                if (current != null && current != previous) {
                    title = current
                    true
                } else false
            }
        }
        awaitTitle(scenario, "Android")
    }

    private fun tapRow(scenario: ActivityScenario<MainActivity>, label: String) {
        if (label == "我的手机" && label !in visibleRows(scenario)) {
            onView(withId(R.id.native_list)).perform(swipeUp())
        }
        awaitRow(scenario, label)
        onView(allOf(withText(label), isDescendantOfA(withId(R.id.file_row)), isDisplayed())).perform(click())
    }

    private fun awaitRow(scenario: ActivityScenario<MainActivity>, vararg labels: String): String {
        var match: String? = null
        await(labels.joinToString(" or ")) {
            val rows = visibleRows(scenario)
            match = labels.firstOrNull(rows::contains)
            match != null
        }
        return checkNotNull(match)
    }

    private fun visibleRows(scenario: ActivityScenario<MainActivity>): Set<String> {
        var labels = emptySet<String>()
        scenario.onActivity { activity ->
            labels = descendants(activity.recycler).filterIsInstance<TextView>()
                .filter { label ->
                    label.isShown && label.getGlobalVisibleRect(Rect()) &&
                        generateSequence(label.parent as? View) { it.parent as? View }
                            .any { it.id == R.id.file_row }
                }
                .map { it.text.toString() }.toSet()
        }
        return labels
    }

    private fun awaitTitle(scenario: ActivityScenario<MainActivity>, title: String) {
        await("screen title $title") { screenTitle(scenario) == title }
    }

    private fun screenTitle(scenario: ActivityScenario<MainActivity>): String? {
        var title: String? = null
        scenario.onActivity { activity ->
            if (activity.hasWindowFocus()) {
                title = activity.findViewById<TextView>(R.id.native_compact_title)?.text?.toString()
            }
        }
        return title
    }

    private fun awaitPreviewBody(marker: String) {
        val rendered = AtomicReference<String>()
        await("document preview shows the marker bytes") {
            instrumentation.runOnMainSync {
                val active = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<DocumentPreviewActivity>().firstOrNull()
                val webView = active?.window?.decorView?.let { descendants(it).filterIsInstance<WebView>().firstOrNull() }
                webView?.evaluateJavascript("document.body && document.body.innerText", rendered::set)
            }
            rendered.get()?.contains(marker) == true
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun pressBack() = instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        throw AssertionError("Timed out: $description")
    }
}
