package com.example.clmplayer

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns as Media
import java.io.FileNotFoundException

/** Only use state supplied by the provider or specific on-disk trash conventions.
 * A normal hidden file, a song called "Trash", and the ability to trash a file are not deletions. */
internal object StorageVisibility {
    private val marker = Regex("""(?i)(?:^|[/\\:])(?:\.trashed-\d+-[^/\\]+|\.trash(?:-\d+|bin|-?storage)?|\.recycle(?:bin)?|\.recycle_bin|\.filesbygoogletrash|\.fileexplorertrash|\.sys_trash|[$]recycle\.bin)(?:[/\\]|$)""")

    fun discarded(id: String?, name: String?, flags: Int = 0, trashed: Boolean = false): Boolean =
        trashed || flags and Doc.FLAG_SUPPORTS_RESTORE != 0 ||
            (name != null && marker.containsMatchIn(name)) || (id != null && marker.containsMatchIn(id))

    @JvmStatic fun marked(uri: Uri): Boolean = discarded(uri.path, null) ||
        uri.pathSegments.firstOrNull() == "trash"

    @JvmStatic fun excluded(row: Cursor, id: String?, name: String?): Boolean {
        val flags = row.getColumnIndex(Doc.COLUMN_FLAGS)
        val state = row.getColumnIndex(Media.IS_TRASHED)
        return discarded(id, name, if (flags < 0) 0 else row.getInt(flags),
            state >= 0 && !row.isNull(state) && row.getInt(state) != 0)
    }

    // Some document providers expose both columns. Others strictly validate their projection.
    @JvmStatic fun documents(resolver: ContentResolver, uri: Uri, fields: Array<String>,
                             signal: CancellationSignal?): Cursor? {
        fun query(columns: Array<String>) = resolver.query(uri, columns, null, null, null, signal)
        val standard = fields + Doc.COLUMN_FLAGS
        return try {
            query(standard + Media.IS_TRASHED) ?: query(standard)
        } catch (_: IllegalArgumentException) {
            query(standard)
        } catch (_: android.database.sqlite.SQLiteException) {
            query(standard)
        }
    }

    /** A cached title or image may enter the first frame only after its exact local
     * document has been checked. Inconclusive responses wait for the full scan. */
    fun matchesLocal(resolver: ContentResolver, tree: Uri, uri: Uri, bytes: Long, modified: Long,
                     signal: CancellationSignal): Boolean {
        if (uri.authority != "com.android.externalstorage.documents" || uri.authority != tree.authority ||
            !Docs.isTreeUri(uri) || marked(uri) || Docs.getTreeDocumentId(uri) != Docs.getTreeDocumentId(tree)) return false
        val columns = arrayOf(Doc.COLUMN_DOCUMENT_ID, Doc.COLUMN_DISPLAY_NAME, Doc.COLUMN_SIZE, Doc.COLUMN_LAST_MODIFIED)
        return try {
            documents(resolver, uri, columns, signal)?.use { c ->
                !c.extras.getBoolean(Docs.EXTRA_LOADING) && !c.extras.containsKey(Docs.EXTRA_ERROR) &&
                    c.moveToFirst() && c.getString(0) == Docs.getDocumentId(uri) &&
                    !excluded(c, c.getString(0), c.getString(1)) &&
                    c.getLong(2) == bytes && c.getLong(3) == modified
            } == true
        } catch (_: Exception) {
            signal.throwIfCanceled()
            false
        }
    }

