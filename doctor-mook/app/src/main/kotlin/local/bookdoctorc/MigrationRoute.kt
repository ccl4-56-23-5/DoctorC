package local.bookdoctorc

/** Paths in a migration are volume-relative. Neither document grants nor device IDs are portable. */
internal object MigrationRoute {
    fun valid(path: String): Boolean = path.length in 1..1800 && '\\' !in path && ':' !in path &&
        path.split('/').let { parts ->
            parts.size in 2..128 && !parts.first().equals("Android", true) &&
                parts.all { it.isNotBlank() && it != "." && it != ".." && !it.startsWith('.') &&
                    it.toByteArray().size <= 255 && it.none(Char::isISOControl) }
        }

    fun legacy(entry: String, originalName: String? = null): String {
        val module = entry.substringAfter("files/").substringBefore('/')
        val home = when (module) {
            "books" -> "Documents/Books"
            "podcast" -> "Documents/Podcasts"
            "music" -> "Music"
            else -> error("不支持的模块")
        }
        val relative = entry.removePrefix("files/$module/").removePrefix("根目录/")
        val path = if (relative.startsWith("$home/", true)) relative else "$home/$relative"
        // Older writers shortened ZIP entry names. Prefer the complete filename in their record.
        val name = originalName?.takeIf { '/' !in it && valid("files/$it") }
        val result = if (name != null) path.substringBeforeLast('/') + "/" + name else path
        return result.also { require(valid(it)) { "迁移文件中的目录无效" } }
    }

    fun validate(entry: String, path: String): String {
        require(valid(path)) { "迁移包中的保存路径无效" }
        val extension = path.substringAfterLast('.').lowercase()
        require(when {
            entry.startsWith("files/music/") -> MusicStore.isMusic(path)
            entry.startsWith("files/books/") -> extension == "txt" || extension == "epub"
            entry.startsWith("files/podcast/") -> extension == "clm"
            else -> false
        }) { "恢复文件类型与模块不符" }
        return path
    }

    private val audioFolders = setOf("music", "podcasts", "alarms", "notifications", "ringtones", "audiobooks")

    fun collection(path: String, sdk: Int): String? {
        if (sdk < 29) return null
        val root = path.substringBefore('/')
        return when {
            root.lowercase() in audioFolders && MusicStore.isMusic(path) -> "audio"
            root.equals("Download", true) -> "download"
            root.equals("Documents", true) && sdk >= 30 -> "files"
            else -> null
        }
    }

    fun publicPath(path: String): String {
        val root = path.substringBefore('/')
        val standard = when (root.lowercase()) {
            "music" -> "Music"
            "download" -> "Download"
            "documents" -> "Documents"
            "audiobooks" -> "Audiobooks"
            else -> if (root.lowercase() in audioFolders) root.lowercase().replaceFirstChar(Char::uppercaseChar) else root
        }
        return standard + "/" + path.substringAfter('/')
    }

    fun unique(name: String, index: Int) = if (index == 0) name
        else name.substringBeforeLast('.') + " (" + (index + 1) + ")." + name.substringAfterLast('.')
}
