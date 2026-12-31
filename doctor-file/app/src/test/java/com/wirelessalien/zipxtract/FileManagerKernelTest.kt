package com.wirelessalien.zipxtract
import com.wirelessalien.zipxtract.nativeui.FileManagerKernel
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
class FileManagerKernelTest {
    @get:Rule val temp=TemporaryFolder()
    @Test fun createsEmptyFileWithoutReplacingExistingItemsOrEscapingDirectory() {
        val parent = temp.newFolder("folder")
        val created = FileManagerKernel.createFile(parent, "说明.txt")
        assertTrue(created.isFile)
        assertEquals(0L, created.length())
        created.writeText("original")
        assertThrows(java.io.IOException::class.java) { FileManagerKernel.createFile(parent, created.name) }
        assertEquals("original", created.readText())
        assertThrows(java.io.IOException::class.java) { FileManagerKernel.createFile(temp.root, parent.name) }
        for (name in listOf("..", "", "  ", "../out", "sub/child", "sub\\child"))
            assertThrows(IllegalArgumentException::class.java) { FileManagerKernel.createFile(parent, name) }
    }
    @Test fun copyPreservesOriginalAndContents(){
        val src=temp.newFolder("src");File(src,"空").mkdir();File(src,"a.txt").writeText("data")
        val dst=temp.newFolder("dst");FileManagerKernel.copyOrMove(listOf(src.path),dst,false)
        assertEquals("data",File(dst,"src/a.txt").readText());assertTrue(File(dst,"src/空").isDirectory);assertTrue(src.exists())
    }
    @Test fun verifiedMoveDeletesOnlyOriginal(){
        val src=temp.newFile("a.txt").apply{writeText("data")};val dst=temp.newFolder("dst")
        assertTrue(FileManagerKernel.copyOrMove(listOf(src.path),dst,true).isEmpty());assertFalse(src.exists());assertEquals("data",File(dst,"a.txt").readText())
    }
    @Test fun copyNeverOverwritesExisting(){
        val src=temp.newFile("a.txt").apply{writeText("source")};val dst=temp.newFolder("dst");File(dst,"a.txt").writeText("keep")
        assertThrows(java.io.IOException::class.java){FileManagerKernel.copyOrMove(listOf(src.path),dst,true)}
        assertEquals("keep",File(dst,"a.txt").readText());assertTrue(src.exists())
    }
    @Test fun destinationInsideSourceIsRejected(){val src=temp.newFolder("src");val dst=File(src,"nested").apply{mkdir()};assertThrows(java.io.IOException::class.java){FileManagerKernel.copyOrMove(listOf(src.path),dst,true)};assertTrue(src.exists())}
    @Test fun cancelledCopyIsUnpublishedAndRetryWorks() {
        val src=temp.newFile("movie.mp4").apply { writeBytes(ByteArray(1024*1024) { 7 }) }
        val dst=temp.newFolder("out")
        var part:File?=null
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            FileManagerKernel.copyOrMove(listOf(src.path),dst,false,
                check={ if((part?.length() ?: 0L)>=65536) throw java.util.concurrent.CancellationException() },
                onCreated={part=it})
        }
        assertTrue(dst.list().orEmpty().isEmpty())
        FileManagerKernel.copyOrMove(listOf(src.path),dst,false)
        assertArrayEquals(src.readBytes(),File(dst,src.name).readBytes())
    }
    @Test fun nestedFailureDoesNotExposeRootOrReplaceLateConflict() {
        val src=temp.newFolder("tree")
        File(src,"item").writeText("data")
        val dst=temp.newFolder("out")
        val other=File(dst,"tree")
        assertThrows(java.io.IOException::class.java) {
            FileManagerKernel.copyOrMove(listOf(src.path),dst,false,progress={ if(!other.exists()) other.writeText("original") })
        }
        assertEquals("original",other.readText())
        assertEquals(listOf("tree"),dst.list().orEmpty().toList())
    }
    @Test fun desktopNamesAreCheckedOnlyForDesktopTransfers() {
        for (name in listOf("CON.txt","a:b","report.","a?b","Lpt1","bad*name"))
            assertFalse(com.wirelessalien.zipxtract.lan.LanTreePlan.desktopName(name))
        assertTrue(com.wirelessalien.zipxtract.lan.LanTreePlan.desktopName("我的文件 (2).txt"))
    }
    @Test fun renameRejectsTraversal(){val f=temp.newFile("a");assertThrows(IllegalArgumentException::class.java){FileManagerKernel.rename(f,"../b")};assertTrue(f.exists())}
}