    /** Reconcile persisted URIs off the main thread. Null means the provider did not answer. */
    @JvmStatic fun available(resolver: ContentResolver, uri: Uri, signal: CancellationSignal?): Boolean? {
        if (marked(uri)) return false
        signal?.throwIfCanceled()
        return try {
            val rows = when {
                uri.authority == MediaStore.AUTHORITY -> resolver.query(uri,
                    arrayOf(Media.DISPLAY_NAME, Media.RELATIVE_PATH, Media.IS_TRASHED),
                    Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }, signal)
                Docs.isTreeUri(uri) || uri.pathSegments.firstOrNull() == "document" ->
                    documents(resolver, uri, arrayOf(Doc.COLUMN_DISPLAY_NAME, Doc.COLUMN_DOCUMENT_ID), signal)
                else -> resolver.query(uri, arrayOf(Doc.COLUMN_DISPLAY_NAME), null, null, null, signal)
            }
            if (rows == null && uri.authority == "com.android.externalstorage.documents") {
                // A missing local SAF document can return a null cursor instead of zero rows.
                return resolver.openFileDescriptor(uri, "r", signal)?.use { true }
            }
            rows?.use {
                if (it.extras.getBoolean(Docs.EXTRA_LOADING) || it.extras.containsKey(Docs.EXTRA_ERROR)) return null
                if (!it.moveToFirst()) return false
                val path = if (it.columnCount >= 2) it.getString(1) else null
                !excluded(it, path, it.getString(0))
            }
        } catch (_: FileNotFoundException) {
            false
        } catch (_: RuntimeException) {
            signal?.throwIfCanceled()
            null
        }
    }

    /** Batch local documents by parent. Never infer a deletion from a failed or partial listing. */
    fun inspect(resolver: ContentResolver, uris: Collection<Uri>, signal: CancellationSignal): Map<Uri, Boolean> {
        val result = HashMap<Uri, Boolean>()
        val folders = HashMap<Uri, MutableMap<String, Uri>>()
        val media = HashMap<Uri, MutableMap<String, Uri>>()
        fun single(uri: Uri) { available(resolver, uri, signal)?.let { result[uri] = it } }
        for (uri in uris) {
            signal.throwIfCanceled()
            if (marked(uri)) { result[uri] = false; continue }
            val key = uri.lastPathSegment.orEmpty()
            when {
                uri.authority == MediaStore.AUTHORITY && key.toLongOrNull() != null ->
                    media.getOrPut(Uri.parse(uri.toString().substringBeforeLast('/'))) { HashMap() }[key] = uri
                uri.authority == "com.android.externalstorage.documents" && Docs.isTreeUri(uri) && '/' in key -> {
                    val parent = Docs.buildChildDocumentsUriUsingTree(uri, key.substringBeforeLast('/'))
                    folders.getOrPut(parent) { HashMap() }[key] = uri
                }
                else -> single(uri)
            }
        }
        for ((parent, files) in folders) {
            if (files.size == 1) { single(files.values.first()); continue }
            val listed = runCatching {
                signal.throwIfCanceled()
                documents(resolver, parent, arrayOf(Doc.COLUMN_DOCUMENT_ID, Doc.COLUMN_DISPLAY_NAME), signal)?.use { c ->
                    if (c.extras.getBoolean(Docs.EXTRA_LOADING) || c.extras.containsKey(Docs.EXTRA_ERROR)) return@use false
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        files[id]?.let { result[it] = !excluded(c, id, c.getString(1)) }
                    }
                    true
                } == true
            }.getOrDefault(false)
            signal.throwIfCanceled()
            for (uri in files.values) if (uri !in result) {
                if (listed) result[uri] = false else single(uri)
            }
        }
        for ((collection, group) in media) for (batch in group.keys.chunked(250)) {
            signal.throwIfCanceled()
            val args = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "_id IN (" + batch.joinToString(",") { "?" } + ")")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, batch.toTypedArray())
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            }
            runCatching {
                resolver.query(collection, arrayOf("_id", Media.DISPLAY_NAME, Media.RELATIVE_PATH, Media.IS_TRASHED),
                    args, signal)?.use { c ->
                    while (c.moveToNext()) group[c.getString(0)]?.let {
                        result[it] = !excluded(c, c.getString(2), c.getString(1))
                    }
                }
            }
            signal.throwIfCanceled()
            // A grant on one document does not necessarily give collection-level access.
            for (id in batch) group.getValue(id).takeIf { it !in result }?.let(::single)
        }
        return result
    }
}
