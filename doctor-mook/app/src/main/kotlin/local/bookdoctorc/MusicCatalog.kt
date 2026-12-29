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

    /** Bind and prefetch the very same recommendation order, even for a large library. */
    fun recommendations(history: List<MusicStore.Song>, current: String?): List<MusicStore.Song> {
        val heard = history.asSequence().filter { it.key in byUri }.take(30).toList()
        val skipped = heard.mapTo(HashSet()) { it.key }
        if (current != null) skipped.add(current)
        val affinity = heard.groupingBy { it.folderId }.eachCount()
        val day = System.currentTimeMillis() / 86400000L
        val order = compareBy<MusicStore.Song>({ it.key !in skipped }, { it.key != current },
            { affinity[it.folderId] ?: 0 }, { Random(it.key.hashCode().toLong() xor day).nextInt() })
        val best = java.util.PriorityQueue(12, order)
        for (song in songs) {
            if (best.size == 12 && order.compare(song, best.peek()) <= 0) continue
            if (best.size == 12) best.poll()
            best.add(song)
        }
        return best.sortedWith(order.reversed())
    }

    fun sameOrder(other: MusicCatalog): Boolean =
        albums.size == other.albums.size && albums.indices.all { i ->
            val a = albums[i]
            val b = other.albums[i]
            a.id == b.id && a.path == b.path && a.songs.size == b.songs.size &&
                a.songs.indices.all { j -> a.songs[j].revision == b.songs[j].revision }
        }

    companion object {
        /** Only keep cards that are still present. Bind them to the final catalog's objects. */
        fun finishRecommendations(shown: List<String>, ranked: List<String>, available: Set<String>): List<String> =
            (shown.asSequence() + ranked.asSequence()).filter { it in available }.distinct().take(ranked.size).toList()
    }
}
