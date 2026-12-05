package com.wirelessalien.zipxtract.nativeui

import android.annotation.TargetApi
import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.content.FileProvider
import com.wirelessalien.zipxtract.privileged.AndroidDataAccess
import com.wirelessalien.zipxtract.privileged.AndroidDataEntry
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID

internal object AndroidFolderAccess {
    private const val COMPAT_SUFFIX = "\u200B"
    private val names = listOf("data", "obb")

    private lateinit var cacheDirectory: File
    private var ownPackage = ""

    fun initialize(context: Context) {
        cacheDirectory = context.cacheDir
        ownPackage = context.packageName
        AndroidDataAccess.initialize(context)
    }

    fun temporaryDirectory(): File {
        val directory = File(cacheDirectory, "android-data-${UUID.randomUUID()}")
        if (!directory.mkdir()) throw IOException("无法创建Android/data临时工作目录")
        return directory
    }

    fun stage(sourceFile: File, target: File, check: () -> Unit = {}) {
        input(sourceFile).use { source ->
            output(target, exclusive = true).use { dest ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    check()
                    val count = source.read(buffer)
                    if (count < 0) break
                    dest.write(buffer, 0, count)
                }
            }
        }
    }

    fun <T> withLocalInput(file: File, action: (File) -> T): T {
        if (!remote(file)) return action(file)
        val directory = temporaryDirectory()
        try {
            val local = File(directory, file.name)
            stage(file, local)
            return action(local)
        } finally {
            directory.deleteRecursively()
        }
    }

    fun displayFile(file: File): File {
        for (name in names) {
            val ordinary = File(Environment.getExternalStorageDirectory(), "Android/$name").path
            val alternate = ordinary + COMPAT_SUFFIX
            if (file.path == alternate || file.path.startsWith("$alternate/")) {
                return File(ordinary + file.path.removePrefix(alternate))
            }
        }
        val normalized = AndroidDataAccess.normalizedPath(file)
        return if (normalized != null && normalized != file.path) File(normalized) else file
    }

    fun isProtected(file: File) = AndroidDataAccess.isRestricted(file)
    fun isAvailable() = AndroidDataAccess.isAvailable()
    fun statusMessage() = AndroidDataAccess.statusMessage()
    fun requestAccess(activity: Activity) = AndroidDataAccess.requestAccess(activity)
    fun observeAccess(listener: () -> Unit) = AndroidDataAccess.observeAccess(listener)
    fun refreshAccess() = AndroidDataAccess.refresh()

    fun file(path: String): File = file(File(path))
    fun file(file: File): File {
        // A previously listed remote entry must keep its backend if Shizuku disconnects.
        if (file is DataFile) return file.live()
        val path = remotePath(file)
        return if (path != null && isAvailable()) DataFile(path) else file
    }
    fun child(parent: File, name: String): File {
        val child = File(parent, name)
        val normalized = remotePath(child)
        return if (parent is DataFile && normalized != null) DataFile(normalized) else file(child)
    }
    // The package keeps its own storage identity even when a shell service is connected.
    private fun remotePath(file: File): String? = AndroidDataAccess.normalizedPath(file)?.takeUnless {
        val owner = it.substringAfter("/Android/data/", "").substringBefore('/')
        owner.isNotEmpty() && owner == ownPackage
    }

    fun remote(file: File) = file is DataFile || isAvailable() && remotePath(file) != null

    private fun listedFile(entry: AndroidDataEntry, display: Boolean): File =
        remotePath(entry.file)?.let { DataFile(it, entry.takeIf { display }) } ?: entry.file

    /** Listing snapshots serve rendering and sorting. An operation that resolves a path gets live metadata. */
    fun listForDisplay(folder: File): Array<File>? = if (remote(folder)) {
        AndroidDataAccess.list(folder).map { listedFile(it, display = true) }.toTypedArray()
    } else folder.listFiles()

    fun statForDisplay(requested: File): File? {
        val file = file(requested)
        return if (remote(file)) AndroidDataAccess.stat(file)?.let { DataFile(file.path, it) } else file
    }

    fun uri(context: Context, file: File): Uri? =
        if (remote(file)) Uri.Builder().scheme("content")
            .authority("${context.packageName}.android-data").appendPath(file.absolutePath).build()
        else runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        }.getOrNull()

    fun descriptor(file: File, mode: String = "r"): ParcelFileDescriptor = if (remote(file)) {
        AndroidDataAccess.open(file, mode)
    } else {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    fun input(file: File): FileInputStream = if (remote(file)) {
        ParcelFileDescriptor.AutoCloseInputStream(descriptor(file))
    } else FileInputStream(file)

    fun output(file: File, exclusive: Boolean = false): FileOutputStream = if (remote(file)) {
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor(file, if (exclusive) "wx" else "w"))
    } else if (exclusive) {
        val fd = Os.open(file.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or
            OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, 0x180)
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd))
        } finally {
            Os.close(fd)
        }
    } else FileOutputStream(file)

    data class Identity(val device: Long, val inode: Long, val mode: Int, val size: Long, val modified: Long, val changed: Long, val changedNanos: Long)
    data class Inode(val device: Long, val inode: Long)

    fun identity(file: File): Identity? {
        if (remote(file)) return AndroidDataAccess.stat(file)?.let {
            Identity(it.device, it.inode, it.mode, it.size, it.modified, it.changed, it.changedNanos)
        }
        return try {
            val stat = Os.lstat(file.path)
            Identity(stat.st_dev, stat.st_ino, stat.st_mode, stat.st_size, file.lastModified(), stat.st_ctime, 0)
        } catch (error: ErrnoException) {
            if (error.errno != OsConstants.ENOENT) throw error
            null
        }
    }

    @TargetApi(26)
    fun existsNoFollow(file: File) = if (remote(file)) identity(file) != null
        else Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    fun move(from: File, to: File, replace: Boolean = false) {
        if (remote(from) || remote(to)) {
            if (!isProtected(from) || !isProtected(to)) throw IOException("跨存储边界请使用复制或中转站")
            AndroidDataAccess.rename(from, to, replace)
        } else if (replace) Os.rename(from.path, to.path)
        else moveLocalWithoutReplacement(from, to)
    }

    // Ordinary no-replace callers use the API 26 batch rename entry point.
    @TargetApi(26)
    private fun moveLocalWithoutReplacement(from: File, to: File) {
        Files.move(from.toPath(), to.toPath())
    }

    private class DataFile(path: String, private val listed: AndroidDataEntry? = null) : File(path) {
        // Access changes are reported by observers. No successful remote operation is
        // inferred from the app UID's empty view of an unavailable directory.
        fun live(): File = if (listed == null) this else DataFile(path)
        private fun stat() = listed ?: AndroidDataAccess.stat(this)
        override fun exists() = stat() != null
        override fun isDirectory() = stat()?.directory == true
        override fun isFile() = stat()?.let { OsConstants.S_ISREG(it.mode) } == true
        override fun canRead() = stat()?.readable == true
        override fun canWrite() = stat()?.writable == true
        override fun length() = stat()?.size ?: 0L
        override fun lastModified() = stat()?.modified ?: 0L
        override fun getParentFile(): File? = parent?.let { file(it) }
        override fun getAbsoluteFile(): File = this
        override fun getCanonicalFile(): File = this
        override fun getCanonicalPath(): String = path
        override fun list(): Array<String> = AndroidDataAccess.list(this).map { it.file.name }.toTypedArray()
        override fun listFiles(): Array<File> = AndroidDataAccess.list(this).map { listedFile(it, display = false) }.toTypedArray()
        override fun mkdir() = create { AndroidDataAccess.mkdir(this) }
        override fun mkdirs(): Boolean {
            if (AndroidDataAccess.stat(this) != null) return false
            val parent = parentFile ?: return false
            if (!parent.isDirectory && !parent.mkdirs()) return false
            return mkdir()
        }
        override fun createNewFile() = create { AndroidDataAccess.createFile(this) }
        private fun create(operation: () -> Unit): Boolean {
            try {
                operation()
                return true
            } catch (error: IOException) {
                if (AndroidDataAccess.stat(this) != null) return false
                throw error
            }
        }
        override fun delete(): Boolean { AndroidDataAccess.delete(this); return true }
        override fun renameTo(dest: File): Boolean { move(this, dest); return true }
        override fun setLastModified(time: Long): Boolean = try {
            AndroidDataAccess.setLastModified(this, time)
            true
        } catch (_: IOException) {
            false
        }
    }
}
