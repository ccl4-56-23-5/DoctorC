package local.bookdoctorc

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.zip.ZipFile

internal class MigrationRestore(private val context: Context) {
    private val library = Library.get(context)
    private val files = SourceFiles(context)
    private val reader = context.getSharedPreferences("reader", Context.MODE_PRIVATE)
    private val clm = context.getSharedPreferences("clm_player", Context.MODE_PRIVATE)
    private val overrides = HashMap<String, Float>()
    private fun objects(rows: JSONArray) = (0 until rows.length()).map(rows::getJSONObject)
    data class Outcome(val count: Int, val alreadyRestored: Boolean,
                       val retry: MigrationArchive? = null, val folder: String? = null) : java.io.Closeable {
        override fun close() { retry?.close() }
    }

    fun run(archive: MigrationArchive, folders: Map<String, Uri>): Outcome = synchronized(MusicStore) {
        val plan = archive
        var retained = false
        try {
            val database = library.writableDatabase
            val id = plan.id
            if (restored(database, id)) return@synchronized Outcome(0, true)
            val mask = plan.mask
            val data = plan.data
            val storage = LibraryStorage(context, folders)
            // Reuse an existing row even if a later tree grant now exposes its MediaStore file as a document.
            storage.remember(buildList {
                for ((module, table) in listOf(ModuleTransfer.BOOKS to "books",
                    ModuleTransfer.PODCAST to "imported_podcasts", ModuleTransfer.MUSIC to "music_items")) {
                    if (mask and module == 0) continue
                    database.rawQuery("SELECT uri FROM $table", null).use { rows ->
                        while (rows.moveToNext()) add(Uri.parse(rows.getString(0)))
                    }
                }
            })
            val resolved = HashMap<String, LibraryStorage.Saved>()
            val covers = HashMap<Long, String>()
            val mappedBooks: Map<Long, Long>
            val podcastAliases = HashMap<String, String>()
            var committed = false
            try {
                ZipFile(plan.file).use { zip ->
                    for (row in plan.entries.values) {
                        val item = checkNotNull(zip.getEntry(row.name))
                        if (row.path == null) {
                            val sha = zip.getInputStream(item).use { MigrationBytes.copy(it, null, row.size) }
                            require(sha == row.digest) { "封面校验失败" }
                            covers[row.name.substringAfter('/').substringBefore('.').toLong()] = row.name
                        } else {
                            resolved[row.name] = storage.write(row.path, row.size, row.digest) { zip.getInputStream(item) }
                        }
                    }
                }
                database.beginTransaction()
                try {
                    mappedBooks = if (mask and ModuleTransfer.BOOKS != 0) mergeBooks(data.getJSONObject("books"), resolved) else emptyMap()
                    if (mask and ModuleTransfer.PODCAST != 0) mergePodcasts(database, data.getJSONObject("podcast"), resolved, podcastAliases)
                    if (mask and ModuleTransfer.MUSIC != 0) mergeMusic(database, data.getJSONArray("music"), data.optJSONArray("music_time"), resolved)
                    database.execSQL("INSERT INTO restored_modules(id) VALUES(?)", arrayOf(id))
                    database.setTransactionSuccessful()
                } finally { database.endTransaction() }
                committed = true
            } finally {
                if (!committed) storage.rollback()
            }
            if (covers.isNotEmpty()) runCatching { ZipFile(plan.file).use { images ->
              for ((original, target) in mappedBooks) runCatching image@{
                val entry = covers[original] ?: return@image
                val book = library.storedBook(target) ?: return@image
                val to = library.cover(book)
                if (!to.exists()) {
                    val bitmap = images.getInputStream(images.getEntry(entry)).use { SourceFiles.bitmap(SourceFiles.bytes(it, 3 * 1024 * 1024), 1024) }
                    if (bitmap != null) try { SourceFiles.storeCover(to, bitmap) } finally { bitmap.recycle() }
                }
            }
            } }
            if (mask and ModuleTransfer.PODCAST != 0) runCatching {
                mergeRecents(data.getJSONObject("podcast").optJSONArray("recents") ?: JSONArray(), podcastAliases)
            }
            if (mask and ModuleTransfer.MUSIC != 0) {
                val default = data.optDouble("musicRate", Double.NaN).toFloat().takeIf { it in .5f..2f }
                MusicRates(context).restore(default, overrides)
            }
            Outcome(resolved.size, false)
        } catch (needed: LibraryStorage.FolderNeeded) {
            retained = true
            Outcome(0, false, plan, needed.root)
        } finally {
            if (!retained) plan.close()
        }
    }

    private fun mergeBooks(data: JSONObject, paths: Map<String, LibraryStorage.Saved>): Map<Long, Long> {
        val mapping = HashMap<String, String>()
        for (row in objects(data.getJSONArray("books"))) {
            val old = row.getString("uri")
            val source = payload(row, paths, "books")
            val new = source.uri.toString()
            row.put("name", source.filename)
            mapping[old] = new
            row.put("uri", new)
        }
        remap(data.getJSONArray("reading_time"), mapping)
        return LocalBackup(context, library, files, reader).merge(data)
    }

