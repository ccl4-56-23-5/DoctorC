package com.wirelessalien.zipxtract.privileged

import java.io.File

data class AndroidDataEntry(
    val file: File,
    val directory: Boolean,
    val size: Long,
    val modified: Long,
    val readable: Boolean,
    val writable: Boolean,
    val device: Long,
    val inode: Long,
    val mode: Int,
    val changed: Long,
    val changedNanos: Long,
    val modifiedSeconds: Long,
    val modifiedNanos: Long,
    val accessedSeconds: Long,
    val accessedNanos: Long
)

internal object AndroidDataPath {
    private val primaryAliases = listOf("/sdcard", "/mnt/sdcard", "/storage/self/primary", "/storage/emulated/legacy")
    private val portableVolume = Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}|[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}")

    fun userId(uid: Int): Int = uid / 100_000

    fun normalize(file: File, userId: Int): String? {
        val path = file.absolutePath
        val alias = primaryAliases.firstOrNull { path == it || path.startsWith("$it/") }
        val normalized = if (alias == null) path else "/storage/emulated/$userId" + path.removePrefix(alias)
        return normalized.takeIf { root(it, userId) != null }
    }

    fun root(path: String, userId: Int): String? {
        if (!path.startsWith("/storage/") || '\u0000' in path) return null
        val parts = path.drop(1).split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        val offset = when {
            parts.getOrNull(1) == "emulated" && parts.getOrNull(2) == userId.toString() -> 3
            parts.getOrNull(1)?.matches(portableVolume) == true -> 2
            else -> return null
        }
        if (parts.getOrNull(offset) != "Android" || parts.getOrNull(offset + 1) != "data") return null
        return parts.take(offset + 2).joinToString("/", prefix = "/")
    }
}
