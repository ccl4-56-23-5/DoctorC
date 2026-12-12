package local.bookdoctorc

import kotlin.math.sqrt
import kotlin.random.Random

internal class MusicQueue(private val random: Random = Random.Default) {
    enum class Mode(val label: String) {
        SEQUENCE("顺序播放"), LOOP("列表循环"), SMALL("小随机"), LARGE("大随机")
    }
    private val heard = HashSet<String>()

    fun mark(id: String) { heard.add(id) }

    class Index(val lists: List<List<String>>) {
        val positions = buildMap {
            for ((group, songs) in lists.withIndex())
                for ((index, song) in songs.withIndex()) putIfAbsent(song, group to index)
        }
    }

    fun next(lists: List<List<String>>, current: String, mode: Mode, plays: (String) -> Int, commit: Boolean) =
        next(Index(lists), current, mode, plays, commit)

    fun next(index: Index, current: String, mode: Mode, plays: (String) -> Int, commit: Boolean): String? {
        val (group, position) = index.positions[current] ?: (-1 to -1)
        val list = index.lists.getOrNull(group).orEmpty()
        if (mode == Mode.SEQUENCE) {
            list.getOrNull(position + 1)?.let { return it }
            for (i in group + 1 until index.lists.size) index.lists[i].firstOrNull()?.let { return it }
            return null
        }
        if (mode == Mode.LOOP) return list.getOrNull(position + 1) ?: list.firstOrNull()
        val source = if (mode == Mode.SMALL) list.asSequence() else index.positions.keys.asSequence()
        val available = source.filter { it != current && it !in heard }
        if (!commit) return available.firstOrNull()
        val candidates = available.distinct().toList()
        if (candidates.isEmpty()) return null
        val weights = candidates.map { 1.0 + sqrt(plays(it).coerceAtLeast(0).toDouble()).coerceAtMost(7.0) }
        var point = random.nextDouble(weights.sum())
        val selected = weights.indexOfFirst { weight -> point -= weight; point < 0 }
        return candidates[if (selected >= 0) selected else candidates.lastIndex].also(::mark)
    }
}
