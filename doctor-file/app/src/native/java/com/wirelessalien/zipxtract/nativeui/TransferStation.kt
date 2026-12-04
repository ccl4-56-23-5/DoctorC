package com.wirelessalien.zipxtract.nativeui

import android.system.Os
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Process-local references to staged files. Only a successful directory drop starts disk I/O. */
internal object TransferStation {
    internal data class Identity(val device: Long, val inode: Long, val mode: Int)
    data class Group internal constructor(
        val id: Long,
        internal val identities: Map<String, Identity>,
        val job: String? = null
    ) {
        val paths: Set<String> get() = identities.keys
    }

    private var nextId = 0L
    private val staged = MutableStateFlow<List<Group>>(emptyList())
    val groups = staged.asStateFlow()

    @Synchronized
    fun stage(paths: List<String>): Boolean {
        val existing = staged.value.flatMap { it.paths }.toHashSet()
        val identities = paths.distinct().filterNot(existing::contains).mapNotNull { path ->
            identity(path)?.let { path to it }
        }.toMap()
        if (identities.isEmpty()) return false
        staged.value = staged.value + Group(++nextId, identities)
        return true
    }

    @Synchronized
    fun remove(id: Long) {
        staged.value = staged.value.filterNot { it.id == id && it.job == null }
    }

    @Synchronized
    fun begin(id: Long, job: String): Boolean {
        if (staged.value.none { it.id == id && it.job == null }) return false
        staged.value = staged.value.map { if (it.id == id) it.copy(job = job) else it }
        return true
    }

    fun checkSources(job: String) {
        val group = staged.value.firstOrNull { it.job == job } ?: return
        val changed = group.identities.entries.firstOrNull { identity(it.key) != it.value } ?: return
        throw java.io.IOException("中转站中的源文件已变化：${java.io.File(changed.key).name}")
    }

    @Synchronized
    fun finish(job: String, moved: Set<String> = emptySet()) {
        staged.value = staged.value.mapNotNull { group ->
            if (group.job != job) group else {
                val remaining = group.identities - moved
                if (remaining.isEmpty()) null else group.copy(identities = remaining, job = null)
            }
        }
    }

    private fun identity(path: String): Identity? = runCatching {
        val stat = Os.lstat(path)
        Identity(stat.st_dev, stat.st_ino, stat.st_mode)
    }.getOrNull()
}
