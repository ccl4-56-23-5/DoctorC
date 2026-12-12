package local.bookdoctorc

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class Release42Test {
    @Test fun nestedAndLegacyRoutes() {
        val entry = "files/music/Acoustic/Disc 2/02.Song.FLAC"
        assertEquals("Music/Acoustic/Disc 2/02.Song.FLAC", MigrationRoute.legacy(entry))
        val path = "Music/原声集/现场/第1辑/02.Song.FLAC"
        assertEquals(path, MigrationRoute.validate(entry, path))
        assertEquals("Music/A.wav", MigrationRoute.legacy("files/music/Music/A.wav"))
        assertEquals("Documents/Books/书.txt", MigrationRoute.legacy("files/books/根目录/书.txt"))
        assertEquals("Documents/Podcasts/节目/1.clm", MigrationRoute.legacy("files/podcast/节目/1.clm"))
    }

    @Test fun preserveLongFileNamesInOlderArchives() {
        val original = "a".repeat(92) + ".flac"
        val short = "files/music/Live/" + original.take(75)
        assertEquals("Music/Live/$original", MigrationRoute.legacy(short, original))
        assertEquals("Music/Session/a.wav", MigrationRoute.publicPath("music/Session/a.wav"))
        assertEquals("Download/a.clm", MigrationRoute.publicPath("download/a.clm"))
        assertEquals("Music/Live/ok.mp3", MigrationRoute.legacy("files/music/Live/ok.mp3","../escape.mp3"))
    }

    @Test fun rejectInvalidPathsAndModuleMismatch() {
        for (unsafe in listOf("Music//x.wav", "Music/../x.mp3", "Music/./x.wav", "/x.wav",
            "Music/.hidden/x.flac", "Music/Android:bad.wav", "AnDroid/data/x.wav", "Music/a\\b.wav",
            "Music/" + "界".repeat(90) + ".wav", "Music/\nx.mp3", "Music/Book.epub")) {
            assertThrows(IllegalArgumentException::class.java) {
                MigrationRoute.validate("files/music/Album/y.mp3", unsafe)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            MigrationRoute.validate("files/podcast/file.clm", "Documents/X.txt")
        }
    }

    @Test fun publicCollectionsOrExplicitGrant() {
        assertEquals("audio", MigrationRoute.collection("Music/a/b.flac", 35))
        assertEquals("audio", MigrationRoute.collection("music/a/b.MP3", 29))
        assertEquals("files", MigrationRoute.collection("Documents/Study/1.epub", 30))
        assertEquals("download", MigrationRoute.collection("Download/Study/2.clm", 29))
        assertNull(MigrationRoute.collection("Music/Album/a.wav", 28))
        assertNull(MigrationRoute.collection("Library/Focus/a.wav", 35))
        assertNull(MigrationRoute.collection("Music/test.clm", 35))
        assertEquals("a.b (2).wav", MigrationRoute.unique("a.b.wav", 1))
    }

    @Test fun verifyBytesAndRejectSizeMismatch() {
        val stream = ByteArrayOutputStream()
        val hash = MigrationBytes.copy("abc".byteInputStream(), stream, 3)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash)
        assertEquals("abc", stream.toString("UTF-8"))
        for (size in listOf(2L,4L)) assertThrows(IllegalArgumentException::class.java) {
            MigrationBytes.copy("abc".byteInputStream(), null, size)
        }
    }

    @Test fun scopeAndDisplay() {
        assertEquals(1.25f, MusicRates.resolve(1.25f, null))
        assertEquals(1.75f, MusicRates.resolve(1.25f, 1.75f))
        assertEquals("1×", MusicRates.title(MusicRates.valid(Float.NaN)))
        assertEquals("1.5×", MusicRates.title(1.5f))
        assertEquals(.5f, MusicRates.valid(.1f))
        assertEquals(2f, MusicRates.valid(3f))
    }

    @Test fun tabSelectionTracksMeasuredEdgesAndRtl() {
        val geometry = DockGeometry()
        geometry.reset(3)
        for (reverse in listOf(false,true)) {
            geometry.cell(if (reverse) 2 else 0, 10f, 100f)
            geometry.cell(1, 100f, 210f)
            geometry.cell(if (reverse) 0 else 2, 210f, 290f)
            for (point in listOf(0f,.25f,1f,1.75f,2f))
                assertEquals(point,geometry.at(geometry.center(point)),.001f)
            assertEquals(155f,geometry.center(1f))
            assertEquals(110f,geometry.width(1f))
            assertEquals(if (reverse) 0f else 2f, geometry.at(300f))
        }
        geometry.reset(1)
        geometry.cell(0, 5f, 110f)
        assertEquals(57.5f, geometry.center(2f))
        assertEquals(0f, geometry.at(0f))
    }
}
