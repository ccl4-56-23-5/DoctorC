package com.wirelessalien.zipxtract.nativeui

import android.system.OsConstants
import com.wirelessalien.zipxtract.helper.ArchiveSafety
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CancellationException

/** A station drop is independent per top-level source. The source and any replaced target survive
 * until publication, and a failed installation restores the previous destination. */
internal object StationFileMove {
    internal data class Entry(
        val device: Long, val inode: Long, val mode: Int, val size: Long, val modified: Long
    ) {
        val directory: Boolean get() = OsConstants.S_ISDIR(mode)
        val regular: Boolean get() = OsConstants.S_ISREG(mode)
        fun owns(other: Entry?): Boolean = other != null && device == other.device &&
            inode == other.inode && mode == other.mode
    }

    internal data class Root(
        val source: File,
        val staged: List<TransferStation.Item>,
        val target: File,
        val directory: Entry,
        val existing: Entry?,
        val blocked: String?
    )

    private data class Workspace(val file: File, val identity: Entry)

    internal data class Request(val roots: List<Root>, val overwrite: Boolean = false) {
        val conflicts: Int get() = roots.count { it.existing != null }
    }

    internal data class Result(
        val moved: Set<String>, val skipped: Int, val failures: List<String>, val recovery: List<String>
    ) {
        fun message(): String = buildString {
            append("已移动${moved.size}项")
            if (skipped > 0) append("，跳过${skipped}项")
            val detail = recovery.firstOrNull() ?: failures.firstOrNull()
            if (detail != null) append("。").append(detail)
        }
    }

    private class RecoveryRequired(paths: List<File>, cause: Exception) :
        IOException("恢复受阻，临时内容保留在 ${paths.joinToString("、") { it.path }}", cause)

    fun prepare(items: List<TransferStation.Item>, destination: File): Request {
        val directory = AndroidFolderAccess.file(destination).canonicalFile
        if (!directory.isDirectory || !directory.canWrite()) throw IOException("目标目录不可写")
        val destinationEntry = entry(directory) ?: throw IOException("目标目录已变化")
        val sources = linkedMapOf<File, MutableList<TransferStation.Item>>()
        for ((source, item) in items.map { AndroidFolderAccess.file(it.path).canonicalFile to it }.sortedBy { it.first.path.length }) {
            val root = sources.keys.firstOrNull { contains(it, source) } ?: source
            sources.getOrPut(root) { mutableListOf() }.add(item)
        }
        val duplicateNames = sources.keys.groupingBy { it.name }.eachCount()
        return Request(sources.map { (source, staged) ->
            val target = AndroidFolderAccess.child(directory, source.name)
            val existing = entry(target)
            val mode = staged.first().identity.mode
            val blocked = when {
                duplicateNames.getValue(source.name) > 1 -> "所选来源有同名项目，已保留"
                contains(source, directory) -> "目标位于源项目内，已保留"
                sources.keys.any { contains(target, it) } -> "目标与源项目重叠，已保留"
                !OsConstants.S_ISDIR(mode) && !OsConstants.S_ISREG(mode) -> "不支持移动链接或特殊文件"
                existing != null && (!existing.directory && !existing.regular ||
                    existing.directory != OsConstants.S_ISDIR(mode)) -> "同名项目类型不同或为链接，已保留"
                else -> null
            }
            Root(source, staged, target, destinationEntry, existing, blocked)
        })
    }

    fun execute(request: Request, check: () -> Unit, progress: (Int) -> Unit): Result {
        val moved = mutableSetOf<String>()
        val failures = mutableListOf<String>()
        val recovery = mutableListOf<String>()
        var skipped = 0
        for ((index, root) in request.roots.withIndex()) {
            try {
                check()
                when {
                    root.blocked != null -> {
                        skipped += root.staged.size
                        failures += "${root.source.name}：${root.blocked}"
                    }
                    root.existing != null && !request.overwrite -> skipped += root.staged.size
                    else -> {
                        val warning = installWhenStable(root, check) { percent ->
                            progress((index * 100 + percent) / request.roots.size)
                        }
                        moved += root.staged.map(TransferStation.Item::path)
                        if (warning != null) recovery += warning
                    }
                }
            } catch (cancelled: CancellationException) {
                skipped += request.roots.drop(index).sumOf { it.staged.size }
                failures += cancelled.message ?: "移动已取消"
                break
            } catch (error: RecoveryRequired) {
                skipped += root.staged.size
                recovery += "${root.source.name}：${error.message}"
            } catch (error: Exception) {
                skipped += root.staged.size
                failures += "${root.source.name}：${error.message ?: "移动失败，源文件已保留"}"
            }
            progress((index + 1) * 100 / request.roots.size)
        }
        return Result(moved, skipped, failures, recovery)
    }

    // Only retry unstable reads. install has already rolled back and cleaned its workspace.
    private fun installWhenStable(root: Root, check: () -> Unit, progress: (Int) -> Unit): String? {
        for (attempt in 0..2) {
            try {
                return install(root, check, progress)
            } catch (change: ArchiveSafety.SourceReadChanged) {
                if (attempt == 2) throw change
                repeat(3 shl attempt) { check(); Thread.sleep(50) }
                check()
                checkTarget(root)
                if (root.staged.any { TransferStation.identity(it.path) != it.identity }) throw change
            }
        }
        error("Unreachable")
    }

