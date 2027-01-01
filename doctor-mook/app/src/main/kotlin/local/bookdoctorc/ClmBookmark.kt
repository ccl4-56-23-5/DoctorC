package local.bookdoctorc

/** Keep the album cursor compatible with old players. Chapter keys travel in the same
 * migration map, where older readers ignore keys other than the bare album ID. */
internal data class ClmBookmark(val index: Int, val offset: Long?) {
    fun write(album: String, put: (String, String) -> Unit) {
        val value = if (offset == null) "$index|0|fresh" else "$index|$offset|saved"
        put(album, value)
        put(key(album, index), value)
    }

    companion object {
        private val albumId = Regex("[0-9a-f]{32}")
        private val record = Regex("""([0-9]{1,6})\|([0-9]{1,18})\|(saved|fresh)""")

        fun key(album: String, index: Int) = "$album:$index"

        fun parse(value: String?): ClmBookmark? {
            val (track, millis, state) = record.matchEntire(value ?: return null)?.destructured ?: return null
            return ClmBookmark(track.toInt(), if (state == "saved") millis.toLong() else null)
        }

        fun canImport(name: String, value: String): Boolean {
            val album = name.substringBefore(':')
            if (!albumId.matches(album)) return false
            val mark = parse(value) ?: return false
            return name == album || name == key(album, mark.index)
        }
    }
}
