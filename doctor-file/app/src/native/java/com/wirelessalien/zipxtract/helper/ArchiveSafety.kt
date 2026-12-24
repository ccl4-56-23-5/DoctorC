/* Copyright (C) 2026. GPL-3.0-or-later; see License. */
package com.wirelessalien.zipxtract.helper

import com.wirelessalien.zipxtract.nativeui.AndroidFolderAccess
import com.wirelessalien.zipxtract.nativeui.IncomingFileNames
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** A closed inventory: no following links, silent unreadable directories, or recursive deletion. */
class ArchiveSafety private constructor(val roots: List<File>, val base: File, val entries: List<Entry>,
                                        private val sharedFiles: Boolean) {
    class SourceReadChanged(file: File) : IOException("读取时源文件变化：${file.name}，请等待写入完成，原件已保留")
    val entriesByName: Map<String, Entry> = entries.associateBy { it.name }
    data class Entry(val file: File, val name: String, val directory: Boolean, val size: Long,
                     val modified: Long, val hash: String)

    fun assertOutputOutsideSources(output: File) {
        val target = output.canonicalFile
        if (roots.any { target == it || (it.isDirectory && target.path.startsWith(it.path + File.separator)) })
            throw IOException("输出位置不能位于待压缩目录内 / Output is inside the source")
    }

    fun assertUnchanged(check: () -> Unit) {
        val fresh = inventory(roots.map { it.path }, sharedFiles, check)
        if (fresh.entries.map { it.copy(file = File(it.name)) } != entries.map { it.copy(file = File(it.name)) })
            throw IOException("源文件已变化，已保留全部源文件 / Source changed; originals retained")
    }

    /** Deletes only inventory leaves after a full check. New children prevent removal of their directory. */
    fun deleteVerifiedSources(check: () -> Unit): List<String> = deleteVerifiedSources(check, false)
    fun deleteVerifiedSources(check: () -> Unit, retainingOnInterruption: Boolean): List<String> {
        fun presentOrUnknown(file: File): Boolean = file.exists() ||
            (file.parentFile?.list()?.let { file.name in it } ?: true)
        try { assertUnchanged(check) } catch (e: Exception) {
            if (!retainingOnInterruption) throw e
            return entries.filter { presentOrUnknown(it.file) }.map { it.name }
        }
        val retained = mutableListOf<String>()
        val ordered = entries.sortedByDescending { it.file.path.length }
        for ((index, entry) in ordered.withIndex()) {
            try {
            check()
            val file = entry.file
            val same = file.canonicalFile == file.absoluteFile && !isLink(file) && file.exists() && file.isDirectory == entry.directory &&
                (entry.directory || (file.length() == entry.size && file.lastModified() == entry.modified &&
                    AndroidFolderAccess.input(file).use { digest(it, check) } == entry.hash))
            if (!same || !file.delete()) retained += entry.name
            } catch (e: Exception) {
                if (!retainingOnInterruption) throw e
                retained += ordered.drop(index).filter { presentOrUnknown(it.file) }.map { it.name }
                break
            }
        }
        return retained
    }

    companion object {
        fun checkCancelled(cancelled: () -> Boolean) { if (cancelled()) throw CancellationException("操作已取消；源文件保留") }
        fun isLink(file: File): Boolean = if (AndroidFolderAccess.remote(file)) {
            AndroidFolderAccess.identity(file)?.let { android.system.OsConstants.S_ISLNK(it.mode) } == true
        } else file.canonicalFile != File(file.parentFile?.canonicalFile, file.name)

        fun digest(input: InputStream, check: () -> Unit): String = readDigest(input, check, null, 0)

        private fun readDigest(input: InputStream, check: () -> Unit, file: File?, size: Long): String {
            var bytes = 0L
            val hash = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                check()
                val count = input.read(buffer)
                if (count < 0) break
                bytes += count
                if (file != null && bytes > size) throw SourceReadChanged(file)
                hash.update(buffer, 0, count)
            }
            if (file != null && bytes != size) throw SourceReadChanged(file)
            return hash.digest().joinToString("") { "%02x".format(it) }
        }

        fun capture(paths: List<String>, check: () -> Unit = {}): ArchiveSafety =
            inventory(paths, false, check)

        // SHARE files arrive in unrelated private folders. The folders are not part of
        // the selection. Keep original file handles for reads and use only leaf names
        // in the archive, including when rechecking the inventory before publication.
        fun captureShared(paths: List<String>, check: () -> Unit = {}): ArchiveSafety =
            inventory(paths, true, check)

        private fun inventory(paths: List<String>, sharedFiles: Boolean, check: () -> Unit): ArchiveSafety {
            if (paths.isEmpty()) throw IOException("未选择文件 / No sources")
            val inputs = paths.map { AndroidFolderAccess.file(it).absoluteFile }.distinct()
            val selected = if (sharedFiles) inputs else inputs.sortedBy { it.path.length }
            val roots = mutableListOf<File>()
            for (file in selected) {
                check()
                if (isLink(file)) throw IOException("不支持压缩符号链接 / Symbolic link: ${file.name}")
                val canonical = file.canonicalFile
                if (sharedFiles && !canonical.isFile) throw IOException("分享压缩只接受文件")
                if (roots.none { canonical == it || canonical.path.startsWith(it.path + File.separator) }) roots += canonical
            }
            var base = roots.first().parentFile ?: throw IOException("不能压缩根目录")
            if (sharedFiles) base = File(File.separator)
            while (!sharedFiles && roots.any { !it.path.startsWith(base.path + File.separator) })
                base = base.parentFile ?: throw IOException("源文件没有共同父目录")
            val entries = mutableListOf<Entry>()
            val used = mutableSetOf<String>()
            val suffixes = mutableMapOf<String, Int>()
            fun entryName(file: File): String {
                if (!sharedFiles) return file.relativeTo(base).invariantSeparatorsPath
                val name = IncomingFileNames.resolve(file.name, null)
                val key = name.lowercase()
                if (used.add(key)) return name
                val split = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
                var n = suffixes[key] ?: 0
                var candidate: String
                do {
                    check()
                    n++
                    candidate = name.take(split) + " ($n)" + name.drop(split)
                } while (!used.add(candidate.lowercase()))
                suffixes[key] = n
                return candidate
            }
            fun visit(file: File) {
                check()
                if (isLink(file) || !file.exists() || !file.canRead()) throw IOException("文件不可读取或为链接: ${file.name}")
                val directory = file.isDirectory
                if (!directory && !file.isFile) throw IOException("不支持的文件类型: ${file.name}")
                val modified = file.lastModified()
                val size = if (directory) 0L else file.length()
                val hash = if (directory) "" else AndroidFolderAccess.input(file).use { readDigest(it, check, file, size) }
                if (!directory && (file.length() != size || file.lastModified() != modified)) throw SourceReadChanged(file)
                entries += Entry(file, entryName(file), directory, size, modified, hash)
                if (directory) (file.listFiles() ?: throw IOException("目录不可读取: ${file.name}"))
                    .sortedBy { it.name }.forEach(::visit)
            }
            roots.forEach(::visit)
            return ArchiveSafety(roots, base, entries, sharedFiles)
        }
    }
}