    private fun install(root: Root, check: () -> Unit, progress: (Int) -> Unit): String? {
        val sourceState = entry(root.source) ?: throw IOException("源项目已不存在")
        checkSources(root, sourceState)
        checkTarget(root)
        val workspace = workspace(root.target.parentFile!!)
        val incoming = AndroidFolderAccess.child(workspace.file, "incoming")
        val prepared = AndroidFolderAccess.child(incoming, root.source.name)
        val previous = AndroidFolderAccess.child(workspace.file, "previous")
        val direct = sourceState.device == root.directory.device &&
            AndroidFolderAccess.remote(root.source) == AndroidFolderAccess.remote(root.target)
        var previousSaved = false
        var committed = false
        var preserve = false
        var retained = false
        try {
            val plan = ArchiveSafety.capture(listOf(root.source.path), check)
            if (direct) {
                // Preserve open handles and late edits by moving the actual tree, not a copy.
                plan.assertUnchanged(check)
                progress(95)
            } else {
                if (!incoming.mkdir()) throw IOException("无法创建移动临时目录")
                plan.assertOutputOutsideSources(incoming)
                FileManagerKernel.copyInto(plan, incoming, check, progress = progress)
            }
            check()
            val afterRead = entry(root.source)
            if (sourceState.owns(afterRead) && afterRead != sourceState)
                throw ArchiveSafety.SourceReadChanged(root.source)
            checkSources(root, sourceState)
            checkTarget(root)
            if (root.existing != null) {
                AndroidFolderAccess.move(root.target, previous, replace = true)
                previousSaved = true
                if (entry(previous) != root.existing) throw IOException("同名项目已变化，未覆盖")
            }
            val installed = publish(if (direct) root.source else prepared, root.target)
            committed = true
            if (!direct) {
                // Keep the source in place. Remove only inventoried, unchanged leaves.
                retained = runCatching {
                    checkSources(root, sourceState)
                    checkInstalledTarget(root, installed)
                    val saved = ArchiveSafety.capture(listOf(root.target.path), check)
                    val expected = plan.entries.map { Triple(it.name, it.directory, it.hash) }
                    if (saved.entries.map { Triple(it.name, it.directory, it.hash) } != expected)
                        throw IOException("目标内容已变化")
                    plan.deleteVerifiedSources({
                        check()
                        checkInstalledTarget(root, installed)
                    }, retainingOnInterruption = true).isNotEmpty()
                }.getOrDefault(true)
            }
        } catch (error: Exception) {
            if (previousSaved && !committed && runCatching { publish(previous, root.target) }.isFailure) {
                preserve = true
                throw RecoveryRequired(listOf(workspace.file), error)
            }
            throw error
        } finally {
            if (!committed && !preserve) clean(workspace)
        }
        if (retained) {
            if (previousSaved || !clean(workspace)) throw RecoveryRequired(listOf(workspace.file), IOException("源内容有变化"))
            throw IOException("已复制到目标，未确认的源项目仍保留，请检查后再操作")
        }
        return if (clean(workspace)) null else "移动已完成，临时内容保留在 " + workspace.file.path
    }

    private fun checkSources(root: Root, sourceState: Entry) {
        if (entry(root.source) != sourceState || root.staged.any { TransferStation.identity(it.path) != it.identity }) {
            throw IOException("中转站中的源文件已变化")
        }
    }

    private fun checkInstalledTarget(root: Root, installed: Entry) {
        if (entry(root.target) != installed) throw IOException("已发布的目标项目发生变化")
    }

    private fun checkTarget(root: Root) {
        val parent = root.target.parentFile!!
        if (parent.canonicalFile != parent || !root.directory.owns(entry(parent))) {
            throw IOException("目标目录已变化，未移动此项目")
        }
        if (entry(root.target) != root.existing) throw IOException("目标项目已变化，未覆盖")
    }

    /** Acquire the final path exclusively before publishing with the same filesystem rename. */
    private fun publish(source: File, target: File): Entry {
        val incoming = entry(source) ?: throw IOException("临时项目已变化")
        val reserved = if (incoming.directory) target.mkdir() else target.createNewFile()
        if (!reserved) throw IOException("目标出现同名项目，未覆盖")
        val placeholder = entry(target) ?: throw IOException("目标路径已变化")
        try {
            if (entry(target) != placeholder) throw IOException("目标路径已变化")
            AndroidFolderAccess.move(source, target, replace = true)
        } catch (error: Exception) {
            if (entry(target) == placeholder) target.delete()
            throw error
        }
        return incoming
    }

    private fun workspace(parent: File): Workspace {
        val file = AndroidFolderAccess.child(parent, ".FileDoctorC-move-${UUID.randomUUID()}")
        if (!file.mkdir()) throw IOException("无法创建移动临时目录")
        return Workspace(file, entry(file) ?: throw IOException("移动临时目录已变化"))
    }

    private fun clean(workspace: Workspace): Boolean = runCatching {
        removeTree(workspace.file, workspace.identity)
    }.getOrDefault(false)

    private fun removeTree(file: File, expected: Entry): Boolean {
        val before = entry(file) ?: return true
        return expected.owns(before) && removeTree(file)
    }

    private fun removeTree(file: File): Boolean {
        val before = entry(file) ?: return true
        // lstat prevents traversal through links, including ones in an existing target folder.
        if (before.directory) {
            val children = file.listFiles() ?: return false
            if (!before.owns(entry(file))) return false
            if (!children.all(::removeTree)) return false
        }
        return before.owns(entry(file)) && file.delete()
    }

    private fun contains(parent: File, child: File): Boolean =
        parent == child || child.path.startsWith(parent.path + File.separator)

    private fun entry(file: File): Entry? = AndroidFolderAccess.identity(file)?.let {
        Entry(it.device, it.inode, it.mode, it.size, it.modified)
    }
}
