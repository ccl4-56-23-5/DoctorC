package com.wirelessalien.zipxtract.nativeui

import android.os.Environment
import java.io.File

/** Normalize saved paths for the two known app-specific shared-storage roots. */
internal object AndroidFolderAccess {
    private const val COMPAT_SUFFIX = "\u200B"
    private val names = listOf("data", "obb")

    private fun root() = File(Environment.getExternalStorageDirectory(), "Android")

    fun displayFile(file: File): File {
        for (name in names) {
            val ordinary = File(root(), name).path
            val alternate = ordinary + COMPAT_SUFFIX
            if (file.path == alternate || file.path.startsWith("$alternate/")) {
                return File(ordinary + file.path.removePrefix(alternate))
            }
        }
        return file
    }

}
