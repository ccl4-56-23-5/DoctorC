package com.wirelessalien.zipxtract.nativeui

import android.content.SharedPreferences

internal class DirectoryBookmarks(private val prefs: SharedPreferences) {
    data class Bookmark(val path: String, val name: String?)

    fun list(): List<Bookmark> = paths().sorted().map { Bookmark(it, name(it)) }

    fun contains(path: String): Boolean = path in paths()

    fun name(path: String): String? = prefs.getString(nameKey(path), null)

    fun setSaved(path: String, saved: Boolean) {
        val current = paths()
        val editor = prefs.edit().putStringSet(PATHS, if (saved) current + path else current - path)
        if (!saved) editor.remove(nameKey(path))
        editor.apply()
    }

    fun setName(path: String, input: String) {
        if (!contains(path)) return
        prefs.edit().writeName(path, input.trim().takeIf(String::isNotEmpty)).apply()
    }

    fun remap(editor: SharedPreferences.Editor, mapPath: (String) -> String) {
        val current = paths()
        val moved = current.mapNotNull { path ->
            val target = mapPath(path)
            (target to Bookmark(path, name(path))).takeIf { target != path }
        }
        if (moved.isEmpty()) return
        // Remove every old key before writing new keys, so aliases also follow path swaps.
        moved.forEach { (_, bookmark) -> editor.remove(nameKey(bookmark.path)) }
        moved.forEach { (target, bookmark) -> editor.writeName(target, bookmark.name) }
        editor.putStringSet(PATHS, current.mapTo(mutableSetOf(), mapPath))
    }

    private fun SharedPreferences.Editor.writeName(path: String, name: String?): SharedPreferences.Editor =
        if (name == null) remove(nameKey(path)) else putString(nameKey(path), name)

    private fun paths(): Set<String> = prefs.getStringSet(PATHS, emptySet()).orEmpty()

    private fun nameKey(path: String): String = "directory_bookmark_name:$path"

    companion object {
        private const val PATHS = "directory_bookmarks"
    }
}
