package local.bookdoctorc

import java.util.Locale

/** Display names only. Never modify CLM entries, MIME types or resume keys. */
private val chapterExtensions = setOf(
    "mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "wma", "aiff", "aif",
    "ape", "alac", "ac3", "amr", "mp2", "mka", "mp4", "m4v", "mkv", "webm", "mov",
    "m4b", "oga", "weba", "3gp", "avi", "flv", "ts", "m2ts", "mpg", "mpeg", "wmv"
)

internal fun chapterTitle(name: String): String {
    val value = name.trim()
    val suffix = value.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return (if (suffix in chapterExtensions) value.substringBeforeLast('.').trimEnd() else value)
        .ifEmpty { "未命名音轨" }
}

/** Music and CLM restore independently. A faster library must not become the active one. */
internal object PlaybackPresentation {
    // Only actually heard music can enter this shortcut, independently of the active module.
    fun recentMusic(historyNewestFirst: Sequence<String>, last: String?, available: Set<String>): String? =
        historyNewestFirst.firstOrNull { it in available } ?: last?.takeIf { it in available }

    private val numberedTitle = Regex("""^([0-9]+)(?:[ \t　]+|[.．、](?![0-9])[ \t　]*)(\S.*)$""")

    /** The directory already has a number column. A decimal or a different number belongs to the title. */
    @JvmStatic fun directoryTitle(title: String, index: Int): String {
        val parts = numberedTitle.matchEntire(title) ?: return title
        return if (parts.groupValues[1].toIntOrNull() == index + 1) parts.groupValues[2] else title
    }

    @JvmStatic fun module(musicSelected: Boolean, hasSong: Boolean, hasPodcast: Boolean): Int = when {
        musicSelected -> if (hasSong) ModuleTabs.MUSIC else -1
        hasPodcast -> ModuleTabs.PODCAST
        else -> -1
    }

    fun chapter(opening: Boolean, preview: String?, titles: List<String>, index: Int): String? =
        if (opening) preview else titles.getOrNull(index)

    fun restoredLength(saved: Boolean, index: Int, heard: Int, length: Long, position: Long): Long =
        if (saved && index == heard && length > 0 && position in 0..length) length else 0L
}
