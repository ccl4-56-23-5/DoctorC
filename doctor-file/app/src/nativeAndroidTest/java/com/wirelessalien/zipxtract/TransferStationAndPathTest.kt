package com.wirelessalien.zipxtract

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.PointF
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.wirelessalien.zipxtract.activity.DocumentPreviewActivity
import com.wirelessalien.zipxtract.activity.MainActivity
import com.wirelessalien.zipxtract.activity.SearchActivity
import com.wirelessalien.zipxtract.nativeui.TransferStation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TransferStationAndPathTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val publishedDownloads = mutableListOf<Uri>()
    private val preferences by lazy { context.getSharedPreferences("native_ui", Context.MODE_PRIVATE) }
    private var sortBefore: String? = null
    private var descendingBefore: Boolean? = null
    private lateinit var fixture: File
    private var downTime = 0L
    private var pointer: PointF? = null

    @Before fun prepare() {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
            "appops set ${context.packageName} MANAGE_EXTERNAL_STORAGE allow"
        )).use { it.readBytes() }
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        fixture = File(downloads, "fd42-${System.nanoTime()}")
        check(fixture.mkdirs())
        sortBefore = preferences.getString("sort", null)
        descendingBefore = preferences.getBoolean("descending", false).takeIf { preferences.contains("descending") }
        preferences.edit().putString("sort", "name").putBoolean("descending", false).commit()
    }

    @After fun cleanup() {
        pointer?.let { runCatching { input(MotionEvent.ACTION_CANCEL, it) } }
        publishedDownloads.forEach { uri -> context.contentResolver.delete(uri, null, null) }
        if (::fixture.isInitialized) {
            val prefix = fixture.path + File.separator
            TransferStation.items.value.filter { it.path.startsWith(prefix) }.forEach {
                TransferStation.remove(it.id)
            }
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            check(fixture.canonicalFile.parentFile == downloads.canonicalFile && fixture.name.startsWith("fd42-"))
            fixture.deleteRecursively()
            val editor = preferences.edit().putString("sort", sortBefore)
            descendingBefore?.let { editor.putBoolean("descending", it) } ?: editor.remove("descending")
            editor.commit()
        }
    }

    @Test fun directoryOutsideTapsDismissWithoutOpeningRowsOrToolbar() {
        val child = File(fixture, "child-folder").apply { check(mkdir()) }
        File(child, "child-marker.txt").writeText("child marker")
        File(fixture, "outside-file.txt").writeText("outside file")
        stageFile()
        launchDirectory(fixture).use {
            await("file and directory rows") {
                filePoint("outside-file.txt") != null && filePoint(child.name) != null
            }
            openStation()
            val documentPoint = checkNotNull(filePoint("outside-file.txt"))
            tap(documentPoint)
            assertStationDismissed(MainActivity::class.java)
            tap(documentPoint)
            await("document opens on the second tap") { currentActivity() is DocumentPreviewActivity }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("return to directory") { filePoint(child.name) != null }

            openStation()
            val childPoint = checkNotNull(filePoint(child.name))
            tap(childPoint)
            assertStationDismissed(MainActivity::class.java)
            assertTrue(filePoint(child.name) != null)
            assertNull(filePoint("child-marker.txt"))
            tap(childPoint)
            await("child directory opens on the second tap") { filePoint("child-marker.txt") != null }

            openStation()
            val back = controlPoint("返回")
            tap(back)
            assertStationDismissed(MainActivity::class.java)
            assertTrue(filePoint("child-marker.txt") != null)
            tap(back)
            await("toolbar back works on the second tap") { filePoint(child.name) != null }

            openStation()
            tap(controlPoint("搜索"))
            assertStationDismissed(MainActivity::class.java)
            assertTrue(filePoint(child.name) != null)
        }
    }

    @Test fun searchOutsideTapsDismissWithoutOpeningResultOrLeavingSearch() {
        val result = File(fixture, "outside-search-hit.txt").apply { writeText("search result") }
        stageFile()
        launchSearch(result.name).use { scenario ->
            await("search result visible") { filePoint(result.name) != null }
            openStation()
            val resultPoint = checkNotNull(filePoint(result.name))
            tap(resultPoint)
            assertStationDismissed(SearchActivity::class.java)
            tap(resultPoint)
            await("search result opens on the second tap") { currentActivity() is DocumentPreviewActivity }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("return to search") { filePoint(result.name) != null }

            openStation()
            val back = controlPoint("返回")
            tap(back)
            assertStationDismissed(SearchActivity::class.java)
            assertTrue(filePoint(result.name) != null)
            tap(back)
            await("search back works on the second tap") { scenario.state == Lifecycle.State.DESTROYED }
        }
    }

    @Test fun transparentStationCornerCountsAsOutside() {
        File(fixture, "outside-file.txt").writeText("outside file")
        stageFile()
        launchDirectory(fixture).use {
            await("directory is visible") { filePoint("outside-file.txt") != null }
            openStation()
            val origin = checkNotNull(activityUi { activity ->
                val handle = views(activity.window.decorView).first {
                    it.contentDescription?.toString() == "中转站，1项"
                }
                val panel = handle.parent as View
                val location = IntArray(2).also(panel::getLocationOnScreen)
                PointF(location[0].toFloat(), location[1].toFloat())
            })
            // Just inside the layout rectangle but outside the drawn top-left corner.
            tap(PointF(origin.x + 2, origin.y + 2))
            assertStationDismissed(MainActivity::class.java)
            assertTrue(filePoint("outside-file.txt") != null)
        }
    }

    @Test fun compactBreadcrumbKeepsItsScrollPositionWhileExtendingSelection() =
        checkBreadcrumbDuringSelection(compact = true)

    @Test fun expandedBreadcrumbKeepsItsScrollPositionWhileExtendingSelection() =
        checkBreadcrumbDuringSelection(compact = false)

    @Test fun skippingStationConflictsStillMovesFilesWithUniqueNames() =
        checkStationConflict(overwrite = false)

    @Test fun overwritingStationConflictsAlsoMovesFilesWithUniqueNames() =
        checkStationConflict(overwrite = true)

    @Test fun directoryRenameUsesFilenamePromptForOneSelectionAndRulesForTwo() =
        checkRenameModes(search = false)

    @Test fun searchRenameUsesFilenamePromptForOneSelectionAndRulesForTwo() =
        checkRenameModes(search = true)

    private fun checkRenameModes(search: Boolean) {
        assumeTrue("WindowInspector-based dialogs require Android 29+", Build.VERSION.SDK_INT >= 29)
        val original = publishDownload("rename-one.txt", "first file")
        val second = publishDownload("rename-two.txt", "second file")
        val renamed = File(fixture, "rename-one-updated.log")
        val originalModified = original.lastModified()
        val scenario = if (search) launchSearch("rename-") else launchDirectory(fixture)
        scenario.use {
            await("rename candidates visible") { filePoint(original.name) != null && filePoint(second.name) != null }
            longTap(checkNotNull(filePoint(original.name)))
            await("single-file rename action") { controlPointOrNull("重命名") != null }
            tap(controlPoint("重命名"))

            await("focused single-file rename dialog") {
                focusedModal { root -> renameField(root)?.text?.toString() } != null
            }
            val enteredName = focusedModal { root ->
                renameField(root)?.let { field ->
                    val prefilled = field.text.toString()
                    field.setText(renamed.name)
                    prefilled
                }
            }
            assertEquals(original.name, enteredName)

            var savePoint: PointF? = null
            await("visible Save button in the focused rename dialog") {
                val current = focusedModal { root ->
                    views(root).filterIsInstance<TextView>().firstOrNull {
                        it.text.toString() == "保存" && it.isShown && it.isClickable &&
                            it.getGlobalVisibleRect(Rect())
                    }?.let { screenPoint(it, .5f) }
                }
                val settled = current != null && current == savePoint
                savePoint = current
                settled
            }
            tap(checkNotNull(savePoint))
            await("the rename prompt closes after Save") { focusedModal { renameField(it) } == null }
            await("renamed file exists on disk") { renamed.isFile }
            await("old filename is removed from disk") { !original.exists() }
            assertEquals("first file", renamed.readText())
            assertEquals(originalModified, renamed.lastModified())
            await("renamed file is visible") { filePoint(renamed.name) != null }
            await("rename clears the previous selection") {
                currentActivity() != null && controlPointOrNull("重命名") == null
            }

            longTap(checkNotNull(filePoint(renamed.name)))
            await("first file selected") { controlPointOrNull("重命名") != null }
            tap(checkNotNull(filePoint(second.name)))
            await("multi-file rename action") { controlPointOrNull("批量重命名") != null }
            tap(controlPoint("批量重命名"))
            await("focused batch-rule dialog") {
                focusedModal { root -> views(root).any { it.tag == "batch_rename_panel" } } == true
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        }
    }

    private fun publishDownload(name: String, text: String): File {
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/${fixture.name}/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        publishedDownloads += uri
        checkNotNull(resolver.openOutputStream(uri, "w")).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        val columns = mutableListOf(
            MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING
        )
        if (Build.VERSION.SDK_INT >= 30) columns += MediaStore.MediaColumns.IS_TRASHED
        checkNotNull(resolver.query(uri, columns.toTypedArray(), null, null, null)).use { cursor ->
            assertTrue("published download row missing", cursor.moveToFirst())
            val file = File(cursor.getString(0))
            assertEquals("provider changed the fixture's display name", name, cursor.getString(1))
            assertEquals("fixture is still pending", 0, cursor.getInt(2))
            if (Build.VERSION.SDK_INT >= 30) assertEquals("fixture is in the trash", 0, cursor.getInt(3))
            assertEquals(File(fixture, name).canonicalPath, file.canonicalPath)
            assertEquals(text, file.readText())
            return file
        }
    }

    private fun renameField(root: View): EditText? = views(root).filterIsInstance<EditText>().firstOrNull {
        it.hint?.toString() == "名称" && it.isShown && it.getGlobalVisibleRect(Rect())
    }

    private fun <T : Any> focusedModal(action: (View) -> T?): T? {
        var result: T? = null
        instrumentation.runOnMainSync {
            result = WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull { view ->
                if (!view.isAttachedToWindow || !view.isShown || !view.hasWindowFocus()) null
                else view.findViewById<View>(R.id.native_modal_host)?.let(action)
            }
        }
        return result
    }

    private fun checkStationConflict(overwrite: Boolean) {
        val source = File(fixture, "source").apply { check(mkdir()) }
        val destination = File(fixture, "destination").apply { check(mkdir()) }
        val child = File(destination, "drop-here").apply { check(mkdir()) }
        val conflictingSource = File(source, "colliding.txt").apply { writeText("new content") }
        val uniqueSource = File(source, "unique.txt").apply { writeText("unique content") }
        val conflictingTarget = File(destination, conflictingSource.name).apply { writeText("existing content") }
        val uniqueTarget = File(destination, uniqueSource.name)
        assertTrue(TransferStation.stage(listOf(conflictingSource.path, uniqueSource.path)))
        launchDirectory(destination).use {
            await("destination directory visible") { filePoint(child.name) != null }
            openStation(count = 2)
            onView(withText("全选")).perform(click())
            val selectedCard = "${uniqueSource.name}，已选中，长按拖出"
            await("selected station card") { controlPointOrNull(selectedCard) != null }
            drag(controlPoint(selectedCard), checkNotNull(filePoint(child.name)))

            await("conflict decision after background preparation") {
                focusedModal { root -> views(root).filterIsInstance<TextView>().any {
                    it.isShown && it.text.toString() == "覆盖同名项目"
                } } == true
            }
            val overwriteChoice = onView(withText("覆盖同名项目"))
            val skipChoice = onView(withText("跳过同名项目"))
            overwriteChoice.check(matches(isDisplayed()))
            skipChoice.check(matches(isDisplayed()))
            assertEquals("existing content", conflictingTarget.readText())
            assertTrue(conflictingSource.exists())
            assertTrue(uniqueSource.exists())
            assertFalse(uniqueTarget.exists())

            (if (overwrite) overwriteChoice else skipChoice).perform(click())
            await("unique file moved and its station reference removed") {
                uniqueTarget.exists() && !uniqueSource.exists() &&
                    TransferStation.items.value.none { it.path == uniqueSource.path }
            }
            assertEquals("unique content", uniqueTarget.readText())
            assertFalse(File(child, uniqueSource.name).exists())
            if (overwrite) {
                assertEquals("new content", conflictingTarget.readText())
                assertFalse(conflictingSource.exists())
                assertTrue(TransferStation.items.value.none { it.path == conflictingSource.path })
            } else {
                assertEquals("existing content", conflictingTarget.readText())
                assertEquals("new content", conflictingSource.readText())
                assertTrue(TransferStation.items.value.any { it.path == conflictingSource.path && it.job == null })
            }
        }
    }

    private fun checkBreadcrumbDuringSelection(compact: Boolean) {
        val parent = File(fixture, "parent-" + "directory-segment-".repeat(5)).apply { check(mkdir()) }
        val folder = File(parent, "current-" + "directory-segment-".repeat(5)).apply { check(mkdir()) }
        val files = (0 until 20).map { index ->
            val suffix = index.toString().padStart(2, '0')
            File(folder, "selection-$suffix.txt").apply { writeText("fixture $index") }
        }
        launchDirectory(folder).use { scenario ->
            await("directory loaded") { filePoint(files[0].name) != null }
            if (compact) scenario.onActivity {
                (it.recycler.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(3, 0)
            }
            lateinit var breadcrumb: HorizontalScrollView
            var scrollOffset = 0
            await("visible breadcrumb with horizontal overflow") {
                var visible = false
                scenario.onActivity { activity ->
                    val candidate = currentBreadcrumb(activity, compact)
                    if (candidate != null && candidate.scrollX > 6) {
                        breadcrumb = candidate
                        scrollOffset = candidate.scrollX / 2
                        candidate.scrollTo(scrollOffset, 0)
                        visible = true
                    }
                }
                visible
            }
            val anchorIndex = if (compact) 5 else 0
            fun rowAt(offset: Int) = checkNotNull(filePoint(files[anchorIndex + offset].name))
            fun assertPathAndCount(count: Int) {
                await("selection count $count") { visibleText("已选 $count 项") }
                scenario.onActivity {
                    assertSame("breadcrumb was replaced during selection", breadcrumb, currentBreadcrumb(it, compact))
                    assertEquals("breadcrumb scroll moved during selection", scrollOffset, breadcrumb.scrollX)
                }
            }
            input(MotionEvent.ACTION_DOWN, rowAt(0))
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 180L)
            assertPathAndCount(1)
            input(MotionEvent.ACTION_MOVE, rowAt(1))
            assertPathAndCount(2)
            input(MotionEvent.ACTION_MOVE, rowAt(3))
            assertPathAndCount(4)
            input(MotionEvent.ACTION_MOVE, rowAt(1))
            assertPathAndCount(2)
            input(MotionEvent.ACTION_UP, rowAt(1))
            assertPathAndCount(2)
        }
    }

    private fun currentBreadcrumb(activity: MainActivity, compact: Boolean): HorizontalScrollView? {
        val headerPath = activity.recycler.layoutManager?.findViewByPosition(0)
            ?.findViewById<HorizontalScrollView>(R.id.native_breadcrumbs)
        val path = if (compact) {
            views(activity.window.decorView).filterIsInstance<HorizontalScrollView>().firstOrNull {
                it.id == R.id.native_breadcrumbs && it !== headerPath
            }
        } else headerPath
        return path?.takeIf { it.isShown && it.alpha > .95f && it.getGlobalVisibleRect(Rect()) }
    }

    private fun launchDirectory(folder: File): ActivityScenario<MainActivity> =
        ActivityScenario.launch(Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_DIRECTORY)
            .putExtra(MainActivity.EXTRA_DIRECTORY_PATH, folder.path))

    private fun launchSearch(query: String): ActivityScenario<SearchActivity> {
        val intent = Intent(context, SearchActivity::class.java)
            .putStringArrayListExtra(SearchActivity.EXTRA_ROOTS, arrayListOf(fixture.path))
            .putExtra(SearchActivity.EXTRA_DIRECTORY, fixture.path)
            .putExtra(SearchActivity.EXTRA_QUERY, query)
        return ActivityScenario.launch<SearchActivity>(intent).also { scenario ->
            scenario.onActivity { activity ->
                val searchField = checkNotNull(
                    activity.window.decorView.findViewWithTag<EditText>("native_search_field"))
                searchField.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            }
        }
    }

    private fun stageFile() {
        val file = File(fixture, "staged.txt").apply { writeText("staged file") }
        assertTrue(TransferStation.stage(listOf(file.path)))
    }

    private fun openStation(count: Int = 1) {
        val handle = "中转站，${count}项"
        await("collapsed station handle") { controlPointOrNull(handle) != null }
        tap(controlPoint(handle))
        await("expanded station") { visibleText("清空") }
        SystemClock.sleep(260)
    }

    private fun assertStationDismissed(expectedActivity: Class<out Activity>) {
        await("station closes without changing activity") {
            expectedActivity.isInstance(currentActivity()) &&
                !visibleText("清空") && controlPointOrNull("中转站，1项") != null
        }
    }

    private fun controlPoint(description: String) =
        checkNotNull(controlPointOrNull(description)) { "Control missing: $description" }

    private fun controlPointOrNull(description: String): PointF? = activityUi { activity ->
        views(activity.window.decorView).firstOrNull {
            it.isShown && it.contentDescription?.toString() == description && it.width > 0
        }?.let { screenPoint(it, .5f) }
    }

    private fun filePoint(name: String): PointF? = activityUi { activity ->
        views(activity.window.decorView).filterIsInstance<TextView>().filter {
            it.isShown && it.text.toString() == name && it.height > 0
        }.firstNotNullOfOrNull { label ->
            var row: View = label
            while (row.parent is View && row.parent !is RecyclerView) row = row.parent as View
            if (row.parent is RecyclerView && row.getGlobalVisibleRect(Rect())) screenPoint(row, .2f) else null
        }
    }

    private fun visibleText(label: String): Boolean = activityUi { activity ->
        views(activity.window.decorView).filterIsInstance<TextView>().any {
            it.isShown && it.alpha > 0f && it.text.toString() == label
        }
    } == true

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(views(root.getChildAt(index)))
    }

    private fun currentActivity(): Activity? = activityUi { it }

    private fun <T> activityUi(action: (Activity) -> T): T? {
        var result: T? = null
        instrumentation.runOnMainSync {
            result = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .firstOrNull { it.hasWindowFocus() }?.let(action)
        }
        return result
    }

    private fun screenPoint(view: View, horizontalFraction: Float): PointF {
        val location = IntArray(2).also(view::getLocationOnScreen)
        return PointF(location[0] + view.width * horizontalFraction, location[1] + view.height * .5f)
    }

    private fun tap(point: PointF) {
        input(MotionEvent.ACTION_DOWN, point)
        input(MotionEvent.ACTION_UP, point)
    }

    private fun longTap(point: PointF) {
        input(MotionEvent.ACTION_DOWN, point)
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 180L)
        input(MotionEvent.ACTION_UP, point)
    }

    private fun drag(from: PointF, to: PointF) {
        input(MotionEvent.ACTION_DOWN, from)
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 180L)
        for (step in 1..12) {
            val progress = step / 12f
            input(MotionEvent.ACTION_MOVE, PointF(
                from.x + (to.x - from.x) * progress,
                from.y + (to.y - from.y) * progress
            ))
            SystemClock.sleep(16)
        }
        input(MotionEvent.ACTION_UP, to)
    }

    private fun input(action: Int, point: PointF) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val event = MotionEvent.obtain(downTime, now, action, point.x, point.y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            check(instrumentation.uiAutomation.injectInputEvent(event, true)) { "Touch rejected: $action" }
        } finally {
            event.recycle()
        }
        pointer = if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) null else point
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(40)
        }
        throw AssertionError("Timed out: $description")
    }
}
