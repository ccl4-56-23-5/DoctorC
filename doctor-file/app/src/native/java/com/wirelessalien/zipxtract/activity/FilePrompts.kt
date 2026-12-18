package com.wirelessalien.zipxtract.activity

import java.io.File

internal object FilePrompts {
    fun selectionEnd(name: String, folder: Boolean): Int {
        val dot = name.lastIndexOf('.')
        return if (!folder && dot in 1 until name.lastIndex) dot else name.length
    }

    fun deletion(paths: List<String>): String {
        val shown = paths.take(3).map(::File)
        val sameFolder = shown.map { it.parent }.distinct().size == 1
        val preview = shown.joinToString("\n") { if (sameFolder) it.name else it.path }
        val rest = if (paths.size > shown.size) "\n另有 ${paths.size - shown.size} 项" else ""
        return "永久删除后无法恢复，文件夹内的内容也会删除。\n\n$preview$rest"
    }
}
