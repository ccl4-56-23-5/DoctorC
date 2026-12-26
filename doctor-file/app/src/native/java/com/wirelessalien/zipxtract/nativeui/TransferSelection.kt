package com.wirelessalien.zipxtract.nativeui

import kotlinx.coroutines.flow.MutableSharedFlow

/** Retained per browser/search instance. No Activity or View is captured by a receipt. */
internal class TransferSelection : AbstractMutableSet<String>() {
    private val marks = linkedMapOf<String, Any>()
    val delivered = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    override val size get() = marks.size
    override fun iterator() = marks.keys.iterator()
    override fun contains(element: String) = marks.containsKey(element)
    override fun remove(element: String) = marks.remove(element) != null
    override fun clear() = marks.clear()
    override fun add(element: String): Boolean {
        if (element in marks) return false
        // Deselecting and selecting the same path again creates a new user choice.
        marks[element] = Any()
        return true
    }

    fun receipt(paths: Collection<String>): (() -> Unit)? {
        val batch = paths.mapNotNull { path -> marks[path]?.let { path to it } }
        if (batch.isEmpty()) return null
        return {
            var changed = false
            for ((path, mark) in batch) {
                if (marks.remove(path, mark)) changed = true
            }
            if (changed) delivered.tryEmit(Unit)
        }
    }
}
