package local.bookdoctorc

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.example.clmplayer.LibraryScanner
import java.io.InputStream

/** Public storage only. Prefer a matching directory grant, then a scoped collection. */
internal class LibraryStorage(private val context: Context, private val bindings: Map<String, Uri> = emptyMap()) {
    private val resolver = context.contentResolver
    private val grants = resolver.persistedUriPermissions.filter {
        it.isReadPermission && it.isWritePermission && it.uri.authority == EXTERNAL && Docs.isTreeUri(it.uri)
    }.map { it.uri }.sortedByDescending { Docs.getTreeDocumentId(it).length }
    private val children = HashMap<Uri, MutableMap<String, Node>>()
    private data class Node(val uri: Uri, val folder: Boolean)
    private val created = ArrayList<Uri>()
    private val reserved = HashSet<Uri>()
    private val collections = HashMap<Pair<Uri,String>, MutableMap<String,Uri>>()

    fun sourcePath(uri: Uri, entry: String, original: String): String {
        val where = relative(context, uri)
        if (where != null && MigrationRoute.valid(where)) return MigrationRoute.validate(entry, where)
        return MigrationRoute.validate(entry, MigrationRoute.legacy(entry, original))
    }

    private fun grant(path: String) = bindings[path.substringBefore('/')] ?: grants.firstOrNull {
        val root = Docs.getTreeDocumentId(it)
        root.startsWith("primary:") && ("primary:$path").startsWith(root.trimEnd('/') + "/")
    }

    fun needsFolder(path: String): Boolean = grant(path) == null && MigrationRoute.collection(path, Build.VERSION.SDK_INT) == null

    private fun list(parent: Uri): MutableMap<String, Node> = children.getOrPut(parent) {
        val listing = Docs.buildChildDocumentsUriUsingTree(parent, Docs.getDocumentId(parent))
        val result = HashMap<String, Node>()
        checkNotNull(resolver.query(listing, arrayOf(Doc.COLUMN_DOCUMENT_ID, Doc.COLUMN_DISPLAY_NAME,
            Doc.COLUMN_MIME_TYPE), null, null, null)) { "无法读取目标目录" }.use { rows ->
            while (rows.moveToNext()) result[rows.getString(1)] = Node(
                Docs.buildDocumentUriUsingTree(parent, rows.getString(0)), rows.getString(2) == Doc.MIME_TYPE_DIR)
        }
        result
    }

    data class Saved(val uri: Uri, val size: Long, val path: String, val parentId: String) {
        val filename get() = path.substringAfterLast('/')
        val folder get() = path.substringBeforeLast('/')
    }

    private var previous = emptyMap<String, Uri>()
    fun remember(uris: List<Uri>) {
        previous = index(context, uris, android.os.CancellationSignal())
    }

    class FolderNeeded(val root: String, cause: Throwable) : java.io.IOException("需要授权 $root 文件夹", cause)

    fun write(path: String, bytes: Long, sha: String, input: () -> InputStream): Saved {
        try {
            return writeVerified(path, bytes, sha, input)
        } catch (failure: RuntimeException) {
            // MediaProvider can retain a path after an external move, or deny access to a pre-existing item.
            val denied = failure is SecurityException || failure is android.database.sqlite.SQLiteConstraintException
            if (grant(path) == null && denied) throw FolderNeeded(path.substringBefore('/'), failure)
            throw failure
        }
    }

