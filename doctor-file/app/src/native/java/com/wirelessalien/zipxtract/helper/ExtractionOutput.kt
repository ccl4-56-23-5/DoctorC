package com.wirelessalien.zipxtract.helper

import com.wirelessalien.zipxtract.nativeui.AndroidFolderAccess
import android.system.Os
import java.io.*
import java.util.UUID

class ExtractionPolicyException(message: String) : IOException(message)

/** One fresh output per decoder attempt. Only files/directories created by this instance are removed. */
internal class ExtractionOutput(parent: File, private val stem: String, selected: List<String>?,
                                private val check: () -> Unit) : AutoCloseable {
    data class Entry(val name: String, val directory: Boolean, val included: Boolean)
    private data class Owned(val file: File, val device: Long, val inode: Long)
    private val parent = AndroidFolderAccess.file(parent).canonicalFile
    val root = AndroidFolderAccess.child(this.parent, ".ZipDoctorC-extract-${UUID.randomUUID()}")
    private val owned = mutableListOf<Owned>()
    private val directories = mutableListOf<Pair<File, Long>>()
    private val names = mutableSetOf<String>()
    private val wanted = selected?.map { normalize(it, true) }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
    private val matched = mutableSetOf<String>()
    var written = 0L; private set
    private var committed = false
    init {
        if (!this.parent.isDirectory || !this.parent.canWrite()) throw IOException("输出目录不可写")
        if (!root.mkdir()) throw IOException("无法创建解压临时目录")
        remember(root)
    }
    private fun remember(file: File) {
        val entry = AndroidFolderAccess.identity(file) ?: throw IOException("临时项目消失：${file.name}")
        owned += Owned(file, entry.device, entry.inode)
    }
    private fun remember(file: File, output: FileOutputStream) {
        try {
            val stat = Os.fstat(output.fd)
            owned += Owned(file, stat.st_dev, stat.st_ino)
        } catch (error: Exception) {
            output.close()
            throw error
        }
    }
    fun entry(name: String, directory: Boolean, link: Boolean = false): Entry {
        check()
        val path = normalize(name, directory)
        if (link) throw ExtractionPolicyException("压缩包包含链接或特殊文件：$name")
        if (path.isNotEmpty() && !names.add(path)) throw ExtractionPolicyException("压缩包包含重复条目：$path")
        val matches = wanted.filter { path == it || path.startsWith("$it/") }
        matched.addAll(matches)
        return Entry(path, directory, path.isNotEmpty() && (wanted.isEmpty() || matches.isNotEmpty()))
    }
    private fun destination(name: String): File {
        val file = AndroidFolderAccess.child(root, name)
        if (ArchiveSafety.isLink(root) || file.canonicalFile != file.absoluteFile ||
            !file.path.startsWith(root.path + File.separator)) throw ExtractionPolicyException("解压路径已变化：$name")
        return file
    }
    private fun mkdirs(file: File) {
        if (file == root) return
        mkdirs(file.parentFile ?: throw IOException("目录路径无效"))
        if (!file.exists()) { if (!file.mkdir()) throw IOException("无法创建目录：${file.name}"); remember(file) }
        if (!file.isDirectory || ArchiveSafety.isLink(file)) throw ExtractionPolicyException("条目与目录冲突：${file.name}")
    }
    fun directory(entry: Entry, modified: Long) {
        if (!entry.included) return
        val file = destination(entry.name); mkdirs(file); directories += file to modified
    }
    fun file(entry: Entry, modified: Long, size: Long = -1): OutputStream {
        check(); require(entry.included && !entry.directory)
        val file = destination(entry.name); mkdirs(file.parentFile!!)
        val output = try { AndroidFolderAccess.output(file, exclusive = true) }
            catch (e: Exception) { throw IOException("无法创建文件，可能存在同名条目：${entry.name}", e) }
        remember(file, output)
        return object : FilterOutputStream(output) {
            var count = 0L; var closed = false
            override fun write(b: Int) { write(byteArrayOf(b.toByte()), 0, 1) }
            override fun write(b: ByteArray, off: Int, len: Int) {
                check()
                if (len > 0 && root.usableSpace in 1 until len + 1024L * 1024) throw IOException("空间不足，解压已停止")
                out.write(b, off, len); count = Math.addExact(count, len.toLong()); written += len
            }
            override fun close() {
                if (closed) return
                closed = true; super.close()
                if (modified > 0) file.setLastModified(modified)
                if (size >= 0 && count != size) throw IOException("解压长度不匹配：${entry.name}")
            }
        }
    }
    fun finish(mode: ExtractionMode): File {
        check()
        if (matched != wanted) throw IOException("所选条目已不存在或名称不匹配")
        val inventory = owned.associateBy { it.file.path }
        fun verify(file: File) {
            check()
            val item = inventory[file.path] ?: throw ExtractionPolicyException("临时目录出现外来文件")
            val stat = AndroidFolderAccess.identity(file)
            if (stat?.device != item.device || stat.inode != item.inode || ArchiveSafety.isLink(file))
                throw ExtractionPolicyException("临时解压内容被外部修改")
            if (file.isDirectory) (file.listFiles() ?: throw IOException("目录不可读取")).forEach(::verify)
        }
        verify(root)
        directories.sortedByDescending { it.first.path.length }.forEach { (file, time) -> if (time > 0) file.setLastModified(time) }
        if (mode == ExtractionMode.CURRENT) return publishCurrent(root.listFiles() ?: throw IOException("临时目录不可读取"))
        var index = 0
        while (true) {
            check()
            val target = AndroidFolderAccess.child(parent, stem + if (index == 0) "" else " ($index)")
            index++
            // Reserving the final directory is exclusive and never overwrites an existing item.
            if (!target.mkdir()) {
                if (exists(target)) {
                    if (mode == ExtractionMode.SMART) throw IOException("当前路径已有同名项目：${target.name}")
                    continue
                }
                throw IOException("无法保存解压目录")
            }
            val moved = mutableListOf<File>()
            try {
                for (child in root.listFiles() ?: throw IOException("临时目录不可读取")) {
                    check()
                    val destination = AndroidFolderAccess.child(target, child.name)
                    if (destination.exists() || !child.renameTo(destination)) throw IOException("无法保存解压文件：${child.name}")
                    moved += destination
                }
                root.delete(); committed = true; return target
            } catch (e: Exception) {
                // Move our own completed children back. Never recursively delete a final directory.
                for (file in moved.asReversed()) file.renameTo(AndroidFolderAccess.child(root, file.name))
                target.delete(); throw e
            }
        }
    }
    private fun exists(file: File): Boolean = AndroidFolderAccess.identity(file) != null

    /** Publish without overwriting. On error, the same ownership checks also roll back these paths. */
    private fun publishCurrent(children: Array<File>): File {
        fun publish(source: File, target: File) {
            check()
            if (target.canonicalFile != target.absoluteFile) throw IOException("输出路径已变化：${target.name}")
            if (source.isDirectory) {
                if (!target.mkdir()) throw IOException("无法创建目录：${target.name}")
                remember(target)
                val contents = source.listFiles() ?: throw IOException("临时目录不可读取")
                for (child in contents) publish(child, AndroidFolderAccess.child(target, child.name))
            } else {
                val output = try {
                    AndroidFolderAccess.output(target, exclusive = true)
                } catch (e: Exception) {
                    throw IOException("无法保存解压文件：${target.name}", e)
                }
                output.use {
                    remember(target, output)
                    AndroidFolderAccess.input(source).use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            check()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
            target.setLastModified(source.lastModified())
        }
        for (child in children) {
            if (exists(AndroidFolderAccess.child(parent, child.name))) throw IOException("当前路径已有同名项目：${child.name}")
        }
        for (child in children) publish(child, AndroidFolderAccess.child(parent, child.name))
        check()
        cleanOwned(owned.filter { it.file.path.startsWith(root.path + File.separator) || it.file == root })
        committed = true
        return parent
    }

    override fun close() {
        if (!committed) cleanOwned(owned)
    }

    private fun cleanOwned(items: List<Owned>) {
        items.asReversed().forEach { item ->
            try {
                val now = AndroidFolderAccess.identity(item.file)
                if (now?.device == item.device && now.inode == item.inode && !ArchiveSafety.isLink(item.file)) item.file.delete()
            } catch (_: Exception) { /* Missing or replaced paths are not ours to delete. */ }
        }
    }
    companion object {
        fun normalize(value: String, directory: Boolean = false): String {
            val raw = value.replace('\\', '/')
            if (raw.startsWith('/') || Regex("^[A-Za-z]:").containsMatchIn(raw) || '\u0000' in raw)
                throw ExtractionPolicyException("不安全的解压路径：$value")
            val parts = raw.split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.any { it == ".." } || (!directory && parts.isEmpty())) throw ExtractionPolicyException("不安全的解压路径：$value")
            return parts.joinToString("/")
        }
    }
}
