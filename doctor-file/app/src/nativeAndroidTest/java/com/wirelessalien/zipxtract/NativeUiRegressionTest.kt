package com.wirelessalien.zipxtract

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.*
import androidx.test.espresso.action.ViewActions.*
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wirelessalien.zipxtract.activity.MainActivity
import com.wirelessalien.zipxtract.lan.LanDevice
import com.wirelessalien.zipxtract.lan.LanLink
import com.wirelessalien.zipxtract.lan.LanProgress
import com.wirelessalien.zipxtract.lan.LanShape
import com.wirelessalien.zipxtract.lan.LanTask
import com.wirelessalien.zipxtract.lan.ProductBack
import com.wirelessalien.zipxtract.lan.TransferScene
import com.wirelessalien.zipxtract.lan.lanDeviceButton
import com.wirelessalien.zipxtract.nativeui.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class NativeUiRegressionTest {
    private val ins=InstrumentationRegistry.getInstrumentation()
    private val context=ins.targetContext
    private lateinit var root:File
    private var scenario:ActivityScenario<MainActivity>?=null
    @Before fun setup(){
        for(cmd in listOf("appops set ${context.packageName} MANAGE_EXTERNAL_STORAGE allow","pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS"))
            ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(cmd)).use{it.readBytes()}
        root=File(context.getExternalFilesDir(null),"native-ui-${System.nanoTime()}").apply{mkdirs()}
        resetCreationOptions()
        context.getSharedPreferences("native_ui",0).edit().putString("sort","name").putBoolean("descending",false).apply()
    }
    @After fun cleanup(){scenario?.close();resetCreationOptions();root.deleteRecursively()}
    private fun resetCreationOptions() {
        context.getSharedPreferences("native_creation_options", 0).edit().clear().commit()
        android.util.AtomicFile(File(context.noBackupFilesDir, "archive-creation-password")).delete()
        CreationOptions.retireLegacyOptions(context)
    }
    private fun launch(){
        val intent=Intent(context,MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_DIRECTORY)
            .putExtra(MainActivity.EXTRA_DIRECTORY_PATH,root.path)
        scenario=ActivityScenario.launch(intent)
        waitRows()
    }
    private fun waitRows(){
        val end=android.os.SystemClock.elapsedRealtime()+7000
        while(android.os.SystemClock.elapsedRealtime()<end){
            ins.waitForIdleSync();var count=0;scenario?.onActivity{count=it.recycler.adapter!!.itemCount}
            if(count>2)return
            android.os.SystemClock.sleep(100)
        }
    }
    @Test fun longFileNameNeverOverlapsSelectionOrMetadata(){
        File(root,"000_2018-08-12-大学前的薄刀锋之行-非常长的中文文件名称-最终版本照片.jpg.zip").writeText("fixture")
        repeat(35){File(root,"文件_${it.toString().padStart(2,'0')}.txt").writeText("sample")}
        launch()
        fun geometry(){scenario!!.onActivity{a->
            val row=a.recycler.findViewHolderForAdapterPosition(1)!!.itemView
            val title=row.findViewById<TextView>(R.id.file_title);val sub=row.findViewById<TextView>(R.id.file_subtitle);val trailing=row.findViewById<View>(R.id.file_trailing)
            val t=Rect();val s=Rect();val e=Rect();title.getGlobalVisibleRect(t);sub.getGlobalVisibleRect(s);trailing.getGlobalVisibleRect(e)
            assertTrue("title has space reserved for selection",t.right<e.left)
            assertTrue("metadata is below title",t.bottom<=s.top)
            assertTrue(title.maxLines==2)
        }}
        geometry();scenario!!.onActivity{it.recycler.findViewHolderForAdapterPosition(1)!!.itemView.getChildAt(0).performLongClick()};ins.waitForIdleSync();geometry()
        saveScreenshot("selection-long-name")
    }
    @Test fun floatingFadeExistsOnlyAfterScrollingAndHasNoHeaderBox(){
        repeat(60){File(root,"文档_${it.toString().padStart(3,'0')}.txt").writeText("fixture")}
        launch()
        scenario!!.onActivity{a->
            val fade=a.findViewById<View>(R.id.native_top_fade)
            assertEquals(View.INVISIBLE,fade.visibility);assertNull(fade.background);assertEquals(0f,fade.elevation)
            val header=a.findViewById<View>(R.id.native_header);assertNull(header.background)
        };saveScreenshot("files-at-top")
        scenario!!.onActivity{it.recycler.scrollBy(0,it.dp(88))};ins.waitForIdleSync()
        scenario!!.onActivity{a->
            val large=a.findViewById<View>(R.id.native_large_title)
            val small=a.findViewById<View>(R.id.native_compact_title)
            assertEquals("large title exits before compact title appears",0f,large.alpha)
            assertTrue("compact controls now visible",(small.parent.parent as View).alpha>0f)
        }
        scenario!!.onActivity{it.recycler.scrollBy(0,it.dp(285))};ins.waitForIdleSync();android.os.SystemClock.sleep(250)
        scenario!!.onActivity{a->assertEquals(View.VISIBLE,a.findViewById<View>(R.id.native_top_fade).visibility);assertTrue(a.findViewById<View>(R.id.native_top_fade).alpha>.8f)}
        saveScreenshot("files-after-scroll")
        scenario!!.onActivity{it.recycler.scrollToPosition(0)};ins.waitForIdleSync();android.os.SystemClock.sleep(200)
        scenario!!.onActivity{assertEquals(View.INVISIBLE,it.findViewById<View>(R.id.native_top_fade).visibility)}
    }
    @Test fun sharedArchiveUsesPublicDestinationAndReleasesOnlyItsOwnCopies() {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val key = com.wirelessalien.zipxtract.constant.BroadcastConstants.PREFERENCE_ARCHIVE_DIR_PATH
        val previous = prefs.getString(key, null)
        val file = File(root, "旅行.照片.jpg").apply { writeText("original") }
        val second = File(root, "第二张.jpg").apply { writeText("keep") }
        val handoff = FileHandoff(context)
        val dialog = androidx.test.espresso.matcher.RootMatchers.isDialog()
        val originals = listOf(file, second)
        val targets = originals.map { handoff.outgoing(it, false).uri }
        val one = SharedFiles(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, targets[0]))
        val two = SharedFiles(Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(
            Intent.EXTRA_STREAM, ArrayList(targets)))
        val single = one.prepare(context, listOf(root)) {}
        val multiple = two.prepare(context, listOf(root)) {}
        try {
            prefs.edit().putString(key, context.cacheDir.path).commit()
            context.getSharedPreferences("native_creation_options", 0).edit().putBoolean("delete_verified", true).commit()
            launch()
            scenario!!.onActivity { it.createSharedArchive(multiple.map { f -> f.path }, two) { fail() } }
            settle()
            onView(withId(R.id.archive_name)).inRoot(dialog).check(matches(withText("文件归档")))
            onView(withId(R.id.archive_path)).inRoot(dialog).check(matches(withText("内部存储/Download")))
            onView(withContentDescription("返回")).inRoot(dialog).perform(click())
            settle()
            assertTrue(multiple.none { it.exists() })
            assertTrue(single.single().exists())
            prefs.edit().putString(key, root.path).commit()
            scenario!!.onActivity { it.createSharedArchive(single.map { f -> f.path }, one) { fail() } }
            settle()
            onView(withId(R.id.archive_name)).inRoot(dialog).check(matches(withText("旅行.照片")))
            onView(withId(R.id.archive_path)).inRoot(dialog).check(matches(withText(org.hamcrest.Matchers.containsString(root.name))))
            onView(withId(R.id.archive_delete)).inRoot(dialog).check(matches(org.hamcrest.Matchers.not(isEnabled())))
            onView(withId(R.id.archive_format_zip)).inRoot(dialog).perform(click())
            onView(withId(R.id.archive_start)).inRoot(dialog).perform(click())
            val output = File(root, "旅行.照片.zip")
            val end = android.os.SystemClock.elapsedRealtime() + 15000
            while (android.os.SystemClock.elapsedRealtime() < end &&
                (!output.exists() || single.single().exists() || ActiveOperation.busy())) settle()
            assertFalse(single.single().exists())
            assertEquals("original", file.readText())
            assertEquals("keep", second.readText())
            assertTrue(CreationOptions.load(context).delete)
            java.util.zip.ZipFile(output).use { zip ->
                assertEquals("original", zip.getInputStream(zip.getEntry(file.name)).bufferedReader().use { it.readText() })
            }
        } finally {
            prefs.edit().putString(key, previous).commit()
            if (!ActiveOperation.busy()) one.discardCopies()
            two.discardCopies()
        }
    }

    @Test fun creationRemembersOptionsAndStillUsesTheCurrentSource(){
        val a=File(root,"第一份.txt").apply{writeText("one")}
        val other=File(root,"另一个目录").apply{mkdirs()};val b=File(other,"第二份.txt").apply{writeText("two")}
        launch();scenario!!.onActivity{it.showCreate(listOf(a.path))};settle()
        val dialog=androidx.test.espresso.matcher.RootMatchers.isDialog()
        onView(withId(R.id.archive_name)).inRoot(dialog).check(matches(withText(root.name)))
        onView(withId(R.id.archive_name)).inRoot(dialog).perform(replaceText("自定义压缩名"))
        onView(withId(R.id.archive_path)).inRoot(dialog).check(matches(withText(org.hamcrest.Matchers.containsString(root.name))))
        onView(withId(R.id.archive_format_zip)).inRoot(dialog).perform(click())
        onView(withId(R.id.archive_password_toggle)).inRoot(dialog).perform(scrollTo(),click())
        val testPassword = "fixture-password-73"
        onView(withId(R.id.archive_password)).inRoot(dialog).perform(scrollTo(),replaceText(testPassword),
            androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
        onView(withId(R.id.archive_delete)).inRoot(dialog).perform(scrollTo(),click())
        onView(withContentDescription("返回")).inRoot(dialog).perform(click());settle()
        ActiveOperation.init(context)
        scenario!!.recreate()
        scenario!!.onActivity{it.showCreate(listOf(b.path))};settle()
        onView(withId(R.id.archive_name)).inRoot(dialog).check(matches(withText(other.name)))
        onView(withId(R.id.archive_path)).inRoot(dialog).check(matches(withText(org.hamcrest.Matchers.containsString(other.name))))
        onView(withId(R.id.archive_delete)).inRoot(dialog).check(matches(isChecked()))
        onView(withId(R.id.archive_password_toggle)).inRoot(dialog).check(matches(isChecked()))
        onView(withId(R.id.archive_password)).inRoot(dialog).check(matches(withText(testPassword)))
        assertEquals("ZIP", CreationOptions.load(context).format)
        assertFalse(File(context.noBackupFilesDir, "archive-creation-password").readBytes()
            .toString(Charsets.ISO_8859_1).contains(testPassword))
        onView(withText(org.hamcrest.Matchers.containsString("已记忆"))).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
        onView(withText("无损压缩 · 完整校验")).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
        onView(withText(org.hamcrest.Matchers.containsString("除名称与路径外"))).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
        assertTrue(context.getSharedPreferences("native_creation_secure",0).all.isEmpty())
    }
    @Test fun removedHistoryAndMemoryAreErasedAndClassesAreAbsent(){
        context.getSharedPreferences("native_tasks",0).edit().putString("items","old task").commit()
        context.getSharedPreferences("native_creation_secure",0).edit().putString("secret","old encrypted secret").putString("format","ZIP").commit()
        val alias="sevenzip.creation.password.v1"
        javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(android.security.keystore.KeyGenParameterSpec.Builder(alias,android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
        }.generateKey()
        ActiveOperation.init(context)
        assertTrue(context.getSharedPreferences("native_tasks",0).all.isEmpty())
        assertTrue(context.getSharedPreferences("native_creation_secure",0).all.isEmpty())
        assertFalse(java.security.KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.containsAlias(alias))
        for(name in listOf("CreationMemory","TaskLedger"))assertThrows(ClassNotFoundException::class.java){Class.forName("com.wirelessalien.zipxtract.nativeui.$name")}
        assertEquals("FileDoctorC",context.applicationInfo.loadLabel(context.packageManager).toString())
        assertFalse(ActiveOperation.busy())
    }
    @Test fun noMaterialComponentsInRuntime(){
        assertThrows(ClassNotFoundException::class.java){Class.forName("com.google.android.material.button.MaterialButton")}
        assertFalse(com.wirelessalien.zipxtract.helper.SafeArchiveEngine.Options::class.java.declaredFields.any{it.name in listOf("level","compressionLevel","zipParameters")})
    }
    @Test fun generatedArtworkDecodesAsBitmapsAndOldLineIconsAreAbsent(){
        for(key in Art.keys){
            val art=Art.drawable(context,key)
            if(key=="rename"){
                assertTrue("rename is the sole local-clock Canvas exception",art is ClockRenameDrawable)
                val bitmap=android.graphics.Bitmap.createBitmap(192,192,android.graphics.Bitmap.Config.ARGB_8888)
                art.setBounds(0,0,192,192);art.draw(android.graphics.Canvas(bitmap))
                val pixels=IntArray(192*192);bitmap.getPixels(pixels,0,192,0,0,192,192)
                assertTrue("rename has a substantial solid silhouette",pixels.count{android.graphics.Color.alpha(it)>240}>1000)
                assertEquals("rename has no surrounding tile",0,android.graphics.Color.alpha(bitmap.getPixel(4,4)))
                assertTrue("rename is neutral, not the old colorful raster",pixels.filter{android.graphics.Color.alpha(it)>32}.all{
                    val channels=listOf(android.graphics.Color.red(it),android.graphics.Color.green(it),android.graphics.Color.blue(it))
                    channels.maxOrNull()!!-channels.minOrNull()!!<=10
                })
                bitmap.recycle()
            }else if(key in setOf("transfer","computerInbox","computerTrust","transferDiscovery","extractAction","settings","sort","bookmark","grid","gridMore","gridCircle","list")){
                assertTrue("$key is a packaged vector",art is android.graphics.drawable.VectorDrawable)
            }else{
                assertTrue("$key is a packaged raster",art is android.graphics.drawable.BitmapDrawable)
                val bitmap=(art as android.graphics.drawable.BitmapDrawable).bitmap
                assertTrue("$key has pixels",bitmap.width>=96&&bitmap.height>=96)
                assertTrue("$key retains transparency",bitmap.hasAlpha())
            }
        }
        assertTrue("Renamer artwork is explicitly packaged", "rename" in Art.keys)
        assertTrue("settings" in Art.keys)
        assertTrue(Art.keys.containsAll(setOf("transfer", "computerInbox", "computerTrust", "transferDiscovery")))
        assertTrue(Art.keys.containsAll(setOf("sort","bookmark","grid","gridMore","gridCircle","list")))
        assertEquals(42,Art.keys.size)
        assertThrows(ClassNotFoundException::class.java){Class.forName("com.wirelessalien.zipxtract.nativeui.LineIcon")}
    }
    @Test fun transferCardsShowDifferentRoutesAndThemedArtwork() {
        val themeHeight = context.dp(550)
        val image = Bitmap.createBitmap(context.dp(564), 2 * themeHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val artwork = mutableListOf<Bitmap>()
        ins.runOnMainSync {
            listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES).forEachIndexed { mode, night ->
                val ctx = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
                })
                val colors = Palette(ctx)
                canvas.save()
                canvas.translate(0f, (mode * themeHeight).toFloat())
                canvas.clipRect(0, 0, ctx.dp(564), themeHeight)
                canvas.drawColor(colors.page)
                listOf("transfer", "computerInbox", "computerTrust", "transferDiscovery").forEachIndexed { i, key ->
                    val icon = Art.drawable(ctx, key)
                    val width = ctx.dp(if (i == 3) 92 else 28)
                    val height = ctx.dp(if (i == 3) 72 else 28)
                    val x = ctx.dp(i * 140 + 72) - width / 2
                    val y = ctx.dp(42) - height / 2
                    icon.setBounds(x, y, x + width, y + height)
                    icon.draw(canvas)
                }
                val devices = listOf("Phone" to LanShape.PHONE, "Tablet" to LanShape.TABLET,
                    "PC" to LanShape.PC, "Fold" to LanShape.FOLDABLE, "Xiaomi 14 Ultra" to LanShape.PHONE,
                    "REDMI K Pad" to LanShape.TABLET, "Xiaomi 17 Ultra" to LanShape.PHONE, "Leica 17 Ultra" to LanShape.PHONE)
                devices.forEachIndexed { i, (name, shape) ->
                    val link = if (i % 3 == 1) LanLink.WIFI else LanLink.WIRED
                    val card = lanDeviceButton(ctx, LanDevice(name, "", shape), link, i % 3 == 0) {} as ViewGroup
                    val width = ctx.dp(124)
                    card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    card.layout(0, 0, width, card.measuredHeight)
                    val x = ctx.dp(10 + i % 4 * 140)
                    val y = ctx.dp(84 + i / 4 * 174)
                    canvas.save()
                    canvas.translate(x.toFloat(), y.toFloat())
                    card.draw(canvas)
                    canvas.restore()
                    val product = card.getChildAt(0).getChildAt(0).getChildAt(0)
                    assertEquals(name, name in listOf("Xiaomi 14 Ultra", "REDMI K Pad", "Leica 17 Ultra"), product is ProductBack)
                    if (i < 3) {
                        val badge = card.getChildAt(1)
                        val bitmap = Bitmap.createBitmap(image, x + badge.left, mode * themeHeight + y + badge.top, badge.width, badge.height)
                        assertFalse("route and theme must be distinguishable", artwork.any { it.sameAs(bitmap) })
                        artwork.add(bitmap)
                    }
                }
                listOf(true, false).forEachIndexed { i, outgoing ->
                    val name = "Leica 17 Ultra"
                    val scene = TransferScene(ctx, outgoing, colors.text)
                    scene.render(LanTask("17u-$i", "", LanProgress("传输中", 50),
                        peer = LanDevice(name, "Xiaomi", LanShape.PHONE)))
                    val remote = if (outgoing) 3 else 1
                    assertTrue(scene.getChildAt(remote) is ProductBack)
                    assertEquals(name, (scene.getChildAt(remote + 1) as TextView).text)
                    val width = ctx.dp(264)
                    val height = ctx.dp(96)
                    scene.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    scene.layout(0, 0, width, height)
                    canvas.save()
                    canvas.translate(ctx.dp(10 + i * 280).toFloat(), ctx.dp(446).toFloat())
                    scene.draw(canvas)
                    canvas.restore()
                }
                canvas.restore()
            }
        }
        File(context.getExternalFilesDir(null), "transfer-cards.png").outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        artwork.forEach { it.recycle() }
        image.recycle()
    }
    private fun popupBounds(){
        android.os.SystemClock.sleep(400);ins.waitForIdleSync()
        onView(withId(R.id.native_popup_panel)).inRoot(androidx.test.espresso.matcher.RootMatchers.isPlatformPopup()).check{v,e->
            if(e!=null)throw e
            val r=Rect();assertTrue(v.getGlobalVisibleRect(r))
            val screen=context.resources.displayMetrics
            assertTrue("panel stays inside horizontal bounds",r.left>=0&&r.right<=screen.widthPixels)
            assertTrue("panel stays inside vertical bounds",r.top>=0&&r.bottom<=screen.heightPixels)
            assertTrue("menu remains a compact popover",r.width()<screen.widthPixels*.9)
        }
    }
    @Test fun settingsPopupKeepsRowsVisibleAndRestoresSource() {
        launchHome()
        onView(withContentDescription("设置")).perform(click())
        settle()
        fun open(title: String): View {
            lateinit var source: View
            val label = onView(withText(title))
            label.check { v, error ->
                if (error != null) throw error
                source = generateSequence(v) { it.parent as? View }
                    .first { it.getTag(R.id.native_menu_origin) is View }
            }
            label.perform(click())
            settle()
            onView(withId(R.id.native_popup_panel))
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isPlatformPopup())
                .check { v, error ->
                    if (error != null) throw error
                    val surface = generateSequence(v) { it.parent as? View }
                        .filterIsInstance<MorphSurface>().first()
                    val arrow = source.getTag(R.id.native_menu_origin) as View
                    assertTrue(source.isShown)
                    assertEquals(1f, source.alpha, 0f)
                    assertEquals(1f, arrow.alpha, 0f)
                    assertEquals(arrow.width.toFloat(), surface.originBounds.width(), 1f)
                    val row = IntArray(2).also { source.getLocationOnScreen(it) }
                    val overlay = IntArray(2).also { surface.getLocationOnScreen(it) }
                    val top = row[1] - overlay[1]
                    val target = surface.targetBounds
                    assertTrue("menu clears the invoking row",
                        target.bottom <= top + 1 || target.top >= top + source.height - 1)
                }
            return source
        }
        for (title in listOf("排序方式", "书签路径")) {
            val source = open(title)
            androidx.test.espresso.Espresso.pressBack()
            settle()
            scenario!!.onActivity {
                assertEquals(1f, source.alpha, 0f)
                assertTrue(source.isShown)
            }
        }
        open("排序方式")
        onView(withText("日期")).perform(click())
        settle()
        onView(withText("日期 · 降序")).check(matches(isDisplayed()))
        assertEquals("date", context.getSharedPreferences("native_ui", 0).getString("sort", null))
    }

    @Test fun overflowMenuSupportsNestedSortingAndBackDismissal(){
        repeat(4){File(root,"文档_$it.txt").writeText("fixture")};launch()
        onView(org.hamcrest.Matchers.allOf(withContentDescription("更多选项"),isDisplayed())).perform(click())
        popupBounds();saveScreenshot("overflow-menu")
        onView(withText("排序方式")).perform(click());settle();popupBounds()
        onView(withText("日期")).perform(click());settle()
        assertEquals("date",context.getSharedPreferences("native_ui",0).getString("sort",null))
        onView(org.hamcrest.Matchers.allOf(withContentDescription("更多选项"),isDisplayed())).perform(click())
        androidx.test.espresso.Espresso.pressBack();settle();onView(withId(R.id.native_popup_panel)).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
    }
    @Test fun directoryBookmarkSurvivesRelaunchAndCanBeRemovedFromTheList() {
        val folder = File(root, "Bookmark fixture").apply { mkdir() }
        val sample = File(folder, "bookmark-probe.txt").apply { writeText("fixture") }
        repeat(3) { File(root, "other-$it.txt").writeText("fixture") }
        val prefs = context.getSharedPreferences("native_ui", 0)
        fun options() {
            onView(org.hamcrest.Matchers.allOf(withContentDescription("更多选项"), isDisplayed())).perform(click())
            settle()
        }
        fun select(text: Int) {
            onView(withText(context.getString(text))).perform(click())
            settle()
        }
        try {
            launch()
            onView(withText(folder.name)).perform(click())
            settle()
            options()
            select(R.string.bookmark_add_current)
            assertTrue(folder.path in prefs.getStringSet("directory_bookmarks", emptySet()).orEmpty())

            scenario!!.close()
            launch()
            options()
            select(R.string.bookmarks)
            onView(withText(folder.name)).inRoot(androidx.test.espresso.matcher.RootMatchers.isPlatformPopup())
                .perform(click())
            settle()
            onView(withText(sample.name)).check(matches(isDisplayed()))
            androidx.test.espresso.Espresso.pressBack()
            settle()

            options()
            select(R.string.bookmarks)
            val storage = android.os.Environment.getExternalStorageDirectory().path
            val path = "内部存储" + folder.path.removePrefix(storage)
            onView(withContentDescription(context.getString(R.string.bookmark_remove_named, path))).perform(click())
            val deadline = android.os.SystemClock.elapsedRealtime() + 3000
            fun saved() = folder.path in prefs.getStringSet("directory_bookmarks", emptySet()).orEmpty()
            while (saved() && android.os.SystemClock.elapsedRealtime() < deadline) {
                android.os.SystemClock.sleep(50)
            }
            assertFalse("removal commits when the popup finishes closing", saved())
            assertTrue(sample.isFile)
        } finally {
            val paths = prefs.getStringSet("directory_bookmarks", emptySet()).orEmpty()
            prefs.edit().putStringSet("directory_bookmarks", paths - folder.path).commit()
        }
    }
    @Test fun fileMenuNearBottomFitsAndRenameUsesRoundedPrompt(){
        repeat(40){File(root,"文档_${it.toString().padStart(2,'0')}.txt").writeText("fixture")};launch()
        scenario!!.onActivity{it.recycler.scrollToPosition(22)};ins.waitForIdleSync()
        scenario!!.onActivity{a->
            val manager=a.recycler.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
            val row=a.recycler.findViewHolderForAdapterPosition(manager.findLastVisibleItemPosition())!!.itemView
            val button = row.findViewById<View>(R.id.file_trailing)
            button.performClick()
            assertEquals(1f, button.alpha)
            assertEquals(1f, row.alpha)
        }
        popupBounds();onView(withText("重命名")).perform(click());settle()
        onView(withText("取消")).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).perform(click());settle()
        onView(withId(R.id.native_list)).check(matches(isDisplayed()))
    }
    @Test fun tarMenuInsideCreateDialogUsesTheSamePopover(){
        val source=File(root,"示例.txt").apply{writeText("fixture")};launch()
        scenario!!.onActivity{it.showCreate(listOf(source.path))};ins.waitForIdleSync()
        android.os.SystemClock.sleep(250)
        onView(withId(R.id.archive_format_tar)).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).perform(click())
        onView(withText(org.hamcrest.Matchers.startsWith("选择 TAR 类型"))).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).perform(click())
        popupBounds();onView(withText("TAR.XZ")).inRoot(androidx.test.espresso.matcher.RootMatchers.isPlatformPopup()).perform(click());settle()
        onView(withText("选择 TAR 类型 · TAR.XZ")).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).check(matches(isDisplayed()))
        onView(withContentDescription("返回")).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).perform(click())
    }
    private fun settle(){android.os.SystemClock.sleep(420);ins.waitForIdleSync()}
    private fun launchHome(){
        scenario=ActivityScenario.launch(Intent(context,MainActivity::class.java));settle()
        onView(withContentDescription("文件")).perform(click());settle()
    }
    @Test fun sixCategoriesReturnToFilesHubInsteadOfCompression(){
        launchHome()
        for(name in listOf("文档","图片","视频","音乐","压缩包","安装包")){
            onView(org.hamcrest.Matchers.allOf(withText(name),isDisplayed())).perform(click());settle()
            onView(withId(R.id.native_large_title)).check(matches(withText(name)))
            androidx.test.espresso.Espresso.pressBack();settle()
            onView(withId(R.id.native_large_title)).check(matches(withText("浏览")))
        }
    }
    @Test fun directoryBackAscendsOneLevelAndArchiveReturnsToItsSource(){
        val child=File(root,"子目录").apply{mkdirs()};File(child,"示例.txt").writeText("fixture")
        java.util.zip.ZipOutputStream(File(root,"来源.zip").outputStream()).use{it.putNextEntry(java.util.zip.ZipEntry("inner.txt"));it.write("fixture".toByteArray());it.closeEntry()}
        launch();scenario!!.onActivity{it.openDirectory(child)};settle()
        androidx.test.espresso.Espresso.pressBack();settle();onView(withId(R.id.native_large_title)).check(matches(withText(root.name)))
        onView(withText("来源.zip")).perform(click());settle()
        onView(withId(R.id.native_large_title)).check(matches(withText("来源.zip")))
        androidx.test.espresso.Espresso.pressBack();settle();onView(withId(R.id.native_large_title)).check(matches(withText(root.name)))
    }
    @Test fun dockFloatsAtTopAndDraggingMovesSelectorAndAmplifiesGlass(){
        launchHome()
        var restWidth=0f;var down=0L
        fun optics(dock:GestureDock) = LiquidGlassView::class.java.getDeclaredField("material")
            .apply{isAccessible=true}.get(dock) as LiquidGlassOptics
        scenario!!.onActivity{a->
            val dock=a.findViewById<GestureDock>(R.id.native_dock)
            // The Haze shader owns the shadow. A second platform shadow would double the rim.
            assertEquals(LiquidGlassStyle.HAZE_DOCK,optics(dock).style)
            assertEquals(0f,dock.elevation,.01f)
            assertTrue(dock.isShown && !dock.clipToOutline)
            assertNotNull(dock.background)
            val selector=a.findViewById<View>(R.id.native_dock_selector)
            assertTrue("content must sit above the glass highlight",(selector.parent as ViewGroup).getChildAt(1).elevation>selector.elevation)
            restWidth=optics(dock).lensHalfWidth
            assertEquals(selector.width/2f,restWidth,.5f)
            val x=selector.translationX
            down=android.os.SystemClock.uptimeMillis()
            fun send(action:Int,px:Float){android.view.MotionEvent.obtain(down,down,action,px,dock.height/2f,0).also{dock.dispatchTouchEvent(it);it.recycle()}}
            send(android.view.MotionEvent.ACTION_DOWN,dock.width*.75f)
            send(android.view.MotionEvent.ACTION_MOVE,dock.width*.28f)
            assertTrue("selector follows the finger",selector.translationX<x)
        }
        // Wait for the press animation before checking the shader input.
        android.os.SystemClock.sleep(260);ins.waitForIdleSync()
        scenario!!.onActivity{a->
            val dock=a.findViewById<GestureDock>(R.id.native_dock)
            val selector=a.findViewById<View>(R.id.native_dock_selector)
            assertTrue("selected lens grows without scaling labels",selector.scaleX>1.02f)
            assertEquals(1f,dock.scaleX);assertEquals(1f,dock.scaleY)
            val lens=optics(dock)
            assertTrue("the shader follows the enlarged lens",lens.lensHalfWidth>restWidth*1.02f)
            assertEquals(selector.x+selector.width/2f,lens.lensX,.5f)
            assertEquals(selector.height*selector.scaleY/2f,lens.lensHalfHeight,.5f)
            android.view.MotionEvent.obtain(down,android.os.SystemClock.uptimeMillis(),android.view.MotionEvent.ACTION_UP,dock.width*.28f,dock.height/2f,0).also{dock.dispatchTouchEvent(it);it.recycle()}
        };settle()
        onView(withId(R.id.native_large_title)).check(matches(withText("压缩")))
        onView(withId(R.id.native_dock)).perform(swipeRight());settle()
        onView(withId(R.id.native_large_title)).check(matches(withText("设置")))
        onView(withContentDescription("文件")).perform(click());settle()
        onView(withId(R.id.native_large_title)).check(matches(withText("浏览")))
        saveScreenshot("floating-dock")
    }
    @Test fun motionDialogActuallyAnimatesEnterAndBackExit(){
        File(root,"示例.txt").writeText("fixture");launch()
        val entered=java.util.concurrent.CountDownLatch(1);val exited=java.util.concurrent.CountDownLatch(1)
        val failure=java.util.concurrent.atomic.AtomicReference<Throwable?>()
        scenario!!.onActivity{a->
            val content=android.widget.FrameLayout(a).apply{minimumHeight=a.dp(200)}
            val d=MotionDialog(a,R.style.NativeTheme,true).apply{motionContent=content;setContentView(content)}
            d.show()
            content.postDelayed({
                try{assertEquals(1f,content.alpha);assertEquals(1f,content.scaleX);assertTrue("opaque page enters on integral pixels",content.translationX>0f&&content.translationX==content.translationX.toInt().toFloat())}catch(t:Throwable){failure.set(t)}finally{entered.countDown()}
                content.postDelayed({
                    d.onBackPressed()
                    content.postDelayed({
                        try{assertTrue("window remains during exit",d.isShowing);assertEquals(1f,content.alpha);assertEquals(1f,content.scaleX);assertTrue(content.translationX>0f)}catch(t:Throwable){failure.set(t)}finally{exited.countDown()}
                    },65)
                },350)
            },70)
        }
        assertTrue(entered.await(3,java.util.concurrent.TimeUnit.SECONDS));assertTrue(exited.await(3,java.util.concurrent.TimeUnit.SECONDS));settle();failure.get()?.let{throw it}
    }
    @Test fun actualPopoverSurfaceAnimatesEnterAndOutsideDismiss(){
        File(root,"示例.txt").writeText("fixture");launch()
        val sampled=java.util.concurrent.CountDownLatch(1);val closed=java.util.concurrent.CountDownLatch(1)
        val failure=java.util.concurrent.atomic.AtomicReference<Throwable?>()
        scenario!!.onActivity{a->
            val menus=NativePopups(a);menus.show("排序",listOf("名称","日期")){}
            val field=NativePopups::class.java.getDeclaredField("active").apply{isAccessible=true}
            val popup=field.get(menus) as MotionPopup;val content=popup.motionSurface
            content.postDelayed({
                try{assertEquals(1f,content.alpha);assertTrue("shape expands continuously",content.progress>0f&&content.progress<1f);assertTrue(content.currentBounds.width()>content.originBounds.width());assertTrue(content.currentBounds.width()<content.targetBounds.width())}catch(t:Throwable){failure.set(t)}finally{sampled.countDown()}
                content.postDelayed({popup.dismiss();content.postDelayed({
                    try{assertTrue(popup.isShowing);assertTrue("shape contracts continuously",content.progress>0f&&content.progress<1f)}catch(t:Throwable){failure.set(t)}finally{closed.countDown()}
                },65)},350)
            },70)
        }
        assertTrue(sampled.await(3,java.util.concurrent.TimeUnit.SECONDS));assertTrue(closed.await(3,java.util.concurrent.TimeUnit.SECONDS));settle();failure.get()?.let{throw it}
    }
    private fun saveScreenshot(name:String){
        ins.waitForIdleSync();val b=ins.uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null),"native-$name.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()
    }
    private fun View.getChildAt(index:Int):View=(this as ViewGroup).getChildAt(index)
}
