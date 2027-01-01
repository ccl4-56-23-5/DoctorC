package com.wirelessalien.zipxtract

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wirelessalien.zipxtract.activity.MainActivity
import com.wirelessalien.zipxtract.nativeui.Art
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Real home/category/dock handlers, with disposable archives and source directories only. */
@RunWith(AndroidJUnit4::class)
class Navigation113Test {
    private val ins=InstrumentationRegistry.getInstrumentation()
    private val context=ins.targetContext
    private val prefs get()=context.getSharedPreferences("native_ui",0)
    private var saved:Map<String,* > = emptyMap<String,Any>()
    private var scenario:ActivityScenario<MainActivity>?=null
    private lateinit var root:File
    private lateinit var archive:File
    @Before fun setup(){
        saved=prefs.all.toMap()
        ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand("appops set ${context.packageName} MANAGE_EXTERNAL_STORAGE allow")).use{it.readBytes()}
        root=File(context.getExternalFilesDir(null),"navigation113-${System.nanoTime()}").apply{mkdirs()}
        File(root,"ordinary.txt").writeText("original file")
        archive=File(root,"navigation.zip")
        ZipOutputStream(archive.outputStream()).use{zip->
            for(name in listOf("folder/inner.txt","top.txt")){
                zip.putNextEntry(ZipEntry(name));zip.write("archive payload".toByteArray());zip.closeEntry()
            }
        }
    }
    @After fun cleanup(){
        scenario?.close();root.deleteRecursively()
        prefs.edit().clear().apply{saved.forEach{(key,value)->when(value){
            is String->putString(key,value);is Boolean->putBoolean(key,value);is Int->putInt(key,value)
            is Long->putLong(key,value);is Float->putFloat(key,value)
            is Set<*>->putStringSet(key,value.filterIsInstance<String>().toSet())
        }}}.commit()
    }
    private fun <T> main(block:()->T):T{
        var result:Result<T>?=null;ins.runOnMainSync{result=runCatching(block)};return result!!.getOrThrow()
    }
    private fun field(a:MainActivity,name:String):Any?=MainActivity::class.java.getDeclaredField(name).apply{isAccessible=true}.get(a)
    private fun invoke(a:MainActivity,name:String,vararg args:Any?){
        val method=MainActivity::class.java.declaredMethods.single{it.name==name&&it.parameterTypes.size==args.size}
        method.isAccessible=true;method.invoke(a,*args)
    }
    private fun await(label:String,condition:()->Boolean){
        val deadline=SystemClock.uptimeMillis()+9000
        while(SystemClock.uptimeMillis()<deadline){if(main{runCatching(condition).getOrDefault(false)})return;SystemClock.sleep(60)}
        fail("Timed out: $label")
    }
    private fun all(root:View):List<View> = buildList{
        fun visit(view:View){add(view);if(view is ViewGroup)for(i in 0 until view.childCount)visit(view.getChildAt(i))};visit(root)
    }
    private fun click(text:String?=null,description:String?=null){
        lateinit var target:View
        await("visible control ${text?:description}"){
            var found:View?=null
            scenario!!.onActivity{a->found=all(a.window.decorView).firstOrNull{it.isShown&&
                (text==null||it is TextView&&it.text.toString()==text)&&
                (description==null||it.contentDescription?.toString()==description)}}
            found?.also{target=it}!=null
        }
        main{
            var clickable=target
            while(!clickable.isClickable)clickable=clickable.parent as? View?:throw AssertionError("Not clickable")
            assertTrue(clickable.performClick())
        }
        SystemClock.sleep(380)
    }
    private fun expect(page:MainActivity.Page){await("page $page"){
        var actual:Any?=null;scenario!!.onActivity{actual=field(it,"page")};actual==page
    }}
    private fun windowText(text: String, click: Boolean = false): Boolean {
        val deadline = SystemClock.uptimeMillis() + 9000
        while (SystemClock.uptimeMillis() < deadline) {
            val node = ins.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)
                ?.firstOrNull { it.isVisibleToUser && it.text?.toString() == text }
            if (node != null) {
                if (!click) return true
                var target: AccessibilityNodeInfo? = node
                while (target != null && !target.isClickable) target = target.parent
                if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
            }
            SystemClock.sleep(80)
        }
        return false
    }
    private fun clickArchivePreview() {
        click("navigation.zip")
        assertTrue("archive popup preview", windowText("预览", click = true))
        expect(MainActivity.Page.ARCHIVE)
    }
    private fun launch(home:Boolean=false){
        val intent=Intent(context,MainActivity::class.java)
        if(!home)intent.setAction(MainActivity.ACTION_OPEN_DIRECTORY).putExtra(MainActivity.EXTRA_DIRECTORY_PATH,root.path)
        scenario=ActivityScenario.launch(intent);expect(if(home)MainActivity.Page.ARCHIVES else MainActivity.Page.DIRECTORY)
    }
    private fun expectRealDirectory(){
        expect(MainActivity.Page.DIRECTORY)
        scenario!!.onActivity{a->assertEquals(root,field(a,"directory"));assertNull(field(a,"archive"))}
        await("real file row"){
            var found=false;scenario!!.onActivity{a->found=all(a.recycler).filterIsInstance<TextView>().any{it.text.toString()=="ordinary.txt"}};found
        }
    }
    private fun assertIcon(view: ImageView, expected: String) {
        // Compare the silhouettes at a fixed size without changing a live view's drawable.
        fun silhouette(source: Drawable): IntArray {
            val drawable = source.constantState!!.newDrawable(view.resources).mutate()
            val bitmap = Bitmap.createBitmap(48,48,Bitmap.Config.ARGB_8888)
            drawable.alpha = 255
            drawable.setBounds(0,0,48,48)
            drawable.draw(Canvas(bitmap))
            val pixels = IntArray(48*48)
            bitmap.getPixels(pixels,0,48,0,0,48,48)
            bitmap.recycle()
            return IntArray(pixels.size) { pixels[it] ushr 24 }
        }
        val reference = silhouette(Art.drawable(view.context,expected))
        val actual = silhouette(view.drawable)
        assertTrue("Empty $expected",reference.sum() > 0)
        // VectorDrawable caches can round the antialiased edges differently after display.
        val difference = reference.indices.sumOf { kotlin.math.abs(reference[it] - actual[it]) }
        assertTrue("Expected $expected, alpha error $difference/${reference.sum()}", difference < reference.sum() / 8)
    }

    @Test fun gridCornerActionsAndSelection() {
        prefs.edit().putBoolean("directory_grid",true).commit()
        File(root,"child").mkdir()
        launch()
        expectRealDirectory()
        fun row(a: MainActivity, name: String) = all(a.recycler).first { view ->
            view.id == R.id.file_row && view.findViewById<TextView>(R.id.file_title)?.text?.toString() == name
        }
        fun corner(a: MainActivity, name: String) = row(a,name).findViewById<ImageButton>(R.id.file_trailing)
        for (name in listOf("child","ordinary.txt")) {
            scenario!!.onActivity { a ->
                val button = corner(a,name)
                assertIcon(button,"gridMore")
                assertTrue(button.performClick())
            }
            assertTrue("Menu for $name", windowText("重命名"))
            ins.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            SystemClock.sleep(380)
        }
        scenario!!.onActivity { assertTrue(row(it,"child").performLongClick()) }
        fun expectButton(description: String, icon: String) {
            await(description) {
                var ok = false
                scenario!!.onActivity { ok = corner(it,"child").contentDescription == description }
                ok
            }
            scenario!!.onActivity { assertIcon(corner(it,"child"),icon) }
        }
        expectButton("取消选择","check")
        scenario!!.onActivity {
            assertIcon(corner(it,"ordinary.txt"),"gridCircle")
            assertTrue(corner(it,"child").performClick())
        }
        expectButton("更多","gridMore")
    }

    @Test fun toolbarAndIndependentGridPreferences() {
        prefs.edit().remove("directory_grid").remove("category_grid").commit()
        File(root, "child").mkdir()
        launch()
        expectRealDirectory()
        fun grid(expected: Boolean) {
            await("grid=$expected") {
                var matched = false
                scenario!!.onActivity {
                    val manager = it.recycler.layoutManager as? androidx.recyclerview.widget.GridLayoutManager
                    matched = if (expected) manager?.spanCount == 3 else manager == null
                }
                matched
            }
            scenario!!.onActivity { a ->
                val button = (field(a,"toolbarButtons") as List<*>)[1] as ViewGroup
                assertEquals(if (expected) "九宫格" else "列表",ViewCompat.getStateDescription(button))
                assertEquals(if (expected) "切换到列表" else "切换到九宫格",button.contentDescription)
                assertIcon(all(button).filterIsInstance<ImageView>().single(),if (expected) "grid" else "list")
            }
        }
        grid(false)
        scenario!!.onActivity {
            val labels = (field(it,"toolbarButtons") as List<*>).map { b -> (b as View).contentDescription.toString() }
            assertEquals(listOf(context.getString(R.string.bookmarks),"切换到九宫格","排序","更多选项"),labels)
        }
        click(description="切换到九宫格")
        grid(true)
        click("child")
        grid(true)
        click(description="返回")
        expectRealDirectory()
        grid(true)
        scenario!!.onActivity { invoke(it,"openCategory","文档") }
        grid(true)
        click(description="切换到列表")
        for (name in listOf("图片","视频","音乐","安装包","压缩包","文档")) {
            scenario!!.onActivity { invoke(it,"openCategory",name) }
            grid(false)
        }
        scenario!!.onActivity { it.openDirectory(root) }
        expectRealDirectory()
        grid(true)
        scenario!!.recreate()
        expectRealDirectory()
        grid(true)
        click(description="切换到列表")
        grid(false)
    }
    @Test fun homeExtractPickerCannotHijackFileTab(){
        launch(true);click("解压文件");expect(MainActivity.Page.CATEGORY)
        click(description="文件");expect(MainActivity.Page.HUB)
        repeat(3){click(description="压缩");expect(MainActivity.Page.ARCHIVES);click(description="文件");expect(MainActivity.Page.HUB)}
    }
    @Test fun extractionPickerPreservesLastRealDirectoryAcrossRepeatedTabSwitches(){
        launch();click(description="压缩");expect(MainActivity.Page.ARCHIVES)
        repeat(3){
            click("解压文件");expect(MainActivity.Page.CATEGORY)
            click(description="文件");expectRealDirectory()
            click(description="压缩");expect(MainActivity.Page.ARCHIVES)
        }
    }
    @Test fun previewBackAndTabChangesStayInRealFileBrowser(){
        launch();clickArchivePreview()
        click("folder")
        await("inner archive folder"){
            var prefix:Any?=null;scenario!!.onActivity{prefix=field(it,"archivePrefix")};prefix=="folder/"
        }
        scenario!!.onActivity{it.onBackPressed()};expect(MainActivity.Page.ARCHIVE)
        scenario!!.onActivity{it.onBackPressed()};expectRealDirectory()
        click(description="压缩");click(description="文件");expectRealDirectory()
    }
    @Test fun previewsOpenedFromArchivePickerCannotReplaceTheFileBrowser(){
        launch(true);click("解压文件");expect(MainActivity.Page.CATEGORY)
        scenario!!.onActivity{invoke(it,"openArchive",archive,null,false)};expect(MainActivity.Page.ARCHIVE)
        scenario!!.onActivity{invoke(it,"switchTab",0)};expect(MainActivity.Page.ARCHIVES)
        click(description="文件");expect(MainActivity.Page.HUB)
        scenario!!.onActivity{assertNull(field(it,"archive"));assertTrue((field(it,"entries") as List<*>).isEmpty())}
    }
    @Test fun changingTabsDuringArchiveReadCannotReopenAnOldPreview(){
        val large=File(root,"many.zip")
        ZipOutputStream(large.outputStream()).use{zip->repeat(5000){i->zip.putNextEntry(ZipEntry("folder/item-$i.txt"));zip.write(i);zip.closeEntry()}}
        launch()
        scenario!!.onActivity{invoke(it,"openArchive",large,null,false)}
        SystemClock.sleep(15)
        scenario!!.onActivity{invoke(it,"switchTab",0);invoke(it,"switchTab",1)}
        expectRealDirectory();SystemClock.sleep(450);expectRealDirectory()
    }
    @Test fun recreatingPreviewRestoresARecoverableSourcePage(){
        launch();clickArchivePreview()
        scenario!!.recreate();expectRealDirectory()
        click(description="压缩");click(description="文件");expectRealDirectory()
    }
    @Test fun anOldPreviewOriginCannotRestoreAnArchiveWithoutItsFile(){
        launch();clickArchivePreview()
        // A notification/intent may open an output directory while the preview is still live.
        scenario!!.onActivity{it.openDirectory(root)};expect(MainActivity.Page.DIRECTORY)
        click(description="压缩");click(description="文件");expectRealDirectory()
        scenario!!.onActivity{it.openDirectory(android.os.Environment.getExternalStorageDirectory())}
        expect(MainActivity.Page.DIRECTORY)
        scenario!!.onActivity{it.onBackPressed()};expect(MainActivity.Page.HUB)
        click(description="压缩");click(description="文件");expect(MainActivity.Page.HUB)
    }
    @Test fun homeDisplaysSavedBookmarkAndHidesTheSectionWhenEmpty() {
        prefs.edit().remove("directory_bookmarks").commit()
        launch(true)
        await("home storage") {
            var titles = emptyList<String>()
            scenario!!.onActivity { titles = all(it.recycler).filterIsInstance<TextView>().map { row -> row.text.toString() } }
            assertFalse(titles.contains("书签路径"))
            titles.contains("内部存储")
        }
        prefs.edit().putStringSet("directory_bookmarks", setOf(root.path)).commit()
        scenario!!.onActivity { invoke(it, "loadPage") }
        click(root.name)
        expectRealDirectory()
    }
    @Test fun returningFromChildDirectoryRestoresTheParentRowAndOffset() {
        repeat(40) { File(root, "dir-%02d".format(it)).mkdir() }
        launch()
        val child = File(root, "dir-22")
        scenario!!.onActivity { activity ->
            val layout = activity.recycler.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
            layout.scrollToPositionWithOffset(23, -32)
        }
        var before = Pair(-1, 0)
        await("the parent is scrolled to the child") {
            scenario!!.onActivity { activity ->
                val layout = activity.recycler.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
                val first = layout.findFirstVisibleItemPosition()
                before = first to (layout.findViewByPosition(first)?.top ?: 0)
            }
            before.first == 23
        }
        click(child.name)
        expect(MainActivity.Page.DIRECTORY)
        await("inside the child directory") {
            var current: Any? = null
            scenario!!.onActivity { current = field(it, "directory") }
            current == child
        }
        click(description = "返回")
        await("the exact parent viewport") {
            var restored = false
            scenario!!.onActivity { activity ->
                val layout = activity.recycler.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
                val first = layout.findFirstVisibleItemPosition()
                restored = field(activity, "directory") == root && first == before.first &&
                    (layout.findViewByPosition(first)?.top ?: 0) == before.second
            }
            restored
        }
    }

    @Test fun movingUsesTheSameDirectoryBrowserAndProgressPipeline() {
        val destination = File(root, "move-target").apply { mkdir() }
        val source = File(root, "ordinary.txt")
        launch()
        scenario!!.onActivity { activity ->
            val title = all(activity.recycler).filterIsInstance<TextView>().first { it.text == source.name }
            var row: View = title
            while (row.id != R.id.file_row) row = row.parent as View
            assertTrue(row.performLongClick())
        }
        click(description = "移动")
        expect(MainActivity.Page.DIRECTORY)
        click(destination.name)
        click(description = "移动到此处")
        await("moving completed inside the ordinary directory browser") {
            !source.exists() && File(destination, source.name).takeIf(File::isFile)?.readText() == "original file"
        }
        expect(MainActivity.Page.DIRECTORY)
    }
    @Test fun homeBookmarkUsesAnEditableNameAndStillOpensItsSavedPath() {
        prefs.edit().putStringSet("directory_bookmarks", setOf(root.path)).commit()
        launch(true)
        val rename = context.getString(R.string.bookmark_rename)
        val save = context.getString(R.string.bookmark_save)
        val alias = "验收书签"
        fun editName(label: String, name: String) {
            click(description = context.getString(R.string.bookmark_options, label))
            assertTrue(windowText(rename, click = true))
            androidx.test.espresso.Espresso.onView(
                androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom(android.widget.EditText::class.java)
            ).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .perform(androidx.test.espresso.action.ViewActions.replaceText(name))
            assertTrue(windowText(save, click = true))
        }
        editName(root.name, "  $alias  ")
        assertTrue(windowText(alias))
        scenario!!.recreate()
        assertTrue(windowText(alias))
        click(alias)
        expectRealDirectory()
        click(description = "压缩")
        expect(MainActivity.Page.ARCHIVES)
        editName(alias, "")
        assertTrue(windowText(root.name))
    }

    @Test fun bookmarkNamesFollowDirectoryPathRemappingIncludingSwaps() {
        val first = File(root, "first").path
        val second = File(root, "second").path
        val child = File(first, "nested").path
        val store = com.wirelessalien.zipxtract.nativeui.DirectoryBookmarks(prefs)
        for ((path, name) in listOf(first to "甲", second to "乙", child to "子目录")) {
            store.setSaved(path, true)
            store.setName(path, name)
        }
        val editor = prefs.edit()
        val movedChild = File(second, "nested").path
        store.remap(editor) { path ->
            when (path) {
                first -> second
                second -> first
                child -> movedChild
                else -> path
            }
        }
        editor.commit()
        assertEquals("甲", store.name(second))
        assertEquals("乙", store.name(first))
        assertEquals("子目录", store.name(movedChild))
        assertFalse(store.contains(child))
        assertNull(store.name(child))
        store.setSaved(second, false)
        store.setSaved(second, true)
        assertNull(store.name(second))
    }
    @Test fun chineseNamesNumericRunsAndCase() {
        val names = listOf("张", "B10", "b2", "阿", "Apple")
        val sorted = names.sortedWith(com.wirelessalien.zipxtract.nativeui.browserOrder())
        assertTrue(sorted.indexOf("阿") < sorted.indexOf("张"))
        assertTrue(sorted.indexOf("b2") < sorted.indexOf("B10"))
        assertTrue(sorted.indexOf("Apple") < sorted.indexOf("b2"))
    }

    @Test fun singleDeleteCancelKeepsNormalBrowsing() {
        launch()
        expectRealDirectory()
        scenario!!.onActivity { a ->
            val text = all(a.recycler).filterIsInstance<TextView>().first { it.text.toString() == "ordinary.txt" }
            var row: View = text
            while (row.id != R.id.file_row) row = row.parent as View
            assertTrue(row.findViewById<View>(R.id.file_trailing).performClick())
        }
        assertTrue(windowText("删除", click = true))
        assertTrue(windowText("取消", click = true))
        SystemClock.sleep(500)
        scenario!!.onActivity { a -> assertTrue((field(a,"selected") as Set<*>).isEmpty()) }
        assertEquals("original file", File(root,"ordinary.txt").readText())
        click("navigation.zip")
        assertTrue(windowText("智能解压"))
    }

    @Test fun archiveMenuOpensTextAndCanExtractFromPreviewToCurrentPath() {
        launch()
        click("navigation.zip")
        assertTrue(windowText("解压到当前路径"))
        assertTrue(windowText("智能解压"))
        SystemClock.sleep(120)
        scenario!!.onActivity { activity ->
            val title = all(activity.window.decorView).filterIsInstance<TextView>()
                .first { it.text.toString() == "navigation.zip" && it.isShown }
            var row: View = title
            while (row.id != R.id.file_row) row = row.parent as View
            assertEquals(1f, row.alpha, 0f)
        }
        assertTrue(windowText("预览", click = true))
        expect(MainActivity.Page.ARCHIVE)
        click("top.txt")
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val visible = java.util.concurrent.atomic.AtomicBoolean()
            await("archive text in document viewer") {
                android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .flatMap(::all).filterIsInstance<android.webkit.WebView>()
                    .firstOrNull { it.isShown && it.hasWindowFocus() }
                    ?.evaluateJavascript("document.body.innerText") { text ->
                        if (text?.contains("archive payload") == true) visible.set(true)
                    }
                visible.get()
            }
        } else assertTrue(windowText("archive payload"))
        ins.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        SystemClock.sleep(380)
        click(description = "全部解压")
        assertTrue(windowText("解压到当前路径", click = true))
        await("direct extraction") {
            archive.isFile && File(root, "folder/inner.txt").isFile && File(root, "top.txt").isFile
        }
        assertFalse(File(root, "navigation").exists())
    }
}
