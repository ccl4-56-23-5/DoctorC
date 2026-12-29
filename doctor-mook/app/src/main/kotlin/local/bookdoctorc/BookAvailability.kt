package local.bookdoctorc

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import com.example.clmplayer.StorageVisibility

/** A reversible availability index. Do not drop the book, its annotations or its cover. */
internal object BookAvailability {
    @JvmStatic @Synchronized fun refresh(context: Context, db: SQLiteDatabase, signal: CancellationSignal): Boolean {
        val books = db.rawQuery("SELECT DISTINCT uri FROM books", null).use { c ->
            buildList { while (c.moveToNext()) add(Uri.parse(c.getString(0))) }
        }
        val before = db.rawQuery("SELECT uri FROM unavailable_books", null).use { c ->
            buildSet { while (c.moveToNext()) add(Uri.parse(c.getString(0))) }
        }
        val files = SourceFiles(context)
        if (books.isEmpty() && before.isEmpty()) return false
        val grants = context.contentResolver.persistedUriPermissions
        val access = books.associateWith { files.authorizedUri(it, false, grants) }
        val state = StorageVisibility.inspect(context.contentResolver, access.values, signal)
        val missing = books.filterTo(HashSet()) { uri -> state[access[uri]]?.not() ?: (uri in before) }
        if (before == missing) return false
        signal.throwIfCanceled()
        db.beginTransactionNonExclusive()
        try {
            for (uri in before - missing) db.delete("unavailable_books", "uri=?", arrayOf(uri.toString()))
            for (uri in missing - before) db.execSQL("INSERT OR IGNORE INTO unavailable_books VALUES(?)",
                arrayOf(uri.toString()))
            signal.throwIfCanceled()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return true
    }
}
