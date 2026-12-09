package com.wirelessalien.zipxtract

import android.graphics.Rect
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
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
import com.wirelessalien.zipxtract.helper.SafeArchiveEngine
import com.wirelessalien.zipxtract.helper.SafeExtractionEngine
import com.wirelessalien.zipxtract.nativeui.AndroidFolderAccess
import com.wirelessalien.zipxtract.nativeui.FileHandoff
import com.wirelessalien.zipxtract.nativeui.FileManagerKernel
import com.wirelessalien.zipxtract.nativeui.MediaStoreRename
import com.wirelessalien.zipxtract.nativeui.StationFileMove
import com.wirelessalien.zipxtract.nativeui.TransferStation
import com.wirelessalien.zipxtract.privileged.AndroidDataAccess
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.MessageDigest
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

    @Test fun authorizedAndroidDataBrowsesAndPreviewsAnotherPackagesFile() =
        withAndroidDataFixture { files ->
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openAuthorizedFixture(scenario, files)
                tapRow(scenario, files.original.name)
                awaitPreviewBody(files.preview)
                pressBack()
                awaitTitle(scenario, files.directory.name)
            }
        }

    @Test fun authorizedAndroidDataManagesAnotherPackagesFiles() =
        withAndroidDataFixture { files ->
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openAuthorizedFixture(scenario, files)
                awaitRow(scenario, files.original.name)
            }
            val fixture = files.directory
            val download = files.download
            val original = files.original
            val preview = files.preview
            val binary = ByteArray(70_037) { (it * 31 + 17).toByte() }

            val directory = FileManagerKernel.createFolder(AndroidFolderAccess.file(fixture), "app-created")
            shell("test -d '$directory'")
            val rename = MediaStoreRename.renameSingle(context, AndroidFolderAccess.file(original), "renamed.txt")
            assertTrue(rename.message, rename.success)
            val renamed = requireNotNull(rename.locations.single().current)
            assertEquals("renamed.txt", renamed.name)
            shell("test ! -e '$original'")
            assertEquals(preview, shell("cat '$renamed'"))
            val uri = FileHandoff(context).outgoing(AndroidFolderAccess.file(renamed)).uri
            context.contentResolver.openInputStream(uri)!!.use { stream ->
                assertArrayEquals(preview.toByteArray(), stream.readBytes())
            }

            assertTrue(FileManagerKernel.copyOrMove(listOf(renamed.path), download, move = false).isEmpty())
            val exported = File(download, renamed.name)
            assertEquals(preview, exported.readText())
            try {
                FileManagerKernel.copyOrMove(listOf(renamed.path), download, move = true)
                throw AssertionError("An existing destination must not be overwritten")
            } catch (_: IOException) {
                assertEquals(preview, shell("cat '$renamed'"))
                assertEquals(preview, exported.readText())
            }

            val input = File(download, "copied-in.bin").apply { writeBytes(binary) }
            assertTrue(FileManagerKernel.copyOrMove(listOf(input.path), directory, move = false).isEmpty())
            val imported = File(directory, input.name)
            val digest = MessageDigest.getInstance("SHA-256").digest(binary).joinToString("") { "%02x".format(it) }
            assertEquals(digest, shell("sha256sum '$imported'").substringBefore(' '))
            assertEquals(digest, shell("sha256sum '$input'").substringBefore(' '))

            assertTrue(FileManagerKernel.copyOrMove(listOf(imported.path), fixture, move = true).isEmpty())
            val moved = File(fixture, input.name)
            assertEquals(digest, shell("sha256sum '$moved'").substringBefore(' '))
            shell("test ! -e '$imported'")

            val stagedDirectory = FileManagerKernel.createFolder(directory, "station-source")
            assertTrue(FileManagerKernel.copyOrMove(listOf(moved.path), stagedDirectory, move = false).isEmpty())
            assertTrue(TransferStation.stage(listOf(stagedDirectory.path)))
            val staged = TransferStation.items.value.single { it.path == stagedDirectory.path }
            try {
                val request = StationFileMove.prepare(listOf(staged), fixture)
                val transfer = StationFileMove.execute(request, check = {}, progress = {})
                assertEquals(transfer.message(), setOf(stagedDirectory.path), transfer.moved)
                assertTrue(transfer.message(), transfer.recovery.isEmpty())
            } finally {
                TransferStation.remove(staged.id)
            }
            val transferred = File(File(fixture, stagedDirectory.name), input.name)
            shell("test ! -e '$stagedDirectory'")
            assertEquals(digest, shell("sha256sum '$transferred'").substringBefore(' '))

            val archive = SafeArchiveEngine().create(listOf(transferred.path),
                SafeArchiveEngine.Options("TAR_ONLY", "roundtrip", fixture)).archive
            shell("test -s '$archive'")
            val extraction = SafeExtractionEngine()
            assertEquals(listOf(input.name), extraction.list(archive).map { it.name })
            val unpacked = File(extraction.extract(archive, fixture), input.name)
            assertEquals(digest, shell("sha256sum '$unpacked'").substringBefore(' '))

            assertTrue(FileManagerKernel.delete(listOf(moved.path, renamed.path, directory.path)).isEmpty())
            shell("test ! -e '$moved' && test ! -e '$renamed' && test ! -e '$directory'")
        }

    private data class AndroidDataFixture(
        val testPackage: String,
        val directory: File,
        val download: File,
        val original: File,
        val preview: String
    )

    private fun withAndroidDataFixture(test: (AndroidDataFixture) -> Unit) {
        assumeTrue("Run on a disposable device with Shizuku started as ADB shell",
            InstrumentationRegistry.getArguments().getString("fdTestAuthorizedAndroidData") == "true")
        assertEquals("QA must use the standard ADB shell identity", "2000", shell("id -u"))
        shell("appops set --uid ${context.packageName} MANAGE_EXTERNAL_STORAGE allow")
        val testPackage = instrumentation.context.packageName
        val marker = "fd-android-data-${System.nanoTime()}"
        val volume = Environment.getExternalStorageDirectory()
        val directory = File(volume, "Android/data/$testPackage/$marker")
        val download = File(volume, "Download/$marker")
        val original = File(directory, "original.txt")
        val preview = "FileDoctorC Shizuku external storage marker $marker"
        try {
            shell("mkdir -p '$directory' '$download' && printf '%s' '$preview' > '$original'")
            assertFalse("This file must be inaccessible to the ordinary File API", original.canRead())
            test(AndroidDataFixture(testPackage, directory, download, original, preview))
        } finally {
            shell("rm -rf -- '$directory' '$download'")
        }
    }

    private fun openAuthorizedFixture(scenario: ActivityScenario<MainActivity>, files: AndroidDataFixture) {
        onView(allOf(withContentDescription("文件"), isDisplayed())).perform(click())
        tapRow(scenario, "我的手机")
        tapRow(scenario, "Android")
        tapRow(scenario, "data")
        awaitTitle(scenario, "data")
        val authorizationLabel = "授权访问Android/data"
        var requestPermission = false
        await("Shizuku requests permission or exposes the test package") {
            val rows = visibleRows(scenario)
            requestPermission = authorizationLabel in rows &&
                AndroidDataAccess.status() == AndroidDataAccess.Status.NEEDS_PERMISSION
            requestPermission || (AndroidDataAccess.isAvailable() && files.testPackage in rows)
        }
        if (requestPermission) {
            assertFalse("The Shizuku service must require permission", AndroidDataAccess.isAvailable())
            assertFalse("Other apps' folders must remain hidden before permission", files.testPackage in visibleRows(scenario))
            tapRow(scenario, authorizationLabel)
            approveShizuku()
        }
        await("FileDoctorC connects to the authorized Shizuku user service") { AndroidDataAccess.isAvailable() }
        tapRow(scenario, files.testPackage)
        tapRow(scenario, files.directory.name)
    }

    private fun approveShizuku() {
        await("allow FileDoctorC in Shizuku") {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            val button = root?.let(::accessibilityNodes)?.firstOrNull {
                it.packageName == "moe.shizuku.privileged.api" &&
                    it.text?.toString() in setOf("Allow all the time", "始终允许")
            }
            if (button == null) {
                false
            } else {
                val bounds = Rect().also(button::getBoundsInScreen)
                shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
                true
            }
        }
    }

    private fun accessibilityNodes(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(node)
        for (index in 0 until node.childCount) node.getChild(index)?.let { yieldAll(accessibilityNodes(it)) }
    }

    private fun shell(command: String): String {
        val completion = "\nFD_QA_SHELL_OK"
        val (stdout, stdin) = instrumentation.uiAutomation.executeShellCommandRw("/system/bin/sh")
        val response = ParcelFileDescriptor.AutoCloseInputStream(stdout).use { input ->
            ParcelFileDescriptor.AutoCloseOutputStream(stdin).use { output ->
                output.write("$command && printf '\\nFD_QA_SHELL_OK'\n".toByteArray())
            }
            input.readBytes().toString(Charsets.UTF_8)
        }
        check(response.endsWith(completion)) { "ADB shell command failed: $command\n$response" }
        return response.removeSuffix(completion).trimEnd()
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
                    val bounds = Rect()
                    label.isShown && label.getGlobalVisibleRect(bounds) &&
                        bounds.width() * bounds.height() >= label.width * label.height * 0.9f &&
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
