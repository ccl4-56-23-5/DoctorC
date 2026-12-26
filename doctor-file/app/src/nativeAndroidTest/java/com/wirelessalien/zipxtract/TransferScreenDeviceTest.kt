package com.wirelessalien.zipxtract

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wirelessalien.zipxtract.activity.MainActivity
import com.wirelessalien.zipxtract.activity.SearchActivity
import com.wirelessalien.zipxtract.lan.LanBatchResult
import com.wirelessalien.zipxtract.lan.LanProgress
import com.wirelessalien.zipxtract.lan.LanTask
import com.wirelessalien.zipxtract.nativeui.MotionDialog
import com.wirelessalien.zipxtract.nativeui.TransferSelection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise real windows and the app's transfer state stream without requiring a second device. */
@RunWith(AndroidJUnit4::class)
class TransferScreenDeviceTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val lan by lazy { (ins.targetContext.applicationContext as App).lan }
    private val sending by lazy { tasks("_sending") }
    private val receiving by lazy { tasks("_receiving") }
    private val send = LanTask("screen-send", "USB 发送到平板", LanProgress("发送中", 42))
    private val receive = LanTask("screen-receive", "接收自手机", LanProgress("接收中", 30))
    private var previousSend: LanTask? = null
    private var previousReceive: LanTask? = null

    @Suppress("UNCHECKED_CAST")
    private fun tasks(field: String): MutableStateFlow<LanTask?> =
        lan.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(lan) as MutableStateFlow<LanTask?>

    @Before fun requireIdle() {
        previousSend = sending.value
        previousReceive = receiving.value
        check(previousSend?.active != true && previousReceive?.active != true)
    }

    @After fun restore() {
        sending.update { if (it?.id == send.id) previousSend else it }
        receiving.update { if (it?.id == receive.id) previousReceive else it }
    }

    private fun <A : Activity> ActivityScenario<A>.currentWindow(): Window {
        lateinit var result: Window
        onActivity { result = it.window }
        return result
    }

    private fun Activity.field(name: String) = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)

    @Test fun browserReceiptSurvivesRecreationAndRestoresToolbar() {
        val intent = Intent(ins.targetContext, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_DIRECTORY)
            .putExtra(MainActivity.EXTRA_DIRECTORY_PATH, ins.targetContext.filesDir.path)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            lateinit var delivered: () -> Unit
            scenario.onActivity { activity ->
                val selected = activity.field("selected") as TransferSelection
                selected.addAll(listOf("/test/a", "/test/b"))
                delivered = requireNotNull(selected.receipt(selected))
                sending.value = send
            }
            scenario.recreate()
            val host = scenario.currentWindow()
            expect(true, host)
            scenario.onActivity { activity ->
                assertEquals(true, activity.field("toolbarSelecting"))
                lan.finishSend(send.id, LanBatchResult(files = 2), delivered)
            }
            expect(false, host)
            scenario.onActivity { activity ->
                assertEquals(emptySet<String>(), activity.field("selected"))
                assertEquals(false, activity.field("toolbarSelecting"))
            }
        }
    }

    @Test fun searchRetriesUntilConfirmedSuccessWithoutClearingLaterChoices() {
        ActivityScenario.launch(SearchActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val selected = activity.field("selected") as TransferSelection
                selected.addAll(listOf("/test/a", "/test/b"))
                val delivered = requireNotNull(selected.receipt(selected))
                val success = LanBatchResult(files = 2)
                sending.value = send
                lan.finishSend("other", success, delivered)
                lan.finishSend(send.id, LanBatchResult(error = "断开"), delivered)
                sending.value = send.copy(cancelling = true)
                lan.finishSend(send.id, success, delivered)
                sending.value = send
                lan.finishSend(send.id, success.copy(countsConfirmed = false), delivered)
                assertEquals(listOf("/test/a", "/test/b"), selected.toList())
                sending.value = send
                selected.remove("/test/b")
                selected.addAll(listOf("/test/b", "/test/c"))
                lan.finishSend(send.id, success, delivered)
                assertEquals(listOf("/test/b", "/test/c"), selected.toList())
            }
            ins.waitForIdleSync()
            scenario.onActivity { activity ->
                val selected = activity.field("selected") as TransferSelection
                val toolbar = activity.field("selectionToolbar") as View
                assertEquals(View.VISIBLE, toolbar.visibility)
                sending.value = send
                lan.finishSend(send.id, LanBatchResult(files = 2), selected.receipt(selected))
            }
            ins.waitForIdleSync()
            scenario.onActivity { activity ->
                assertEquals(emptySet<String>(), activity.field("selected"))
                assertEquals(View.GONE, (activity.field("selectionToolbar") as View).visibility)
            }
        }
    }

    private fun expect(keep: Boolean, vararg windows: Window) {
        ins.waitForIdleSync()
        val flags = BooleanArray(windows.size)
        ins.runOnMainSync {
            windows.forEachIndexed { i, w -> flags[i] = w.attributes.flags and FLAG_KEEP_SCREEN_ON != 0 }
        }
        flags.forEachIndexed { i, flag -> assertEquals("window[$i]", keep, flag) }
    }

    @Test fun overlappingSendReceiveAndTerminalResults() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val host = scenario.currentWindow()
            expect(false, host)
            sending.value = send
            expect(true, host)
            receiving.value = receive
            sending.value = send.finish(LanBatchResult(files = 1))
            expect(true, host)
            receiving.value = receive.finish(LanBatchResult(error = "连接断开"))
            expect(false, host)
            sending.value = send.copy(title = "Wi-Fi 发送到手机")
            expect(true, host)
            ins.runOnMainSync { lan.cancel(send.id) }
            expect(false, host)
            receiving.value = receive.copy(title = "USB 接收自平板")
            expect(true, host)
            receiving.value = receive.finish(LanBatchResult(files = 1))
            expect(false, host)
        }
    }

    @Test fun fullScreenDialogTracksBothExistingAndNewTransfers() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val host = scenario.currentWindow()
            receiving.value = receive
            expect(true, host)
            lateinit var dialog: MotionDialog
            scenario.onActivity { owner ->
                dialog = MotionDialog(owner, R.style.NativeTheme, true).apply {
                    motionContent = View(owner)
                    setContentView(motionContent)
                    show()
                }
            }
            val overlay = requireNotNull(dialog.window)
            try {
                expect(true, host, overlay)
                receiving.value = receive.copy(cancelling = true)
                expect(false, host, overlay)
                sending.value = send
                expect(true, host, overlay)
            } finally {
                ins.runOnMainSync { dialog.dispose() }
            }
            expect(false, overlay)
            expect(true, host)
            sending.value = send.finish(LanBatchResult(files = 1))
            expect(false, host)
        }
    }

    @Test fun stopResumeRecreateAndSearchReflectCurrentTransfer() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val original = scenario.currentWindow()
            sending.value = send
            expect(true, original)
            scenario.moveToState(Lifecycle.State.CREATED)
            expect(false, original)
            scenario.moveToState(Lifecycle.State.RESUMED)
            expect(true, scenario.currentWindow())
            scenario.recreate()
            val replacement = scenario.currentWindow()
            assertNotSame(original, replacement)
            expect(false, original)
            expect(true, replacement)
        }
        ActivityScenario.launch(SearchActivity::class.java).use { scenario ->
            val search = scenario.currentWindow()
            expect(true, search)
            scenario.moveToState(Lifecycle.State.CREATED)
            expect(false, search)
            sending.value = send.finish(LanBatchResult(error = "发送失败"))
            scenario.moveToState(Lifecycle.State.RESUMED)
            expect(false, scenario.currentWindow())
        }
    }

    @Test fun existingWindowRequestIsPreserved() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val host = scenario.currentWindow()
            ins.runOnMainSync { host.addFlags(FLAG_KEEP_SCREEN_ON) }
            try {
                receiving.value = receive
                expect(true, host)
                receiving.value = receive.finish(LanBatchResult(files = 1))
                expect(true, host)
            } finally {
                ins.runOnMainSync { host.clearFlags(FLAG_KEEP_SCREEN_ON) }
            }
        }
    }
}