    private fun mergePodcasts(db: SQLiteDatabase, data: JSONObject, paths: Map<String, LibraryStorage.Saved>,
                              aliases: MutableMap<String, String>) {
        for (row in objects(data.getJSONArray("items"))) {
            val source = payload(row, paths, "podcast")
            val (uri, size) = source
            val original = row.getString("uri")
            aliases[original] = uri.toString()
            db.insertWithOnConflict("imported_podcasts", null, ContentValues().apply {
                put("uri", uri.toString())
                put("name", source.filename)
                put("folder", source.folder)
                put("folder_id", source.parentId)
                put("bytes", size)
                put("modified", row.getLong("modified"))
            }, SQLiteDatabase.CONFLICT_IGNORE)
        }
        val listening = data.getJSONArray("listening_time")
        remap(listening, aliases)
        for (row in objects(listening)) {
            val day = java.time.LocalDate.parse(row.getString("day")).toString()
            val album = row.getString("album")
            require(album.matches(Regex("[0-9a-f]{32}"))) { "播客记录编号无效" }
            db.execSQL("INSERT OR IGNORE INTO listening_time(day,album,uri,title,ms) VALUES(?,?,?,?,0)",
                arrayOf(day, album, row.getString("uri"), row.getString("title")))
            db.execSQL("UPDATE listening_time SET ms=MAX(ms,?),uri=? WHERE day=? AND album=?",
                arrayOf(row.getLong("ms").coerceAtLeast(0), row.getString("uri"), day, album))
        }
        val saved = data.getJSONObject("progress")
        for (key in saved.keys()) {
            val progress = saved.getString(key)
            if (key.matches(Regex("[0-9a-f]{32}")) && progress.matches(Regex("[0-9]{1,6}\\|[0-9]{1,18}\\|(saved|fresh)"))) {
                db.execSQL("INSERT OR IGNORE INTO migration_clm_resume(album,progress) VALUES(?,?)", arrayOf(key, progress))
            }
        }
    }

    private fun mergeMusic(db: SQLiteDatabase, rows: JSONArray, times: JSONArray?,
                           paths: Map<String, LibraryStorage.Saved>) {
        val aliases = HashMap<String, String>()
        for (row in objects(rows)) {
            val source = payload(row, paths, "music")
            val (uri, size) = source
            val name = source.filename
            require(MusicStore.isMusic(name)) { "音乐文件类型无效" }
            aliases[row.getString("payload")] = uri.toString()
            val custom = row.optDouble("rate", Double.NaN).toFloat()
            if (custom in .5f..2f) overrides[uri.toString()] = custom
            db.execSQL("""UPDATE music_items SET active=1, imported=1, plays=MAX(plays,?),
                position=CASE WHEN last_played<? THEN ? ELSE position END, last_played=MAX(last_played,?)
                WHERE uri=?""", arrayOf<Any>(row.getInt("plays"),row.getLong("last_played"),row.getLong("position").coerceAtLeast(0),
                    row.getLong("last_played"), uri.toString()))
            db.insertWithOnConflict("music_items", null, ContentValues().apply {
                put("uri", uri.toString())
                put("name", name)
                put("folder", source.folder)
                put("folder_id", source.parentId)
                put("bytes", size)
                put("modified", row.getLong("modified"))
                put("added", row.getLong("added").coerceAtLeast(0))
                put("position", row.getLong("position").coerceAtLeast(0))
                put("plays", row.getInt("plays").coerceAtLeast(0))
                put("last_played", row.getLong("last_played").coerceAtLeast(0))
                put("imported", 1)
            }, SQLiteDatabase.CONFLICT_IGNORE)
        }
        for (row in objects(times ?: JSONArray())) {
            val uri = aliases[row.getString("payload")] ?: throw IOException("找不到音乐记录对应的文件")
            val day = java.time.LocalDate.parse(row.getString("day")).toString()
            val ms = row.getLong("ms")
            require(ms in 1..93_600_000L) { "音乐播放时间无效" }
            db.execSQL("INSERT OR IGNORE INTO music_time(day,uri,ms) VALUES(?,?,?)", arrayOf<Any>(day, uri, ms))
            db.execSQL("UPDATE music_time SET ms=MAX(ms,?) WHERE day=? AND uri=?", arrayOf<Any>(ms, day, uri))
        }
    }

    private fun mergeRecents(source: JSONArray, aliases: Map<String, String>) {
        remap(source, aliases)
        val known = HashSet<String>()
        val combined = JSONArray()
        val original = runCatching { JSONArray(clm.getString("recent_albums", "[]") ?: "[]") }.getOrDefault(JSONArray())
        for (row in objects(original) + objects(source)) {
            val id = row.optString("id")
            if (combined.length() >= 64) break
            if (id.isNotEmpty() && known.add(id)) combined.put(row)
        }
        clm.edit().putString("recent_albums", combined.toString()).apply()
    }

    private fun remap(rows: JSONArray, mapping: Map<String, String>) {
        for (row in objects(rows)) mapping[row.optString("uri")]?.let { row.put("uri", it) }
    }

    private fun payload(row: JSONObject, paths: Map<String, LibraryStorage.Saved>, module: String): LibraryStorage.Saved {
        val path = row.getString("payload")
        require(path.startsWith("files/$module/")) { "迁移项目所属模块无效" }
        return paths[path] ?: throw IOException("迁移项目缺少源文件")
    }

    private fun restored(db: SQLiteDatabase, id: String): Boolean =
        db.rawQuery("SELECT 1 FROM restored_modules WHERE id=?", arrayOf(id)).use { it.moveToFirst() }

}
