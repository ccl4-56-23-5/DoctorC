package local.bookdoctorc

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc
import android.webkit.MimeTypeMap
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

/** A batch is identified by the original migration UUID, including pre-upgrade imports. */
internal class MusicMove(private val context: Context) {
    private val resolver = context.contentResolver
    private val db = Library.get(context).writableDatabase
    private val root = File(context.filesDir, "module-files")
    private val prefs = context.getSharedPreferences("music", Context.MODE_PRIVATE)
    data class Batch(val id: String, val date: Long, val count: Int, val bytes: Long, val example: String)
    private data class Track(val file: File, val key: String, val name: String, val pending: String?)
    private data class Child(val uri: Uri, val directory: Boolean)
    private val directories = HashMap<Uri, MutableMap<String, Child>>()

    init {
        // The file deletion is outside SQLite. Keep its receipt until it has succeeded.
        db.execSQL("""CREATE TABLE IF NOT EXISTS moved_music(
            old_uri TEXT PRIMARY KEY, new_uri TEXT NOT NULL, name TEXT NOT NULL)""")
    }

    private fun tracks(id: String): List<Track> {
        require(UUID.fromString(id).toString() == id)
        val dir = File(root, "$id/files/music")
        if (!dir.isDirectory) return emptyList()
        val rows = HashMap<String, Pair<String, String?>>()
        db.rawQuery("""SELECT uri,name,NULL FROM music_items WHERE imported=1 AND folder_id LIKE ?
            UNION ALL SELECT old_uri,name,new_uri FROM moved_music""", arrayOf("$id:%")).use {
            while (it.moveToNext()) rows[it.getString(0)] = it.getString(1) to it.getString(2)
        }
        return dir.walkTopDown().filter { it.isFile }.mapNotNull { file ->
            val key = MusicStore.fileUri(context, file).toString()
            val row = rows[key] ?: return@mapNotNull null
            Track(file, key, row.first, row.second)
        }.sortedBy { it.file.path }.toList()
    }

