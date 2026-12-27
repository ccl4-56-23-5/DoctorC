package local.bookdoctorc

import org.junit.Assert.*
import org.junit.Test

class PlaybackPresentationTest {
    @Test fun recentMusicIsIndependentOfTheMiniPlayer() {
        val library = setOf("old", "heard", "pending")
        assertEquals("heard", PlaybackPresentation.recentMusic(sequenceOf("heard", "old"), "old", library))
        assertEquals(ModuleTabs.PODCAST, PlaybackPresentation.module(false, true, true))
        assertEquals("heard", PlaybackPresentation.recentMusic(sequenceOf("removed", "heard"), null, library))
    }

    @Test fun musicShortcutWorksWithOnlyAnOldPreferenceButNeverInventsAListen() {
        val library = setOf("first", "last")
        assertNull(PlaybackPresentation.recentMusic(emptySequence(), null, library))
        assertNull(PlaybackPresentation.recentMusic(sequenceOf("missing"), "missing", library))
        assertEquals("last", PlaybackPresentation.recentMusic(emptySequence(), "last", library))
    }

    @Test fun musicCatalogCannotStealTheRestoredPodcast() {
        for (songReady in listOf(false, true)) {
            assertEquals(-1, PlaybackPresentation.module(false, songReady, false))
            assertEquals(ModuleTabs.PODCAST, PlaybackPresentation.module(false, songReady, true))
        }
    }

    @Test fun coldNotificationMustNeverBrieflyShowAnOldPodcast() {
        for (podcastReady in listOf(false, true)) {
            assertEquals(-1, PlaybackPresentation.module(true, false, podcastReady))
            assertEquals(ModuleTabs.MUSIC, PlaybackPresentation.module(true, true, podcastReady))
        }
    }

    @Test fun everyStudioExtensionIsPresentationOnly() {
        val suffixes = "mp3 m4a aac wav flac ogg opus wma aiff aif ape alac ac3 amr mp2 mka mp4 m4v mkv webm mov"
        for (extension in suffixes.split(" ")) {
            assertEquals("第2集 1.5", chapterTitle("  第2集 1.5 .${extension.uppercase()}  "))
        }
        assertEquals("圆桌会谈.mp3", chapterTitle("圆桌会谈.mp3.mp4"))
        assertEquals("未命名音轨", chapterTitle(".MP4"))
        assertEquals("未命名音轨", chapterTitle("   "))
    }

    @Test fun titlesKeepSemanticDotsAndUnrelatedSuffixes() {
        for (name in listOf("第1.5集", "序章.5", "s.01.end", "FLAC", "第一节.mp4（终）", "01.后记", "v2.3"))
            assertEquals(name, chapterTitle(name))
    }

    @Test fun directoryOnlyHidesTheNumberAlreadyInItsOwnColumn() {
        assertEquals("海风与灯塔", PlaybackPresentation.directoryTitle("01 海风与灯塔", 0))
        assertEquals("复古电台", PlaybackPresentation.directoryTitle("01.复古电台", 0))
        assertEquals("回到1.5号月台", PlaybackPresentation.directoryTitle("03　回到1.5号月台", 2))
        assertEquals("第12站", PlaybackPresentation.directoryTitle("012、第12站", 11))
        for (title in listOf("01.5号月台", "1.5号月台", "01", "02 未知旅途", "1号线", "2026 新年", "01."))
            assertEquals(title, PlaybackPresentation.directoryTitle(title, 0))
    }

    @Test fun openingAnotherArchiveNeverLeaksThePreviousChapter() {
        val previous = listOf("前言", "昨天的火车")
        assertNull(PlaybackPresentation.chapter(true, null, previous, 1))
        assertEquals("今天", PlaybackPresentation.chapter(true, "今天", previous, 1))
        assertEquals("明天", PlaybackPresentation.chapter(false, "今天", listOf("明天"), 0))
        assertNull(PlaybackPresentation.chapter(false, null, previous, -1))
        assertNull(PlaybackPresentation.chapter(false, null, previous, previous.size))
    }

    @Test fun pausedTimelineOnlyTrustsTheSavedChapter() {
        assertEquals(180000L, PlaybackPresentation.restoredLength(true, 1, 1, 180000, 6000))
        assertEquals(0L, PlaybackPresentation.restoredLength(true, 0, 1, 180000, 6000))
        assertEquals(0L, PlaybackPresentation.restoredLength(false, 1, 1, 180000, 0))
        assertEquals(0L, PlaybackPresentation.restoredLength(true, 1, 1, 16000, 20000))
        assertEquals(0L, PlaybackPresentation.restoredLength(true, 1, 1, -1, 0))
    }

    @Test fun fixedInlineFrameUsesCardCurvatureAtTheOriginalNominalSize() {
        assertEquals(18, CardGeometry.VIDEO_RADIUS_DP)
        for (density in listOf(1f, 2f, 2.625f, 3.5f)) {
            val radius = CardGeometry.VIDEO_RADIUS_DP * density
            assertEquals(18f * density * CardGeometry.SCALE, CardGeometry.videoExtent(radius), .001f)
            assertEquals(0f, CardGeometry.videoExtent(0f), 0f)
            for (scale in listOf(.35f, .7f, 1f)) {
                assertEquals(CardGeometry.videoExtent(radius) * scale, CardGeometry.videoExtent(radius * scale), .001f)
            }
        }
    }
}
