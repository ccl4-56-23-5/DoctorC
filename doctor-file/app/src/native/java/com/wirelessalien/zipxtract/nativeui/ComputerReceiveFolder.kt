package com.wirelessalien.zipxtract.nativeui

import android.content.SharedPreferences
import android.os.Environment
import com.wirelessalien.zipxtract.lan.LanDestination
import com.wirelessalien.zipxtract.lan.LanShape
import java.io.File

internal class ComputerReceiveFolder(
    private val prefs: SharedPreferences,
    private val downloads: File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
) {
    data class Selection(val configured: File, val folder: File, val warning: String?)

    fun resolve(roots: List<File>, sender: LanShape = LanShape.PC): Selection {
        val history = prefs.getString(MOBILE, null)?.let(::File)
        val saved = prefs.getString(COMPUTER, null)?.let(::File)
        // Snapshot the old shared preference before a phone can change it. Wait for
        // accessible storage if the first lookup occurs before storage authorization.
        val computer = saved ?: history?.let { writable(it, roots) } ?: downloads
        if (saved == null && writable(computer, roots) != null) {
            prefs.edit().putString(COMPUTER, computer.path).putBoolean(CHOSEN, false).apply()
        }
        val configured = if (sender == LanShape.PC) computer else history ?: downloads
        writable(configured, roots)?.let { return Selection(configured, it, null) }
        val fallback = writable(downloads, roots) ?: roots.firstNotNullOfOrNull { writable(it, roots) }
        val message = when {
            fallback == null -> "当前没有可写的保存目录，请检查存储权限或重新选择。"
            sender == LanShape.PC -> "电脑接收默认目录不可用，请确认本次保存位置。"
            else -> "上次接收目录不可用，请确认本次保存位置。"
        }
        return Selection(configured, fallback ?: roots.firstOrNull() ?: downloads, message)
    }

    fun writable(folder: File, roots: List<File>): File? = runCatching {
        if (!folder.isAbsolute) return null
        val target = AndroidFolderAccess.file(folder).canonicalFile
        val inStorage = roots.any { root ->
            root.isAbsolute && root.isDirectory && target.startsWith(root.canonicalFile)
        }
        target.takeIf { inStorage && LanDestination.canSave(it, 0L) }
    }.getOrNull()

    fun setDefault(folder: File, roots: List<File>): Boolean {
        val target = writable(folder, roots) ?: return false
        val editor = prefs.edit().putString(COMPUTER, target.path).putBoolean(CHOSEN, true)
        if (prefs.getString(COMPUTER, null) != target.path) editor.putBoolean(TRUST, false)
        editor.apply()
        return true
    }

    // Older versions also saved Download automatically. Keep custom paths visible on upgrade.
    fun chosen(): File? {
        val path = prefs.getString(COMPUTER, null) ?: return null
        return File(path).takeIf { prefs.getBoolean(CHOSEN, it != downloads) }
    }

    val trusted get() = prefs.getBoolean(TRUST, false)

    fun setTrusted(enabled: Boolean, roots: List<File>): Boolean {
        if (enabled && chosen()?.let { writable(it, roots) == it } != true) return false
        prefs.edit().putBoolean(TRUST, enabled).apply()
        return true
    }

    fun autoReceive(sender: LanShape, selection: Selection): File? =
        selection.folder.takeIf {
            sender == LanShape.PC && trusted && selection.warning == null && it == chosen()
        }

    fun rememberAccepted(sender: LanShape, target: File) {
        if (sender == LanShape.PC) return
        val editor = prefs.edit().putString(MOBILE, target.path)
        // Download may not yet exist on a new installation.
        if (!prefs.contains(COMPUTER)) editor.putString(COMPUTER, downloads.path)
        editor.apply()
    }

    fun remap(editor: SharedPreferences.Editor, mapPath: (String) -> String) {
        for (key in listOf(COMPUTER, MOBILE)) {
            val old = prefs.getString(key, null) ?: continue
            val new = mapPath(old)
            if (new != old) editor.putString(key, new)
        }
    }

    private companion object {
        const val COMPUTER = "computer_receive_folder"
        const val CHOSEN = "computer_receive_chosen"
        const val TRUST = "computer_receive_trusted"
        const val MOBILE = "lan_receive_folder"
    }
}
