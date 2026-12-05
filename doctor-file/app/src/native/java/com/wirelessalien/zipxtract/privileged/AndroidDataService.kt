package com.wirelessalien.zipxtract.privileged

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants.*
import android.system.StructStat
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.concurrent.Executors
import kotlin.system.exitProcess

/** An explicitly authorized Shizuku UserService. Never exported as an Android component. */
@RequiresApi(30)
class AndroidDataService(context: Context) : IAndroidDataService.Stub() {
    private val ownerUid = context.applicationInfo.uid
    private val ownerUser = AndroidDataPath.userId(ownerUid)
    private val listWorkers = Executors.newFixedThreadPool(2)
    private val mutationLock = Any()

    override fun stat(path: String): Bundle? = reportErrors {
        val file = scopedFile(path, allowFinalLink = true)
        describe(file)?.let { entry ->
            Bundle().apply {
                putBoolean("directory", entry.directory)
                putLong("size", entry.size)
                putLong("modified", entry.modified)
                putBoolean("readable", entry.readable)
                putBoolean("writable", entry.writable)
                putLong("device", entry.device)
                putLong("inode", entry.inode)
                putInt("mode", entry.mode)
                putLong("changed", entry.changed)
                putLong("changedNanos", entry.changedNanos)
                putLong("modifiedSeconds", entry.modifiedSeconds)
                putLong("modifiedNanos", entry.modifiedNanos)
                putLong("accessedSeconds", entry.accessedSeconds)
                putLong("accessedNanos", entry.accessedNanos)
            }
        }
    }

    override fun list(path: String): ParcelFileDescriptor = reportErrors {
        val directory = scopedFile(path)
        val names = directory.list() ?: throw IOException("无法列出目录，请检查Shizuku的存储访问权限")
        val (reader, writer) = ParcelFileDescriptor.createReliablePipe()
        listWorkers.execute {
            try {
                DataOutputStream(BufferedOutputStream(FileOutputStream(writer.fileDescriptor))).use { output ->
                    for (name in names) {
                        val file = File(directory, name)
                        val entry = describe(file) ?: continue
                        if (!entry.directory && !S_ISREG(entry.mode)) continue
                        output.writeBoolean(true)
                        output.writeUTF(name)
                        output.writeBoolean(entry.directory)
                        output.writeLong(entry.size)
                        output.writeLong(entry.modified)
                        output.writeBoolean(entry.readable)
                        output.writeBoolean(entry.writable)
                        output.writeLong(entry.device)
                        output.writeLong(entry.inode)
                        output.writeInt(entry.mode)
                        output.writeLong(entry.changed)
                        output.writeLong(entry.changedNanos)
                        output.writeLong(entry.modifiedSeconds)
                        output.writeLong(entry.modifiedNanos)
                        output.writeLong(entry.accessedSeconds)
                        output.writeLong(entry.accessedNanos)
                    }
                    output.writeBoolean(false)
                }
                writer.close()
            } catch (error: Exception) {
                runCatching { writer.closeWithError(error.localizedMessage ?: "无法读取目录") }
            }
        }
        reader
    }

