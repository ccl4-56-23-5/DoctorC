package com.wirelessalien.zipxtract

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wirelessalien.zipxtract.activity.MainActivity
import com.wirelessalien.zipxtract.nativeui.DockGeometry
import com.wirelessalien.zipxtract.nativeui.GestureDock
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class Interaction106RegressionTest{
    private val ins=InstrumentationRegistry.getInstrumentation();private val context=ins.targetContext
    private lateinit var folder:File;private var scenario:ActivityScenario<MainActivity>?=null
    @Before fun setup(){
        ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand("appops set ${context.packageName} MANAGE_EXTERNAL_STORAGE allow")).use{it.readBytes()}
        folder=File(context.getExternalFilesDir(null),"interaction106-${System.nanoTime()}").apply{mkdirs()}
    }
    @After fun cleanup(){scenario?.close();folder.deleteRecursively()}
    private fun launch(){
        scenario=ActivityScenario.launch(Intent(context,MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_DIRECTORY).putExtra(MainActivity.EXTRA_DIRECTORY_PATH,folder.path))
        settle()
    }
    private fun settle(){SystemClock.sleep(550);ins.waitForIdleSync()}
    private fun field(a:MainActivity,key:String):Any?=MainActivity::class.java.getDeclaredField(key).apply{isAccessible=true}.get(a)
    private fun row(a:MainActivity)=((a.recycler.findViewHolderForAdapterPosition(1)!!.itemView as ViewGroup).getChildAt(0) as ViewGroup)
    @Test fun independentDockAndSearchUseReferenceRatiosAndSquareArtwork(){
        File(folder,"one.txt").writeText("fixture");launch()
        scenario!!.onActivity{a->
            val host=a.findViewById<View>(R.id.native_dock_host)
            val dock=a.findViewById<GestureDock>(R.id.native_dock)
            val search=a.findViewById<View>(R.id.native_search_dock)
            val metrics=DockGeometry.calculate(host.width,a.resources.displayMetrics.density,a.resources.configuration.fontScale)
            assertEquals(metrics.capsule.width,dock.width)
            assertEquals(metrics.capsule.height,dock.height)
            assertEquals(search.width,search.height);assertEquals(dock.height,search.height)
            assertEquals(metrics.search!!.left,search.left)
            assertTrue(search.left>dock.right)
            val tabs=dock.getChildAt(1) as ViewGroup
            assertEquals(3,tabs.childCount)
            for(i in 0 until tabs.childCount){
                val tab=tabs.getChildAt(i) as ViewGroup;val icon=tab.getChildAt(0) as ImageView
                assertEquals(metrics.selectorWidth,tab.width)
                assertEquals(metrics.selectorInset+i*metrics.selectorWidth,tab.left)
                assertEquals(icon.width,icon.height);assertEquals(ImageView.ScaleType.FIT_CENTER,icon.scaleType)
                assertEquals(1f,tab.scaleX);assertEquals(1f,tab.scaleY)
            }
        }
    }
    @Test fun settingsTracksAllThreeTabsAndRestoresDirectoryAfterRecreation(){
        File(folder,"one.txt").writeText("fixture");launch()
        fun verify(index:Int,page:MainActivity.Page){
            scenario!!.onActivity{a->
                val dock=a.findViewById<GestureDock>(R.id.native_dock)
                val lens=a.findViewById<View>(R.id.native_dock_selector)
                val tabs=dock.getChildAt(1) as ViewGroup
                assertEquals(page,field(a,"page"))
                assertEquals(index,dock.selectedIndex)
                for(i in 0 until tabs.childCount)assertEquals(i==index,tabs.getChildAt(i).isSelected)
                val tab=tabs.getChildAt(index)
                assertEquals(tab.left.toFloat(),lens.x,.01f)
                assertEquals(tab.width,lens.width)
                assertEquals(0f,a.recycler.translationX,.01f)
            }
        }
        fun select(index:Int){
            scenario!!.onActivity{a->
                val tabs=a.findViewById<GestureDock>(R.id.native_dock).getChildAt(1) as ViewGroup
                assertTrue(tabs.getChildAt(index).performClick())
            }
            settle()
        }
        verify(1,MainActivity.Page.DIRECTORY)
        select(2);verify(2,MainActivity.Page.SETTINGS)
        scenario!!.recreate();settle();verify(2,MainActivity.Page.SETTINGS)
        scenario!!.onActivity{it.onBackPressed()};settle();verify(1,MainActivity.Page.DIRECTORY)
        scenario!!.onActivity{assertEquals(folder,field(it,"directory"))}
        select(0);verify(0,MainActivity.Page.ARCHIVES)
        select(2);verify(2,MainActivity.Page.SETTINGS)
        select(2);verify(2,MainActivity.Page.SETTINGS)
        scenario!!.onActivity{it.onBackPressed()};settle();verify(0,MainActivity.Page.ARCHIVES)
        select(1);verify(1,MainActivity.Page.DIRECTORY)
    }
    @Test fun leadingFolderIconEntersAndLongPressRetainsSelection(){
        val child=File(folder,"child").apply{mkdirs()};File(child,"file.txt").writeText("fixture");launch()
        scenario!!.onActivity{row(it).getChildAt(0).performClick()};settle()
        scenario!!.onActivity{a->assertEquals(child,field(a,"directory"));assertTrue((field(a,"selected") as Set<*>).isEmpty());a.onBackPressed()};settle()
        scenario!!.onActivity{a->
            assertEquals(folder,field(a,"directory"));row(a).getChildAt(0).performLongClick()
            assertEquals(setOf(child.path),field(a,"selected"))
        }
    }
    @Test fun leadingArchiveIconViewsArchiveInsteadOfSelecting(){
        val zip=File(folder,"archive.zip")
        ZipOutputStream(zip.outputStream()).use{it.putNextEntry(ZipEntry("fixture.txt"));it.write("fixture".toByteArray());it.closeEntry()}
        launch();scenario!!.onActivity{row(it).getChildAt(0).performClick()};settle()
        // Archive taps open the actions menu first. The icon must not start a selection.
        scenario!!.onActivity { a ->
            assertTrue((field(a,"selected") as Set<*>).isEmpty())
            assertEquals(MainActivity.Page.DIRECTORY,field(a,"page"))
        }
        val deadline = SystemClock.uptimeMillis() + 9000
        var clicked = false
        while (!clicked && SystemClock.uptimeMillis() < deadline) {
            var preview = ins.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("预览")
                ?.firstOrNull { it.isVisibleToUser && it.text?.toString() == "预览" }
            while (preview != null && !preview.isClickable) preview = preview.parent
            clicked = preview?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            if (!clicked) SystemClock.sleep(80)
        }
        assertTrue("archive actions contain Preview", clicked)
        var opened = false
        while (!opened && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(80)
            scenario!!.onActivity { opened = field(it,"page") == MainActivity.Page.ARCHIVE }
        }
        scenario!!.onActivity{a->assertTrue((field(a,"selected") as Set<*>).isEmpty());assertEquals(MainActivity.Page.ARCHIVE,field(a,"page"))}
    }
}
