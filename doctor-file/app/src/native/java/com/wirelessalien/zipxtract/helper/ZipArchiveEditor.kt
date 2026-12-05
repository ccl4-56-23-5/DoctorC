package com.wirelessalien.zipxtract.helper

import com.wirelessalien.zipxtract.nativeui.AndroidFolderAccess
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.FileHeader
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/** Edit a same-volume copy and publish it at the original path in one rename. */
internal class ZipArchiveEditor(private val cancelled: () -> Boolean, private val phase: (String) -> Unit) {
    private fun check() = ArchiveSafety.checkCancelled(cancelled)

    fun update(source: File, password: String?, prefix: String,
               selected: List<String>, paths: List<String>): List<String> {
        val archive = AndroidFolderAccess.file(source)
        val remote = AndroidFolderAccess.remote(archive)
        require(selected.isEmpty() != paths.isEmpty())
        val initial = ArchiveFileState.read(archive)
        val passwordChars = password?.toCharArray()
        val plan = if (paths.isEmpty()) null else ArchiveSafety.capture(paths, ::check)
        plan?.assertOutputOutsideSources(archive)
        val additions = linkedMapOf<String, ArchiveSafety.Entry>()
        for (entry in plan?.entries.orEmpty()) {
            require(!entry.directory) { "请选择要加入的文件" }
            val name = ExtractionOutput.normalize(prefix + entry.file.name)
            require(additions.put(name, entry) == null) { "选中的文件中存在同名文件：$name" }
        }
        val stage = if (remote) AndroidFolderAccess.temporaryDirectory()
            else File(archive.parentFile, ".filedoctor-edit-${UUID.randomUUID()}")
        if (!stage.isDirectory && !stage.mkdir()) throw IOException("压缩包所在位置不可写")
        val staged = File(stage, archive.name)
        try {
            phase("正在准备压缩包…")
            AndroidFolderAccess.input(archive).use { input ->
                staged.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        check()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (ArchiveFileState.read(archive) != initial) throw IOException("压缩包已被修改")
            val removed = linkedSetOf<String>()
            val retained = linkedMapOf<String, FileHeader>()
            ZipFile(staged, passwordChars).use { zip ->
                if (!zip.isValidZipFile || zip.isSplitArchive) throw IOException("仅支持编辑有效的单卷 ZIP")
                val before = inventory(zip)
                val encrypted = before.values.firstOrNull { it.isEncrypted && !it.isDirectory }
                if (encrypted != null) {
                    if (password.isNullOrEmpty()) throw IOException("请输入压缩包密码")
                    zip.getInputStream(encrypted).use(::digest)
                }
                for (entry in selected) {
                    val matches = before.keys.filter { it == entry || it.startsWith("$entry/") }
                    if (matches.isEmpty()) throw IOException("条目已不存在：$entry")
                    removed.addAll(matches)
                }
                retained.putAll(before.filterKeys { it !in removed })
                for (name in additions.keys) {
                    if (name in before || before.keys.any { it.startsWith("$name/") } ||
                        parents(name).any { before[it]?.isDirectory == false }) {
                        throw IOException("压缩包中已有同名项目：$name")
                    }
                }
                phase("正在更新压缩包…")
                if (removed.isNotEmpty()) zip.removeFiles(removed.map { before.getValue(it).fileName })
                for ((name, entry) in additions) {
                    check()
                    val params = ZipParameters().apply {
                        fileNameInZip = name
                        isOverrideExistingFilesInZip = false
                        if (encrypted != null) {
                            isEncryptFiles = true
                            encryptionMethod = EncryptionMethod.AES
                        }
                    }
                    if (AndroidFolderAccess.remote(entry.file)) {
                        params.entrySize = entry.size
                        params.lastModifiedFileTime = entry.modified
                        AndroidFolderAccess.input(entry.file).use { zip.addStream(it, params) }
                    } else {
                        zip.addFile(entry.file, params)
                    }
                }
            }
            phase("正在校验压缩包…")
            ZipFile(staged, passwordChars).use { zip ->
                val actual = inventory(zip)
                if (actual.keys != retained.keys + additions.keys) throw IOException("更新后的条目与预期不一致")
                for ((name, header) in actual) {
                    check()
                    val previous = retained[name]
                    if (previous != null && (header.isDirectory != previous.isDirectory ||
                            header.uncompressedSize != previous.uncompressedSize || header.crc != previous.crc ||
                            header.isEncrypted != previous.isEncrypted)) throw IOException("原有条目校验失败：$name")
                    if (!header.isDirectory) {
                        val hash = zip.getInputStream(header).use(::digest)
                        if (name in additions && hash != additions.getValue(name).hash)
                            throw IOException("新增文件校验失败：$name")
                    }
                }
            }
            plan?.assertUnchanged(::check)
            val expectedHash = staged.inputStream().use(::digest)
            java.io.RandomAccessFile(staged, "rw").use { it.fd.sync() }
            check()
            if (ArchiveFileState.read(archive) != initial) throw IOException("压缩包已被修改")
            if (remote) {
                val parent = archive.parentFile ?: throw IOException("无法定位压缩包目录")
                val target = AndroidFolderAccess.child(parent, ".filedoctor-edit-${UUID.randomUUID()}.zip")
                var owned: ArchiveFileState? = null
                try {
                    AndroidFolderAccess.output(target, exclusive = true).use { output ->
                        owned = ArchiveFileState.read(target)
                        staged.inputStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                check()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                        output.fd.sync()
                    }
                    if (AndroidFolderAccess.input(target).use(::digest) != expectedHash ||
                        ArchiveFileState.read(archive) != initial) throw IOException("压缩包校验失败或源文件已变化")
                    check()
                    AndroidFolderAccess.move(target, archive, replace = true)
                } finally {
                    runCatching {
                        val current = ArchiveFileState.read(target)
                        if (current.device == owned?.device && current.inode == owned?.inode) target.delete()
                    }
                }
            } else {
                AndroidFolderAccess.move(staged, archive, replace = true)
            }
            if (plan == null) return emptyList()

            phase("正在移除压缩包外的原文件…")
            val published = ArchiveFileState.read(archive)
            if (AndroidFolderAccess.input(archive).use { ArchiveSafety.digest(it) {} } != expectedHash)
                throw IOException("原路径上的压缩包校验失败，外部文件已保留")
            return plan.deleteVerifiedSources({
                check()
                if (ArchiveFileState.read(archive) != published)
                    throw IOException("压缩包已变化，停止移除外部文件")
            }, retainingOnInterruption = true)
        } finally {
            passwordChars?.fill('\u0000')
            if (!ArchiveSafety.isLink(stage)) {
                stage.listFiles()?.filter { it.isFile && !ArchiveSafety.isLink(it) }?.forEach { it.delete() }
                stage.delete()
            }
        }
    }

    private fun digest(input: InputStream) = ArchiveSafety.digest(input, ::check)

    private fun inventory(zip: ZipFile): Map<String, FileHeader> {
        val items = linkedMapOf<String, FileHeader>()
        for (header in zip.fileHeaders) {
            check()
            val name = ExtractionOutput.normalize(header.fileName, header.isDirectory)
            if (name.isEmpty() || items.put(name, header) != null)
                throw IOException("压缩包中存在重复或无效的路径")
        }
        return items
    }

    private fun parents(name: String): Sequence<String> =
        generateSequence(name.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "") }.takeWhile { it.isNotEmpty() }
}
