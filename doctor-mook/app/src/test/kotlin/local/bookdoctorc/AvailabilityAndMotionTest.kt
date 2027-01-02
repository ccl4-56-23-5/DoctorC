package local.bookdoctorc

import android.provider.DocumentsContract.Document
import com.example.clmplayer.StorageVisibility
import org.junit.Assert.*
import org.junit.Test

class AvailabilityAndMotionTest {
    @Test fun keepCheckedCardsWhenTheFullScanReranksAfterATrashChange() {
        val ranked = listOf("new", "b", "d", "e")
        val available = setOf("a", "b", "d", "e", "new")
        assertEquals(listOf("a", "b", "new", "d"),
            MusicCatalog.finishRecommendations(listOf("a", "gone", "b"), ranked, available))
        assertEquals(ranked, MusicCatalog.finishRecommendations(listOf("gone"), ranked, available))
        assertTrue(MusicCatalog.finishRecommendations(listOf("a"), emptyList(), emptySet()).isEmpty())
    }

    @Test fun separatesRestorableFilesFromOrdinaryDeletableFiles() {
        assertTrue(StorageVisibility.discarded("123", "原名.mp3", trashed = true))
        assertTrue(StorageVisibility.discarded("123", "原名.clm", Document.FLAG_SUPPORTS_RESTORE or 1))
        assertFalse(StorageVisibility.discarded("123", "书.txt",
            Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_TRASH))
    }

    @Test fun rejectsRenamedCopiesAndNestedTrashWithoutGuessingFromOrdinaryTitles() {
        for (path in listOf(".trashed-1850023135-播客.clm", "primary:Music/.TRASHED-1900103000-A.flac",
            "primary:.Trash-1000/files/a.txt", "primary:Music/.FilesByGoogleTrash/ep/1.clm",
            "primary:.trash-storage/MookQA/Books/Memo1.txt", "primary:.trash-storage",
            "D:\\音乐\\.RecycleBin\\已删除.mp3", "primary:书架/.trashBin", "primary:.TrashStorage/files/book.epub",
            "primary:Music/.fileExplorerTrash/cache", "primary:Music/\$RECYCLE.BIN/01.m4a")) {
            assertTrue(path, StorageVisibility.discarded(path, "正常文件.mp3"))
            assertTrue(path, StorageVisibility.discarded("opaque", path))
        }
        for (path in listOf("primary:Music/Trash/01-Deleted.mp3", "primary:回收站/歌名.flac",
            ".藏书/小说.epub", "primary:播客/.trash-talk.clm", "not.trashed-123-01.mp3", ".trash-storage2/a.flac",
            "primary:Music/.trashed-song.mp3", ".recyclebin-live/节目.clm", "原文件名.trashed-5-a.txt"))
            assertFalse(path, StorageVisibility.discarded(path, null))
    }

    @Test fun nothingCastsAFullShadowWhileLyricsOrGapsAreVisible() {
        assertEquals(1f, ArtworkMotion.shadow(0f), 0f)
        assertEquals(1f, ArtworkMotion.dissolve(1f), 0f)
        for (i in 0..1000) {
            val p = i / 1000f
            assertTrue(ArtworkMotion.shadow(p) == 0f || ArtworkMotion.dissolve(p) == 0f)
            assertTrue(ArtworkMotion.dissolve(p) in 0f..1f && ArtworkMotion.shadow(p) in 0f..1f)
        }
    }

    @Test fun frameAndPictureArriveTogetherWithOddOrUnequalLetterboxing() {
        for (gap in listOf(0, 1, 19, 83, 288)) for (scale in listOf(.16f,.5f,.73f,1f,1.1f)) {
            for (step in 0..100) {
                val p = step / 100f
                val projected = gap * FullscreenMotion.insetScale(p, scale)
                assertEquals(gap * (1f-p), projected * scale, .0001f)
            }
        }
        for (target in listOf(303, 921, 1064)) for (size in listOf(761, 1080, 1920)) {
            val width = 2161
            val left = (width-size)/2
            val x = FullscreenMotion.translation(73,-511,width,left,size,target,0f)
            val start = -511 + width*.5f + x + (left-width*.5f) * target/size
            assertEquals(73f, start, .001f)
            assertEquals(0f, FullscreenMotion.translation(73,-511,width,left,size,target,1f),0f)
        }
    }

    @Test fun bothShelvesStaggerTheirRowsAndRebound() {
        val positions = (0..4).map { SeriesMotion.position(1f, 0f, it, 165f) }
        assertTrue(positions.zipWithNext().all { (a, b) -> a < b })
        assertTrue(positions.last() - positions.first() > .95f)
        // Successive rows take longer even when their initial delay is removed.
        val speeds = (0..4).map { SeriesMotion.position(1f, 0f, it, 80f + it * SeriesMotion.LAG) }
        assertTrue(speeds.zipWithNext().all { (a, b) -> a < b })
        assertEquals(1, SeriesMotion.layer(10, 170))
        assertEquals(2, SeriesMotion.layer(180, 170))
        assertEquals(4, SeriesMotion.layer(12000, 170))
        for (layer in 0..4) {
            val values = (0..SeriesMotion.TOTAL).map { SeriesMotion.position(1f, 0f, layer, it.toFloat()) }
            assertEquals(1f, values.first(), 0f)
            assertEquals(0f, values.last(), 0f)
            assertTrue(values.min() in -.08f..-.065f)
            for (value in values) {
                assertEquals(value, SeriesMotion.position(value,-1f,layer,0f),0f)
                assertEquals(value, SeriesMotion.position(value,1f,layer,0f),0f)
            }
        }
    }
}
