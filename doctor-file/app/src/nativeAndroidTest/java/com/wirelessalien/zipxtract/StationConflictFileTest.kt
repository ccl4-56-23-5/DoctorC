package com.wirelessalien.zipxtract

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wirelessalien.zipxtract.nativeui.StationFileMove
import com.wirelessalien.zipxtract.nativeui.TransferStation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StationConflictFileTest {
    @get:Rule val temp = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    @Test fun sameVolumeMovePreservesLateChildEditsAndOpenHandle() {
        val src=temp.newFolder("active")
        val dst=temp.newFolder("out")
        val child=file(src,"A.txt","old")
        val request = StationFileMove.prepare(listOf(item(src)),dst)
        java.io.RandomAccessFile(child,"rw").use { handle ->
            val result=StationFileMove.execute(request, {}, { if(it==95) child.writeText("new") })
            assertEquals(result.message(),setOf(src.path),result.moved)
            handle.seek(3)
            handle.writeBytes("+")
        }
        assertEquals("new+",File(dst,"active/A.txt").readText())
        assertFalse(src.exists())
    }

    @Test fun transientWriteRetriesButContinuousWritesRetainSource() {
        for (continuous in listOf(false, true)) {
            val source = temp.newFolder("source$continuous")
            val target = temp.newFolder("target$continuous")
            val file = file(source, "incoming.txt", "abc")
            val request = StationFileMove.prepare(listOf(item(file)), target)
            var checks = 0
            val result = StationFileMove.execute(request, {
                checks++
                check(checks < 100) { "Read did not stop at the initial file size" }
                if (continuous || checks == 5) file.appendText("x")
            }, {})
            assertEquals(continuous, file.exists())
            assertEquals(!continuous, File(target, file.name).exists())
            if (continuous) assertTrue(result.failures.single().contains("读取时源文件变化"))
            else assertEquals("abcx", File(target, file.name).readText())
            assertNoStationTemps(source, target)
        }
    }

    @Test
    fun overwritesSameNameDirectoryAndRetainsTypeMismatch() {
        val source = temp.newFolder("source")
        val destination = temp.newFolder("destination")
        val sourceFolder = folder(source, "replace").apply { file(this, "new.txt", "new") }
        folder(destination, "replace").apply { file(this, "old.txt", "old") }
        val sourceFile = file(source, "different", "keep source")
        folder(destination, "different").apply { file(this, "keep.txt", "keep target") }

        val request = StationFileMove.prepare(listOf(item(sourceFolder), item(sourceFile)), destination)
        assertEquals(2, request.conflicts)
        val result = StationFileMove.execute(request.copy(overwrite = true), {}, {})

        assertEquals(setOf(sourceFolder.path), result.moved)
        assertEquals(1, result.skipped)
        assertFalse(sourceFolder.exists())
        assertEquals(listOf("new.txt"), File(destination, "replace").list()?.toList())
        assertEquals("new", File(destination, "replace/new.txt").readText())
        assertEquals("keep source", sourceFile.readText())
        assertEquals("keep target", File(destination, "different/keep.txt").readText())
        assertNoStationTemps(source, destination)
    }

    @Test
    fun approvalDoesNotOverwriteTargetsCreatedOrChangedAfterTheDialog() {
        val source = temp.newFolder("source")
        val destination = temp.newFolder("destination")
        val approved = file(source, "approved", "source")
        val unapproved = file(source, "unapproved", "source")
        val ready = file(source, "ready", "move me")
        val changedTarget = file(destination, "approved", "destination")
        val request = StationFileMove.prepare(listOf(item(approved), item(unapproved), item(ready)), destination)
        assertEquals(1, request.conflicts)
        changedTarget.writeText("user edited after confirmation opened")
        file(destination, "unapproved", "new destination")

        val result = StationFileMove.execute(request.copy(overwrite = true), {}, {})

        assertEquals(setOf(ready.path), result.moved)
        assertEquals(2, result.skipped)
        assertEquals("source", approved.readText())
        assertEquals("source", unapproved.readText())
        assertEquals("user edited after confirmation opened", changedTarget.readText())
        assertEquals("new destination", File(destination, "unapproved").readText())
        assertEquals("move me", File(destination, "ready").readText())
        assertNoStationTemps(source, destination)
    }

    @Test
    fun duplicateSourcesAndDroppingOnOriginalPathRetainAllOriginals() {
        val firstParent = temp.newFolder("first")
        val secondParent = temp.newFolder("second")
        val first = file(firstParent, "same", "first source")
        val second = file(secondParent, "same", "second source")
        val destination = temp.newFolder("destination")
        val original = file(destination, "original", "original source")
        val request = StationFileMove.prepare(listOf(item(first), item(second), item(original)), destination)

        val result = StationFileMove.execute(request.copy(overwrite = true), {}, {})

        assertTrue(result.moved.isEmpty())
        assertEquals(3, result.skipped)
        assertFalse(File(destination, "same").exists())
        assertEquals("first source", first.readText())
        assertEquals("second source", second.readText())
        assertEquals("original source", original.readText())
        assertNoStationTemps(firstParent, secondParent, destination)
    }

    @Test
    fun rollbackRecoveryInformationTakesPrecedenceOverOrdinarySkips() {
        val result = StationFileMove.Result(
            emptySet(), 2, listOf("普通的同名跳过"), listOf("恢复副本位于临时路径")
        )
        assertTrue(result.message().contains("恢复副本位于临时路径"))
    }

    private fun item(file: File): TransferStation.Item =
        TransferStation.Item(0, file.path, requireNotNull(TransferStation.identity(file.path)))

    private fun folder(parent: File, name: String): File = File(parent, name).apply { check(mkdir()) }

    private fun file(parent: File, name: String, text: String): File =
        File(parent, name).apply { writeText(text) }

    private fun assertNoStationTemps(vararg parents: File) {
        assertTrue(parents.all { parent -> parent.list().orEmpty().none { it.startsWith(".FileDoctorC-move-") } })
    }
}
