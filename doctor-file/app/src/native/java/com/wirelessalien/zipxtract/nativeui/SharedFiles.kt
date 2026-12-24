package com.wirelessalien.zipxtract.nativeui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.preference.PreferenceManager
import com.wirelessalien.zipxtract.constant.BroadcastConstants
import java.util.concurrent.ConcurrentHashMap
import androidx.core.content.IntentCompat
import java.io.File

/** A single inbound share. Only copies made for this invocation belong to us. */
internal class SharedFiles(private val intent: Intent) {
    // Read the delivering component, including onNewIntent. MainActivity itself always compresses.
    val transfer = intent.component?.className == TRANSFER_ALIAS
    private val copies = mutableListOf<File>()

    fun streams(): List<Uri> {
        val many = intent.action == Intent.ACTION_SEND_MULTIPLE
        require(many || intent.action == Intent.ACTION_SEND)
        val streams = if (many) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        }
        // Android often mirrors EXTRA_STREAM into ClipData, which can also contain previews.
        val selected = streams.ifEmpty {
            intent.clipData?.let { clip ->
                (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
            }.orEmpty()
        }.distinct()
        require(selected.isNotEmpty()) { "请选择要分享的文件" }
        require(many || selected.size == 1) { "收到多个文件，请使用多选分享" }
        return selected
    }

    fun prepare(context: Context, roots: List<File>, check: () -> Unit): List<File> {
        val handoff = FileHandoff(context)
        val imports = File(context.cacheDir, "imports")
        return streams().map { uri ->
            check()
            when (uri.scheme) {
                "content" -> handoff.importContent(uri, handoff.incomingName(uri), imports, check).also(copies::add)
                "file" -> {
                    val file = File(requireNotNull(uri.path)).canonicalFile
                    require(roots.any { file.startsWith(it.canonicalFile) } && file.isFile && file.canRead()) {
                        "无法读取分享文件，请检查来源权限"
                    }
                    file
                }
                else -> throw IllegalArgumentException("不支持的分享 URI")
            }
        }
    }

    fun discardCopies() = discard(copies)

    // SafeArchiveService runs in this process. Only hand it private copies created by this batch,
    // never raw file:// sources, a directory supplied by the caller or a serialized URI grant.
    fun handOffArchive(jobId: String) {
        archiveCopies[jobId] = copies.toList()
    }

    companion object {
        private val archiveCopies = ConcurrentHashMap<String, List<File>>()

        fun isSharedArchive(jobId: String) = archiveCopies.containsKey(jobId)

        fun finishArchive(jobId: String) {
            archiveCopies.remove(jobId)?.let(::discard)
        }

        private fun discard(files: List<File>) {
            for (copy in files) {
                copy.delete()
                copy.parentFile?.delete()
            }
        }

        fun archiveName(paths: List<String>): String {
            val file = paths.singleOrNull()?.let(::File) ?: return "文件归档"
            val name = file.name
            val stem = name.lastIndexOf('.').takeIf { it > 0 }?.let { name.substring(0, it) } ?: name
            return stem.takeIf(FileManagerKernel::validName) ?: "文件归档"
        }

        fun archiveFolder(context: Context, roots: List<File>): File {
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val preference = PreferenceManager.getDefaultSharedPreferences(context)
                .getString(BroadcastConstants.PREFERENCE_ARCHIVE_DIR_PATH, null)
                ?.takeIf { it.isNotBlank() } ?: return downloads
            val folder = File(preference).takeIf { it.isAbsolute }
                ?: File(Environment.getExternalStorageDirectory(), preference)
            return writable(folder, roots) ?: downloads
        }

        fun writable(folder: File, roots: List<File>): File? = runCatching {
            val target = AndroidFolderAccess.file(folder).canonicalFile
            target.takeIf { it.isDirectory && it.canWrite() && roots.any { root -> it.startsWith(root.canonicalFile) } }
        }.getOrNull()


        const val TRANSFER_ALIAS = "com.wirelessalien.zipxtract.activity.ShareTransfer"
        fun handles(action: String?) = action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE
    }
}