    fun batches(): List<Batch> = synchronized(MusicStore) {
        db.rawQuery("SELECT id FROM restored_modules ORDER BY rowid DESC", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    val songs = tracks(id)
                    if (songs.isNotEmpty()) add(Batch(id, File(root, id).lastModified(), songs.size,
                        songs.sumOf { it.file.length() }, songs.first().name))
                }
            }
        }
    }

    private fun children(parent: Uri) = directories.getOrPut(parent) {
        val query = Docs.buildChildDocumentsUriUsingTree(parent, Docs.getDocumentId(parent))
        val result = HashMap<String, Child>()
        checkNotNull(resolver.query(query, arrayOf(Doc.COLUMN_DOCUMENT_ID, Doc.COLUMN_DISPLAY_NAME,
            Doc.COLUMN_MIME_TYPE), null, null, null)) { "无法读取目标文件夹" }.use { c ->
            while (c.moveToNext()) {
                val uri = Docs.buildDocumentUriUsingTree(parent, c.getString(0))
                result[c.getString(1)] = Child(uri, c.getString(2) == Doc.MIME_TYPE_DIR)
            }
        }
        result
    }

    private fun folder(parent: Uri, name: String): Uri {
        val entries = children(parent)
        val child = entries.getOrPut(name) {
            Child(checkNotNull(Docs.createDocument(resolver, parent, Doc.MIME_TYPE_DIR, name)) {
                "无法创建文件夹 $name"
            }, true)
        }
        check(child.directory) { "目标中有同名文件 $name，请换一个文件夹" }
        return child.uri
    }

    private fun verify(file: File, uri: Uri, expected: ByteArray? = null): Boolean {
        val source = expected ?: file.inputStream().use { digest(it, null) }
        val actual = checkNotNull(resolver.openInputStream(uri)) { "无法回读目标文件" }.use { digest(it, null) }
        return source.contentEquals(actual)
    }

    private fun copy(track: Track, parent: Uri): Uri {
        val name = track.name.takeIf { it.isNotBlank() && '/' !in it && '\\' !in it } ?: track.file.name
        val entries = children(parent)
        val ext = name.substringAfterLast('.')
        val stem = name.substringBeforeLast('.')
        var candidate = name
        var suffix = 1
        while (true) {
            val old = entries[candidate] ?: break
            if (!old.directory && !indexed(old.uri) && verify(track.file, old.uri)) return old.uri
            candidate = "$stem (${++suffix}).$ext"
        }
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "application/octet-stream"
        val uri = checkNotNull(Docs.createDocument(resolver, parent, mime, candidate)) { "无法创建 $candidate" }
        check(uri != parent && !indexed(uri) && entries.values.none { it.uri == uri }) { "目标文件名发生冲突" }
        try {
            val hash = checkNotNull(resolver.openOutputStream(uri, "w")) { "目标文件不可写" }.use { output ->
                track.file.inputStream().use { digest(it, output) }
            }
            check(verify(track.file, uri, hash)) { "目标文件校验失败" }
            entries[candidate] = Child(uri, false)
            return uri
        } catch (e: Exception) {
            runCatching { Docs.deleteDocument(resolver, uri) }
            throw e
        }
    }

    private fun indexed(uri: Uri) = db.rawQuery("SELECT 1 FROM music_items WHERE uri=?",
        arrayOf(uri.toString())).use { it.moveToFirst() }

    private fun rebind(track: Track, uri: Uri) {
        val values = ContentValues().apply { put("uri", uri.toString()) }
        db.beginTransaction()
        try {
            val args = arrayOf(track.key)
            check(db.update("music_items", values, "uri=? AND imported=1", args) == 1) { "曲目记录已变化" }
            db.update("music_time", values, "uri=?", args)
            db.execSQL("INSERT INTO moved_music VALUES(?,?,?)", arrayOf(track.key, uri.toString(), track.name))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun interface Progress { fun next(index: Int, count: Int, name: String): Boolean }

    fun move(id: String, tree: Uri, progress: Progress): String = synchronized(MusicStore) {
        require(tree.authority == "com.android.externalstorage.documents") { "请选择手机内部存储或存储卡的文件夹" }
        check(resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }) {
            "未取得长期读写授权，请重新选择文件夹"
        }
        val tracks = tracks(id)
        check(tracks.isNotEmpty()) { "这批音乐已移出" }
        val base = File(root, "$id/files/music")
        val destination = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))
        var total = 0L
        var count = 0
        for (track in tracks) {
            try {
                if (!progress.next(count + 1, tracks.size, track.name))
                    return@synchronized "已停止。已移出 $count 首，剩余曲目可从原批次继续。"
                check(track.file.canonicalFile.toPath().startsWith(base.canonicalFile.toPath())) { "源路径无效" }
                val bytes = track.file.length()
                val target = if (track.pending != null) {
                    val saved = Uri.parse(track.pending)
                    check(indexed(saved) && verify(track.file, saved)) { "上次的目标文件已变化，保留内部文件" }
                    saved
                } else {
                    val relative = track.file.relativeTo(base)
                    var parent = folder(destination, "Mook-" + id.take(8))
                    for (segment in relative.toPath().map { it.toString() }.dropLast(1)) parent = folder(parent, segment)
                    val saved = copy(track, parent)
                    rebind(track, saved)
                    saved
                }
                MusicRates(context).remap(track.key, target.toString())
                if (prefs.getString("last", null) == track.key)
                    check(prefs.edit().putString("last", target.toString()).commit()) { "无法更新最近播放" }
                check(track.file.delete()) { "目标已验证，内部文件清理失败，请重试" }
                count++
                total += bytes
                db.delete("moved_music", "old_uri=?", arrayOf(track.key))
            } catch (e: Exception) {
                return@synchronized "已移出 $count / ${tracks.size} 首。\n停在《${track.name}》\n${e.message ?: "请检查空间和权限"}\n\n未完成的源文件已保留，可重新选择本批次继续。"
            }
        }
        base.walkBottomUp().filter { it.isDirectory }.forEach { it.delete() }
        "已移出 $count 首，清理了 ${android.text.format.Formatter.formatFileSize(context, total)} 的内部副本。\n\n位置：${Docs.getTreeDocumentId(tree)}/Mook-${id.take(8)}\n已保留播放记录，无需重新导入。"
    }

    companion object {
        fun digest(input: InputStream, output: OutputStream?): ByteArray {
            val md = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                output?.write(buffer, 0, n)
                md.update(buffer, 0, n)
            }
            return md.digest()
        }
    }
}
