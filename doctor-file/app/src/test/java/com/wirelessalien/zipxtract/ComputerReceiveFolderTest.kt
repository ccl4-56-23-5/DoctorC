package com.wirelessalien.zipxtract

import android.content.SharedPreferences
import com.wirelessalien.zipxtract.lan.LanShape
import com.wirelessalien.zipxtract.nativeui.ComputerReceiveFolder
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

class ComputerReceiveFolderTest {
    @get:Rule val temp = TemporaryFolder()
    private val values = mutableMapOf<String, Any>()
    private val prefs = proxy<SharedPreferences> { _, name, args ->
        when (name) {
            "getString", "getBoolean" -> values[args[0] as String] ?: args[1]
            "contains" -> values.containsKey(args[0] as String)
            "edit" -> editor()
            else -> error(name)
        }
    }
    private lateinit var root: File
    private lateinit var downloads: File
    private lateinit var folders: ComputerReceiveFolder
    private val roots get() = listOf(root)

    @Before fun setup() {
        root = temp.newFolder("storage").canonicalFile
        downloads = File(root, "Download").apply { check(mkdir()) }
        folders = ComputerReceiveFolder(prefs, downloads)
    }

    @Test fun firstPhoneDoesNotChangeComputerDefault() {
        assertEquals(downloads, folders.resolve(roots, LanShape.PHONE).folder)
        val phone = File(root, "手机").apply { check(mkdir()) }
        folders.rememberAccepted(LanShape.PHONE, phone)
        val reopened = ComputerReceiveFolder(prefs, downloads)
        assertEquals(downloads, reopened.resolve(roots).folder)
        assertEquals(phone, reopened.resolve(roots, LanShape.TABLET).folder)
        assertEquals(phone, reopened.resolve(roots, LanShape.FOLDABLE).folder)
    }

    @Test fun upgradePreservesExistingHistoryExactlyOnceEvenWhenPhoneReceivesFirst() {
        val old = File(root, "原接收目录").apply { check(mkdir()) }
        values["lan_receive_folder"] = old.path
        assertNotNull(folders.resolve(emptyList()).warning)
        assertFalse(values.containsKey("computer_receive_folder"))
        assertEquals(old, folders.resolve(roots, LanShape.TABLET).folder)
        folders.rememberAccepted(LanShape.TABLET, downloads)
        assertEquals(old, folders.resolve(roots).configured)
        assertEquals(downloads, folders.resolve(roots, LanShape.PHONE).folder)
    }

    @Test fun changingComputerTargetForOneBatchWritesNeitherPreference() {
        val computer = File(root, "电脑").apply { check(mkdir()) }
        val oneOff = File(root, "仅一次").apply { check(mkdir()) }
        values["lan_receive_folder"] = downloads.path
        assertTrue(folders.setDefault(computer, roots))
        val before = values.toMap()
        folders.rememberAccepted(LanShape.PC, oneOff)
        assertEquals(before, values)
        assertEquals(computer, ComputerReceiveFolder(prefs, downloads).resolve(roots).folder)
        assertEquals(downloads, folders.resolve(roots, LanShape.PHONE).folder)
    }

    @Test fun rejectSiblingTraversalFileAndInvalidatedStorage() {
        val other = temp.newFolder("storage-copy")
        val file = File(root, "普通文件").apply { check(createNewFile()) }
        assertTrue(folders.setDefault(downloads, roots))
        assertFalse(folders.setDefault(other, roots))
        assertFalse(folders.setDefault(File(root, "../storage-copy"), roots))
        assertFalse(folders.setDefault(file, roots))
        assertFalse(folders.setDefault(File("Download"), roots))
        assertNull(folders.writable(downloads, emptyList()))
        assertNull(folders.writable(downloads, listOf(other)))
        assertEquals(downloads, folders.resolve(roots).configured)
    }

    @Test fun unavailableVolumeWarnsAndDoesNotOverwriteDefault() {
        val card = temp.newFolder("card").canonicalFile
        val all = roots + card
        assertTrue(folders.setDefault(card, all))
        val fallback = folders.resolve(roots)
        assertEquals(card, fallback.configured)
        assertEquals(downloads, fallback.folder)
        assertNotNull(fallback.warning)
        folders.rememberAccepted(LanShape.PC, fallback.folder)
        assertEquals(card, folders.resolve(all).folder)
        assertNull(folders.resolve(all).warning)
        assertTrue(card.delete())
        assertNull(folders.writable(card, all))
    }

    @Test fun renameFollowsBothSavedPaths() {
        val before = File(root, "旧").apply { check(mkdir()) }
        val child = File(before, "手机").apply { check(mkdir()) }
        assertTrue(folders.setDefault(before, roots))
        folders.rememberAccepted(LanShape.PHONE, child)
        val after = File(root, "新")
        assertTrue(before.renameTo(after))
        val editor = prefs.edit()
        folders.remap(editor) { after.path + it.removePrefix(before.path) }
        editor.apply()
        assertEquals(after, folders.resolve(roots).folder)
        assertEquals(File(after, child.name), folders.resolve(roots, LanShape.TABLET).folder)
    }

    @Test fun explicitChoiceAndTrustAreIndependent() {
        val selection = folders.resolve(roots)
        assertNull(folders.chosen())
        assertFalse(folders.setTrusted(true, roots))
        assertTrue(folders.setDefault(downloads, roots))
        assertEquals(downloads, folders.chosen())
        assertNull(folders.autoReceive(LanShape.PC, selection))
        assertTrue(folders.setTrusted(true, roots))
        val reopened = ComputerReceiveFolder(prefs, downloads)
        assertEquals(downloads, reopened.autoReceive(LanShape.PC, selection))
        for (sender in listOf(LanShape.PHONE, LanShape.TABLET))
            assertNull(reopened.autoReceive(sender, selection))
        assertTrue(reopened.setTrusted(false, roots))
        assertNull(folders.autoReceive(LanShape.PC, selection))
    }

    @Test fun legacyCustomPathAndUnavailableStorage() {
        val card = temp.newFolder("card").canonicalFile
        values["computer_receive_folder"] = card.path
        assertEquals(card, folders.chosen())
        assertFalse(folders.trusted)
        assertTrue(folders.setTrusted(true, roots + card))
        assertNull(folders.autoReceive(LanShape.PC, folders.resolve(roots)))
        assertTrue(folders.setDefault(downloads, roots))
        assertFalse(folders.trusted)
    }

    private fun editor(): SharedPreferences.Editor {
        val changes = mutableMapOf<String, Any>()
        return proxy { self, name, args ->
            when (name) {
                "putString", "putBoolean" -> { changes[args[0] as String] = args[1]!!; self }
                "apply" -> values.putAll(changes)
                else -> error(name)
            }
        }
    }

    private inline fun <reified T> proxy(crossinline call: (Any, String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { self, method, args ->
            call(self, method.name, args.orEmpty())
        } as T
}
