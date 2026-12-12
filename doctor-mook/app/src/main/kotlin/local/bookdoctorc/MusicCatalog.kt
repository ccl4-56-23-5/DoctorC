package local.bookdoctorc

import kotlin.random.Random

/** Sorted and indexed off the UI thread. The player and all track views consume one snapshot. */
internal class MusicCatalog(
    val songs: List<MusicStore.Song>, val added: Boolean, val descending: Boolean, seed: Long
) {
    val first = songs.shuffled(Random(seed)).take(10)
    val albums = MusicStore.playlists(songs, added, descending)
    val byFolder = albums.associateBy { it.id }
    val byUri = songs.associateBy { it.key }
    val queue = MusicQueue.Index(albums.map { album -> album.songs.map { it.key } })

    fun sameOrder(other: MusicCatalog): Boolean =
        albums.size == other.albums.size && albums.indices.all { i ->
            val a = albums[i]
            val b = other.albums[i]
            a.id == b.id && a.path == b.path && a.songs.size == b.songs.size &&
                a.songs.indices.all { j -> a.songs[j].revision == b.songs[j].revision }
        }
}
