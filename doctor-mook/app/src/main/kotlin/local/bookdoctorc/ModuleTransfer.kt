package local.bookdoctorc

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import com.example.clmplayer.LibraryItem
import com.example.clmplayer.LibraryScanner
import com.example.clmplayer.StorageVisibility
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class ModuleTransfer(private val context: Context, private val library: Library,
                              private val files: SourceFiles) {
    private data class Source(val uri: Uri, val path: String, val name: String)
    private val storage = LibraryStorage(context)
    private val rates = MusicRates(context)
    private val clm = context.getSharedPreferences("clm_player", Context.MODE_PRIVATE)
    private val transferDir get() = File(context.cacheDir, "module-transfers")

    fun pack(mask: Int, podcastTree: Uri?, musicTree: Uri?, openPodcasts: List<LibraryItem>): File {
        require(mask and ALL == mask && mask != 0) { "请选择要迁移的模块" }
        val database = library.writableDatabase
        if (mask and MUSIC != 0)
            MusicStore.scan(context, database, musicTree, CancellationSignal())
        val records = JSONObject().put("format", "BookDoctorC").put("schema", 2).put("id", UUID.randomUUID().toString())
            .put("modules", mask)
        val sources = mutableListOf<Source>()
        val used = HashSet<String>()
        val bookCovers = mutableListOf<Pair<Long, File>>()

        if (mask and BOOKS != 0) {
            BookAvailability.refresh(context, database, CancellationSignal())
            val layout = JSONObject()
            database.beginTransactionNonExclusive()
            try {
                for (table in bookTables) layout.put(table, when (table) {
                    "books" -> LocalBackup.rows(database, "available_books")
                    "bookmarks" -> LocalBackup.rows(database, table, "book IN (SELECT id FROM available_books)")
                    else -> LocalBackup.rows(database, table)
                })
                for (book in library.allBooks()) {
                    val cover = library.cover(book)
                    if (cover.isFile) bookCovers += book.id() to cover
                }
                database.setTransactionSuccessful()
            } finally { database.endTransaction() }
            val paths = HashMap<String, String>()
            for (row in objects(layout.getJSONArray("books"))) {
                val uri = row.getString("uri")
                val path = paths.getOrPut(uri) {
                    allocate("books", "", row.getString("name"), used).also { sources += Source(Uri.parse(uri), it, row.getString("name")) }
                }
                row.put("payload", path)
            }
            records.put("books", layout)
        }

        if (mask and PODCAST != 0) {
            val rows = JSONArray()
            val candidates = (availablePodcasts(context, database, CancellationSignal()) + (podcastTree?.let {
                LibraryScanner.scan(context, it, CancellationSignal())
            } ?: emptyList()) + openPodcasts.filter { it.name.endsWith(".clm", true) &&
                StorageVisibility.available(context.contentResolver, it.uri, null) != false &&
                MusicStore.readable(context, it.uri) }).distinctBy { LibraryStorage.identity(context, it.uri) }
            for (item in candidates) {
                val path = allocate("podcast", item.folder, item.name, used)
                sources += Source(item.uri, path, item.name)
                rows.put(JSONObject().put("payload", path).put("uri", item.uri.toString()).put("name", item.name)
                    .put("folder", item.folder).put("folder_id", item.folderId).put("modified", item.modified))
            }
            val progress = JSONObject()
            database.query("migration_clm_resume", null, null, null, null, null, null).use { cursor ->
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0)
                    val value = cursor.getString(1)
                    if (ClmBookmark.canImport(key, value)) progress.put(key, value)
                }
            }
            for ((key, value) in clm.all) {
                if (!key.startsWith("resume:") || value !is String) continue
                val name = key.removePrefix("resume:")
                if (ClmBookmark.canImport(name, value)) progress.put(name, value)
                else if (ClmBookmark.obsoleteChapter(name, value)) progress.remove(name)
            }
            val recents = runCatching { JSONArray(clm.getString("recent_albums", "[]") ?: "[]") }.getOrDefault(JSONArray())
            records.put("podcast", JSONObject().put("items", rows)
                .put("listening_time", LocalBackup.rows(database, "listening_time")).put("recents", recents)
                .put("progress", progress))
        }

        if (mask and MUSIC != 0) {
            val rows = JSONArray()
            val musicPaths = HashMap<String, String>()
            for (song in MusicStore.songs(database)) {
                val path = allocate("music", song.folder, song.name, used)
                sources += Source(song.uri, path, song.name)
                musicPaths[song.key] = path
                rows.put(JSONObject().put("payload", path).put("name", song.name).put("folder", song.folder)
                    .put("folder_id", song.folderId).put("modified", song.modified)
                    .put("rate", rates.overrideOf(song.key)).put("added", song.added).put("plays", song.plays)
                    .put("last_played", song.lastPlayed).put("position", song.position))
            }
            val times = JSONArray()
            database.query("music_time", null, null, null, null, null, null).use { cursor ->
                while (cursor.moveToNext()) {
                    val path = musicPaths[cursor.getString(1)] ?: continue
                    times.put(JSONObject().put("day", cursor.getString(0)).put("payload", path)
                        .put("ms", cursor.getLong(2)))
                }
            }
            records.put("musicRate", rates.global).put("music", rows).put("music_time", times)
        }

        if (!transferDir.isDirectory && !transferDir.mkdirs()) throw IOException("无法创建迁移暂存目录")
        pruneDrafts(context, null)
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val draft = File.createTempFile("BookDoctorC-", ".part", transferDir)
        val result = File(transferDir, "MookDoctorC-迁移-$stamp-" + records.getString("id").take(8) + ".bdcm")
        try {
            ZipOutputStream(BufferedOutputStream(draft.outputStream())).use { zip ->
                zip.setLevel(Deflater.NO_COMPRESSION)
                val manifest = JSONArray()
                for (source in sources) {
                    zip.putNextEntry(ZipEntry(source.path))
                    val (size, hash) = try { files.read(source.uri).use { MigrationBytes.stream(it, zip) } }
                    catch (failure: Exception) {
                        throw IOException("无法读取 ${source.path.substringAfterLast('/')}，请检查文件和目录授权", failure)
                    }
                    zip.closeEntry()
                    manifest.put(JSONObject().put("path", source.path)
                        .put("relativePath", storage.sourcePath(source.uri, source.path, source.name)).put("bytes", size).put("sha256", hash))
                }
                for ((id, cover) in bookCovers) {
                    val path = "covers/$id.jpg"
                    if (cover.length() > 3L * 1024 * 1024) continue
                    zip.putNextEntry(ZipEntry(path))
                    val (size, hash) = cover.inputStream().use { MigrationBytes.stream(it, zip) }
                    zip.closeEntry()
                    manifest.put(JSONObject().put("path", path).put("bytes", size).put("sha256", hash))
                }
                val data = records.put("payloads", manifest).toString().toByteArray(Charsets.UTF_8)
                if (data.size > META_LIMIT) throw IOException("迁移记录过大")
                zip.putNextEntry(ZipEntry(META))
                zip.write(data)
                zip.closeEntry()
            }
            if (!draft.renameTo(result)) throw IOException("无法保存迁移文件")
            return result
        } finally {
            if (draft.exists()) draft.delete()
        }
    }

    fun sendingIntent(file: File): Intent {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".transfer", file)
        return Intent(SEND).setPackage(FILEDOC).setType(MIME)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .apply { clipData = ClipData.newRawUri(file.name, uri) }
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun allocate(module: String, folder: String, filename: String, used: MutableSet<String>): String {
        val folders = folder.split('/').filter { it.isNotBlank() }.map(::clean)
        val home = (listOf("files", module) + folders).joinToString("/")
        val name = clean(filename)
        var result = "$home/$name"
        var count = 2
        while (!used.add(result)) result = "$home/" + count++ + "-" + name
        require(safePath(result)) { "源文件路径太长" }
        return result
    }

    private fun clean(name: String): String {
        val value = name.replace(Regex("[\\\\/\\p{Cntrl}]"), "_").trim().take(75).trimEnd('.')
        return if (value.isEmpty() || value == "..") "文件" else value
    }

    private fun safePath(path: String): Boolean = path.length in 1..1800 && !path.contains('\\') &&
        path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && it.none(Char::isISOControl) }

    companion object {
        private var recovered = false

        @JvmStatic @Synchronized fun recoverDrafts(context: Context, keep: String?, restoring: String?) {
            if (recovered) return
            recovered = true
            val cache = File(context.cacheDir, "module-transfers")
            cache.listFiles()?.filter { it.isFile && it.name != keep }?.forEach(File::delete)
            File(cache, "restore").listFiles()?.filter { it.isFile && it.name != restoring }?.forEach(File::delete)
            val stages = Regex("""\.[0-9a-f-]{36}-[0-9a-f-]{36}""")
            File(context.filesDir, "module-files").listFiles()
                ?.filter { it.isDirectory && stages.matches(it.name) }
                ?.forEach { it.deleteRecursively() }
        }

        private fun pruneDrafts(context: Context, keep: String?) {
            val cutoff = System.currentTimeMillis() - 86_400_000L
            File(context.cacheDir, "module-transfers").listFiles()
                ?.filter { it.isFile && it.name != keep && it.lastModified() < cutoff }
                ?.forEach(File::delete)
        }

        const val BOOKS = 1
        const val PODCAST = 2
        const val MUSIC = 4
        const val ALL = BOOKS or PODCAST or MUSIC
        const val FILEDOC = "local.sevenzip.android"
        const val MIME = "application/vnd.bookdoctorc.migration+zip"
        const val SEND = "local.sevenzip.android.action.SEND_BOOKDOCTOR_MIGRATION"
        private const val META = MigrationArchive.META
        private const val META_LIMIT = MigrationArchive.LIMIT
        private val bookTables = arrayOf("boxes", "books", "bookmarks", "reading_time", "replace_rules")
        private fun objects(rows: JSONArray): List<JSONObject> = (0 until rows.length()).map(rows::getJSONObject)

        @JvmStatic fun createTables(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE restored_modules(id TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE migration_clm_resume(album TEXT PRIMARY KEY,progress TEXT NOT NULL)")
            db.execSQL("""CREATE TABLE imported_podcasts(uri TEXT PRIMARY KEY,name TEXT NOT NULL,
                folder TEXT NOT NULL,folder_id TEXT NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL)""")
        }

        fun availablePodcasts(context: Context, db: SQLiteDatabase, signal: CancellationSignal): List<LibraryItem> {
            val imported = podcasts(db)
            val status = StorageVisibility.inspect(context.contentResolver, imported.map { it.uri }, signal)
            return imported.filter { status[it.uri] != false && !StorageVisibility.discarded(it.folder, it.name) }
        }

        @JvmStatic fun podcasts(db: SQLiteDatabase): List<LibraryItem> = buildList {
            db.query("imported_podcasts", null, null, null, null, null,
                "folder COLLATE NOCASE,name COLLATE NOCASE").use { cursor ->
                while (cursor.moveToNext()) add(LibraryItem(Uri.parse(cursor.getString(0)), cursor.getString(1),
                    cursor.getString(2), cursor.getLong(4), cursor.getLong(5), cursor.getString(3)))
            }
        }

        fun resume(db: SQLiteDatabase, id: String): String? =
            db.rawQuery("SELECT progress FROM migration_clm_resume WHERE album=?", arrayOf(id))
                .use { if (it.moveToFirst()) it.getString(0) else null }
    }
}