    override fun open(path: String, mode: String): ParcelFileDescriptor = reportErrors {
        val flags = when (mode) {
            "r" -> O_RDONLY
            "w", "wt" -> O_WRONLY or O_CREAT or O_TRUNC
            "wa" -> O_WRONLY or O_CREAT or O_APPEND
            "rw" -> O_RDWR or O_CREAT
            "rwt" -> O_RDWR or O_CREAT or O_TRUNC
            "wx" -> O_WRONLY or O_CREAT or O_EXCL
            else -> throw IllegalArgumentException("文件打开方式无效")
        }
        val file = scopedFile(path, descendant = true)
        val existing = describe(file)
        if (existing != null && !S_ISREG(existing.mode)) throw IOException("只支持打开普通文件")
        val descriptor = Os.open(file.path, flags or O_CLOEXEC or O_NOFOLLOW or O_NONBLOCK, 0x1b6)
        try {
            if (!S_ISREG(Os.fstat(descriptor).st_mode)) throw IOException("只支持打开普通文件")
            ParcelFileDescriptor.dup(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }

    override fun mkdir(path: String) = reportErrors {
        synchronized(mutationLock) { Os.mkdir(scopedFile(path, descendant = true).path, 0x1ff) }
    }

    override fun delete(path: String) = reportErrors {
        synchronized(mutationLock) { Os.remove(scopedFile(path, descendant = true).path) }
    }

    override fun rename(source: String, target: String, replace: Boolean) {
        reportErrors {
            synchronized(mutationLock) {
                val from = scopedFile(source, descendant = true)
                val to = scopedFile(target, descendant = true)
                if (from == to) return@synchronized
                if (replace) {
                    Os.rename(from.path, to.path)
                } else {
                    renameNoReplace(from, to)
                }
            }
        }
    }

    override fun setTimes(path: String, modifiedSeconds: Long, modifiedNanos: Long, accessedSeconds: Long, accessedNanos: Long) {
        reportErrors {
            synchronized(mutationLock) {
                val file = scopedFile(path, descendant = true)
                val error = try {
                    NativeAndroidDataOperations.setTimes(file.path.encodeToByteArray(),
                        modifiedSeconds, modifiedNanos, accessedSeconds, accessedNanos)
                } catch (_: LinkageError) {
                    ENOSYS
                }
                when (error) {
                    0 -> Unit
                    ENOSYS, EOPNOTSUPP -> {
                        val times = Files.getFileAttributeView(file.toPath(),
                            BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
                        val modified = FileTime.from(Instant.ofEpochSecond(modifiedSeconds, modifiedNanos))
                        val accessed = if (accessedNanos < 0) null
                            else FileTime.from(Instant.ofEpochSecond(accessedSeconds, accessedNanos))
                        times.setTimes(modified, accessed, null)
                    }
                    else -> throw ErrnoException("设置文件时间", error)
                }
            }
        }
    }

    private fun renameNoReplace(from: File, to: File) {
        val result = try {
            NativeAndroidDataOperations.renameNoReplace(from.path.encodeToByteArray(), to.path.encodeToByteArray())
        } catch (_: LinkageError) {
            ENOSYS
        }
        if (result == 0) return
        if (result != ENOSYS && result != EINVAL && result != EOPNOTSUPP) {
            throw ErrnoException("重命名", result)
        }

        // Older emulated-storage filesystems may lack renameat2. Reserve a fresh same-type
        // path and recheck both entries before replacing only the empty reservation.
        val source = Os.lstat(from.path)
        if (S_ISDIR(source.st_mode)) {
            Os.mkdir(to.path, 0x1c0)
        } else {
            if (!S_ISREG(source.st_mode)) throw IOException("只支持重命名普通文件和目录")
            Os.close(Os.open(to.path, O_WRONLY or O_CREAT or O_EXCL or O_NOFOLLOW, 0x180))
        }
        val reserved = Os.lstat(to.path)
        try {
            if (!sameEntry(source, Os.lstat(from.path)) || !sameEntry(reserved, Os.lstat(to.path))) {
                throw IOException("重命名路径已变化")
            }
            Os.rename(from.path, to.path)
        } catch (error: Exception) {
            runCatching { if (sameEntry(reserved, Os.lstat(to.path))) Os.remove(to.path) }
            throw error
        }
    }

    private fun sameEntry(expected: StructStat, current: StructStat): Boolean =
        expected.st_dev == current.st_dev && expected.st_ino == current.st_ino &&
            expected.st_mode == current.st_mode && expected.st_size == current.st_size &&
            expected.st_ctim.tv_sec == current.st_ctim.tv_sec && expected.st_ctim.tv_nsec == current.st_ctim.tv_nsec

    override fun destroy() {
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("只有Shizuku可以停止服务")
        exitProcess(0)
    }

    private fun scopedFile(path: String, descendant: Boolean = false, allowFinalLink: Boolean = false): File {
        if (Binder.getCallingUid() != ownerUid) throw SecurityException("调用者未经授权")
        val root = AndroidDataPath.root(path, ownerUser) ?: throw SecurityException("路径不在本用户的Android/data内")
        if (descendant && path == root) throw SecurityException("Android/data目录本身受保护")
        val file = File(path)
        val check = if (allowFinalLink && path != root) checkNotNull(file.parentFile) else file
        if (check.canonicalPath != check.path) throw SecurityException("Android/data访问不跟随符号链接")
        return file
    }

    private fun describe(file: File): AndroidDataEntry? {
        val stat = try {
            Os.lstat(file.path)
        } catch (error: ErrnoException) {
            if (error.errno == ENOENT) return null
            throw error
        }
        val directory = S_ISDIR(stat.st_mode)
        val ordinary = directory || S_ISREG(stat.st_mode)
        return AndroidDataEntry(
            file, directory, stat.st_size, stat.st_mtim.tv_sec * 1000 + stat.st_mtim.tv_nsec / 1_000_000,
            ordinary && canAccess(file, if (directory) R_OK or X_OK else R_OK),
            ordinary && canAccess(file, if (directory) W_OK or X_OK else W_OK),
            stat.st_dev, stat.st_ino, stat.st_mode, stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec,
            stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec, stat.st_atim.tv_sec, stat.st_atim.tv_nsec
        )
    }

    private fun canAccess(file: File, mode: Int): Boolean = try {
        Os.access(file.path, mode)
    } catch (_: ErrnoException) {
        false
    }

    private inline fun <T> reportErrors(operation: () -> T): T = try {
        operation()
    } catch (error: ErrnoException) {
        throw IllegalStateException(error.localizedMessage)
    } catch (error: IOException) {
        throw IllegalStateException(error.localizedMessage)
    } catch (error: LinkageError) {
        throw IllegalStateException("无法加载Android/data文件操作组件")
    }
}

@Keep
private object NativeAndroidDataOperations {
    init { System.loadLibrary("zipdoctor_times") }
    external fun renameNoReplace(from: ByteArray, to: ByteArray): Int
    external fun setTimes(path: ByteArray, modifiedSeconds: Long, modifiedNanos: Long,
                          accessedSeconds: Long, accessedNanos: Long): Int
}
