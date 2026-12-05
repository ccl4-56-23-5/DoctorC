package com.wirelessalien.zipxtract.nativeui

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.wirelessalien.zipxtract.privileged.AndroidDataAccess
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

/** Streams a single explicitly shared Android/data file through a read-only URI grant. */
class AndroidDataFileProvider : ContentProvider() {
    override fun onCreate() = true

    private fun file(uri: Uri): File {
        val path = uri.pathSegments.singleOrNull() ?: throw FileNotFoundException()
        val file = File(path)
        if (!AndroidDataAccess.isRestricted(file)) throw FileNotFoundException()
        return file
    }

    override fun getType(uri: Uri): String = MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(file(uri).extension.lowercase(Locale.ROOT)) ?: "application/octet-stream"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("仅允许读取")
        return try {
            AndroidDataAccess.open(file(uri), "r")
        } catch (error: IOException) {
            throw FileNotFoundException(error.message).apply { initCause(error) }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val file = file(uri)
        val entry = AndroidDataAccess.stat(file) ?: throw FileNotFoundException()
        if (entry.directory) throw FileNotFoundException()
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map {
                when (it) {
                    OpenableColumns.DISPLAY_NAME -> file.name
                    OpenableColumns.SIZE -> entry.size
                    else -> null
                }
            })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
                        selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
