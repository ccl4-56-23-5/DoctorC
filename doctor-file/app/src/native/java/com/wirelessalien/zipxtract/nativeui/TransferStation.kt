package com.wirelessalien.zipxtract.nativeui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Process-local references to staged files. Only a successful directory drop starts disk I/O. */
internal object TransferStation {
    internal data class Identity(val device: Long, val inode: Long, val mode: Int)
    data class Item(
        val id: Long,
        val path: String,
        internal val identity: Identity,
        val job: String? = null,
        val selected: Boolean = false
    )

    private var nextId = 0L
    private val staged = MutableStateFlow<List<Item>>(emptyList())
    private val moveRequests = mutableMapOf<String, StationFileMove.Request>()
    val items = staged.asStateFlow()

    @Synchronized
    fun stage(paths: List<String>): Boolean {
        val existing = staged.value.mapTo(hashSetOf()) { it.path }
        val added = paths.distinct().filterNot(existing::contains).mapNotNull { path ->
            identity(path)?.let { Item(++nextId, path, it) }
        }
        if (added.isEmpty()) return false
        staged.value = staged.value + added
        return true
    }

    @Synchronized
    fun clear(): List<Item> {
        val (pending, moving) = staged.value.partition { it.job == null }
        staged.value = moving
        return pending
    }

    @Synchronized
    fun restore(cleared: List<Item>) {
        val existing = staged.value.mapTo(hashSetOf()) { it.path }
        val valid = cleared.filter { it.path !in existing && identity(it.path) == it.identity }
        staged.value = (staged.value + valid).sortedBy { it.id }
    }

    @Synchronized
    fun remove(id: Long) {
        staged.value = staged.value.filterNot { it.id == id && it.job == null }
    }

    @Synchronized
    fun toggleSelection(id: Long) {
        staged.value = staged.value.map { item ->
            if (item.id == id && item.job == null) item.copy(selected = !item.selected) else item
        }
    }

    @Synchronized
    fun toggleSelectAll() {
        val pending = staged.value.filter { it.job == null }
        val select = pending.any { !it.selected }
        staged.value = staged.value.map { if (it.job == null) it.copy(selected = select) else it }
    }

    fun dragItems(id: Long): List<Item> {
        val pending = staged.value.filter { it.job == null }
        val item = pending.firstOrNull { it.id == id } ?: return emptyList()
        return if (item.selected) pending.filter(Item::selected) else listOf(item)
    }

    @Synchronized
    fun begin(ids: Set<Long>, job: String, request: StationFileMove.Request): Boolean {
        if (ids.isEmpty() || staged.value.count { it.id in ids && it.job == null } != ids.size) return false
        moveRequests[job] = request
        staged.value = staged.value.map { if (it.id in ids) it.copy(job = job) else it }
        return true
    }

    @Synchronized
    fun moveRequest(job: String): StationFileMove.Request? = moveRequests[job]

    @Synchronized
    fun finish(job: String, moved: Set<String> = emptySet()) {
        moveRequests.remove(job)
        staged.value = staged.value.mapNotNull { item ->
            when {
                item.job != job -> item
                item.path in moved -> null
                else -> item.copy(job = null)
            }
        }
    }

    internal fun identity(path: String): Identity? = runCatching {
        AndroidFolderAccess.identity(File(path))?.let { Identity(it.device, it.inode, it.mode) }
    }.getOrNull()
}