    private fun writeVerified(path: String, bytes: Long, sha: String, input: () -> InputStream): Saved {
        val name = path.substringAfterLast('/')
        val extension = name.substringAfterLast('.').lowercase()
        val mime = when (extension) {
            "mp4", "m4a" -> "audio/mp4"
            "mka" -> "audio/x-matroska"
            "webm" -> "audio/webm"
            "wav" -> "audio/wav"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        }
        val tree = grant(path)
        val target = if (tree != null) {
            val id = Docs.getTreeDocumentId(tree)
            val grantedPath = id.substringAfter(':').trimEnd('/') + "/"
            val relative = if (path.startsWith(grantedPath, ignoreCase = true)) path.drop(grantedPath.length)
                else path.substringAfter('/')
            var parent = Docs.buildDocumentUriUsingTree(tree, id)
            for (segment in relative.split('/').dropLast(1)) {
                val child = list(parent).getOrPut(segment) {
                    Node(checkNotNull(Docs.createDocument(resolver, parent, Doc.MIME_TYPE_DIR, segment)) {
                        "无法创建文件夹 $segment"
                    }, true)
                }
                check(child.folder) { "已有同名文件 $segment，无法建立子目录" }
                parent = child.uri
            }
            val entries = list(parent)
            choose(name, sha, bytes, { entries[it]?.uri }) { leaf ->
                val uri = checkNotNull(Docs.createDocument(resolver, parent, mime, leaf)) { "无法创建 $leaf" }
                entries[leaf] = Node(uri, false)
                uri
            }
        } else {
            if (Build.VERSION.SDK_INT < 29) error("请先授权目标目录")
            val collection = when (MigrationRoute.collection(path, Build.VERSION.SDK_INT)) {
                "audio" -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                "download" -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                "files" -> MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else -> error("需要授权目标目录")
            }
            val folder = MigrationRoute.publicPath(path).substringBeforeLast('/') + "/"
            val entries = collections.getOrPut(collection to folder) {
                val items = HashMap<String, Uri>()
                resolver.query(collection, arrayOf("_id", "_display_name"), "relative_path=?",
                    arrayOf(folder), null)?.use { c ->
                    while (c.moveToNext()) items[c.getString(1)] = ContentUris.withAppendedId(collection, c.getLong(0))
                }
                items
            }
            choose(name, sha, bytes, { entries[it] }) { leaf ->
                val values = ContentValues().apply {
                    put("_display_name", leaf)
                    put("mime_type", mime)
                    put("relative_path", folder)
                    put("is_pending", 1)
                }
                val uri = checkNotNull(resolver.insert(collection, values)) { "无法创建 $leaf" }
                entries[leaf] = uri
                uri
            }
        }
        val (uri, fresh) = target
        check(reserved.add(uri)) { "多个文件指向同一位置" }
        if (fresh) {
            created += uri
            val written = checkNotNull(resolver.openOutputStream(uri, "w")) { "无法写入 $name" }.use { output ->
                input().use { MigrationBytes.copy(it, output, bytes) }
            }
            require(written == sha && matches(uri, bytes, sha)) { "$name 回读校验失败" }
            if (tree == null) check(resolver.update(uri, ContentValues().apply { put("is_pending", 0) }, null, null) == 1) {
                "无法发布 $name"
            }
        } else {
            input().use { require(MigrationBytes.copy(it, null, bytes) == sha) { "迁移包校验失败" } }
        }
        val actual = relative(context, uri) ?: path
        val identity = if (tree == null) "$EXTERNAL:primary:$actual" else LibraryScanner.sourceId(uri)
        val old = previous[identity]
        val canonical = if (!fresh && old != null && old != uri && MusicStore.readable(context, old)) old else uri
        return Saved(canonical, bytes, actual, identity.substringBeforeLast('/'))
    }

    private fun choose(name: String, hash: String, bytes: Long, find: (String) -> Uri?, make: (String) -> Uri): Pair<Uri, Boolean> {
        for (index in 0..10000) {
            val candidate = MigrationRoute.unique(name, index)
            val uri = find(candidate) ?: return make(candidate) to true
            if (uri !in reserved && matches(uri, bytes, hash)) return uri to false
        }
        error("同名文件过多，请检查目标文件夹")
    }

    private fun matches(uri: Uri, size: Long, sha: String): Boolean = runCatching {
        resolver.openInputStream(uri)?.use { MigrationBytes.copy(it, null, size) == sha } == true
    }.getOrDefault(false)

    fun rollback() {
        for (uri in created.asReversed()) runCatching {
            if (uri.authority == EXTERNAL) Docs.deleteDocument(resolver, uri)
            else resolver.delete(uri, null, null)
        }
    }

    companion object {
        const val EXTERNAL = "com.android.externalstorage.documents"
        fun relative(context: Context, uri: Uri): String? = runCatching {
            when {
                uri.authority == EXTERNAL -> Docs.getDocumentId(uri).substringAfter(':')
                uri.authority == "media" && Build.VERSION.SDK_INT >= 29 ->
                    context.contentResolver.query(uri, arrayOf("relative_path", "_display_name"), null, null, null)?.use {
                        if (it.moveToFirst() && !it.isNull(0)) it.getString(0).trimEnd('/') + "/" + it.getString(1) else null
                    }
                else -> null
            }
        }.getOrNull()

        // Resolve MediaStore IDs outside the library transaction, in bounded batches.
        fun identities(context: Context, uris: List<Uri>, signal: android.os.CancellationSignal): Set<String> =
            index(context, uris, signal).keys

        private fun index(context: Context, uris: List<Uri>, signal: android.os.CancellationSignal): Map<String, Uri> {
            val (media, documents) = uris.partition { it.authority == "media" && it.lastPathSegment?.toLongOrNull() != null }
            val result = documents.associateByTo(HashMap(), LibraryScanner::sourceId)
            for ((collection, group) in media.groupBy { it.toString().trimEnd('/').substringBeforeLast('/') }) {
                for (batch in group.chunked(300)) {
                    signal.throwIfCanceled()
                    val byId = batch.associateBy { it.lastPathSegment!! }
                    val ids = byId.keys.toTypedArray()
                    val selection = "_id IN (" + ids.joinToString(",") { "?" } + ")"
                    try {
                        context.contentResolver.query(Uri.parse(collection), arrayOf("relative_path", "_display_name", "_id"),
                            selection, ids, null, signal)?.use { rows ->
                            while (rows.moveToNext()) if (!rows.isNull(0))
                                byId[rows.getString(2)]?.let {
                                    result["$EXTERNAL:primary:" + rows.getString(0).trimEnd('/') + "/" + rows.getString(1)] = it
                                }
                        }
                    } catch (e: RuntimeException) {
                        signal.throwIfCanceled()
                        batch.associateByTo(result) { identity(context, it) }
                    }
                }
            }
            return result
        }

        fun identity(context: Context, uri: Uri): String {
            if (uri.authority == "media") relative(context, uri)?.let { return "$EXTERNAL:primary:$it" }
            return LibraryScanner.sourceId(uri)
        }
    }
}
