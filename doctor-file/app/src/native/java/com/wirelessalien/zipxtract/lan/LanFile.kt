package com.wirelessalien.zipxtract.lan

import android.os.Build
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.webkit.MimeTypeMap
import androidx.annotation.Keep
import com.wirelessalien.zipxtract.nativeui.AndroidFolderAccess
import com.wirelessalien.zipxtract.nativeui.FileManagerKernel
import com.wirelessalien.zipxtract.privileged.AndroidDataAccess
import com.wirelessalien.zipxtract.privileged.AndroidDataEntry
import org.json.JSONObject
import java.io.EOFException
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

internal data class LanFile(
    val id: String,
    val name: String,
    val size: Long,
    val times: FileTimes,
    val mime: String
) {
    fun json() = JSONObject().put("id", id).put("fileName", name).put("size", size)
        .put("fileType", mime)
        .put("metadata", JSONObject().put("modified", times.modified).put("accessed", times.accessed))

    companion object {
        val identifier = Regex("[A-Za-z0-9_-]{1,80}")
        fun fromJson(id: String, value: JSONObject): LanFile {
            val name = value.getString("fileName")
            val size = value.getLong("size")
            val times = value.getJSONObject("metadata")
            require(identifier.matches(id) && value.getString("id") == id && validName(name))
            require(size in 0..Long.MAX_VALUE - LAN_DIGEST_BYTES)
            val modified = times.getString("modified")
            val accessed = times.optString("accessed").takeUnless { it.isBlank() || it == "null" }
            return LanFile(id, name, size, FileTimes(modified, accessed).validated(),
                value.optString("fileType", "application/octet-stream"))
        }

        fun validName(name: String) = FileManagerKernel.validName(name) &&
            name.toByteArray(Charsets.UTF_8).size <= 240 && name.none { it.isISOControl() }
    }
}

internal data class FileTimes(val modified: String, val accessed: String?) {
    // One validated pair for both staging and final-path restoration. Senders never parse it.
    private val decoded by lazy {
        val modification = requireNotNull(parse(modified)) { "修改时间无效" }
        val access = accessed?.let { requireNotNull(parse(it)) { "访问时间无效" } }
        modification to access
    }

    fun validated() = apply { decoded }

    /** 1 = modification time differs, 2 = access time differs. */
    fun restore(file: File): Int {
        val (modification, access) = decoded
        if (AndroidFolderAccess.remote(file)) {
            val restored = runCatching {
                AndroidDataAccess.setTimes(file, modification.seconds, modification.nanos, access?.seconds ?: 0, access?.nanos ?: -1)
            }.isSuccess
            if (!restored && access != null) {
                runCatching { AndroidDataAccess.setTimes(file, modification.seconds, modification.nanos) }
            }
            val actual = runCatching { AndroidDataAccess.stat(file) }.getOrNull()
            val mtime = actual != null && actual.modifiedSeconds == modification.seconds && actual.modifiedNanos == modification.nanos
            val atime = access == null || (actual != null && actual.accessedSeconds == access.seconds && actual.accessedNanos == access.nanos)
            return (if (mtime) 0 else 1) or (if (atime) 0 else 2)
        }
        val path = file.path.toByteArray(Charsets.UTF_8)
        var error = NativeFileTimes.write(path, modification.seconds, modification.nanos,
            access?.seconds ?: 0, access?.nanos ?: -1)
        if (error != 0 && access != null) {
            error = NativeFileTimes.write(path, modification.seconds, modification.nanos, 0, -1)
        }
        if (error != 0 && modification.seconds >= 0) {
            file.setLastModified(modification.seconds * 1000 + modification.nanos / 1_000_000)
        }
        val actual = NativeFileTimes.read(path)
        val mtime = actual != null && actual[0] == modification.seconds && actual[1] == modification.nanos
        val atime = access == null || (actual != null && actual[2] == access.seconds && actual[3] == access.nanos)
        return (if (mtime) 0 else 1) or (if (atime) 0 else 2)
    }

    companion object {
        fun read(file: File): FileTimes {
            val value = NativeFileTimes.read(file.path.toByteArray(Charsets.UTF_8))
                ?: throw IOException("无法读取文件时间：${file.name}")
            return FileTimes(format(value[0], value[1]), format(value[2], value[3]))
        }

        fun read(entry: AndroidDataEntry) = FileTimes(format(entry.modifiedSeconds, entry.modifiedNanos),
            format(entry.accessedSeconds, entry.accessedNanos))

        fun valid(value: String) = parse(value) != null

        private data class Timestamp(val seconds: Long, val nanos: Long)
        private val wireTimestamp = Regex(
            """(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d{1,9}))?(Z|[+-]\d{2}:\d{2})"""
        )

        private fun utcFormat(pattern: String) = SimpleDateFormat(pattern, Locale.ROOT).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }

        // DateFormat is mutable. Never share a formatter between workers or with the parser.
        private val writer = ThreadLocal.withInitial { utcFormat("yyyy-MM-dd'T'HH:mm:ss") }
        private val reader = ThreadLocal.withInitial { utcFormat("yyyy-MM-dd'T'HH:mm:ssXXX") }

        private fun format(seconds: Long, nanos: Long): String {
            val whole = checkNotNull(writer.get()).format(Date(seconds * 1000))
            val fraction = if (nanos == 0L) "" else "." + nanos.toString().padStart(9, '0').trimEnd('0')
            return "$whole${fraction}Z"
        }

        private fun parse(value: String): Timestamp? {
            val match = wireTimestamp.matchEntire(value) ?: return null
            val (seconds, fraction, offset) = match.destructured
            val whole = seconds + offset
            val position = ParsePosition(0)
            val date = checkNotNull(reader.get()).parse(whole, position) ?: return null
            if (position.index != whole.length) return null
            return Timestamp(date.time / 1000, fraction.padEnd(9, '0').toLong())
        }
    }
}

@Keep
private object NativeFileTimes {
    init { System.loadLibrary("zipdoctor_times") }
    external fun read(path: ByteArray): LongArray?
    external fun write(path: ByteArray, modifiedSeconds: Long, modifiedNanos: Long,
                       accessedSeconds: Long, accessedNanos: Long): Int
}

internal class LanSource private constructor(
    val file: File,
    val meta: LanFile,
    val directory: Boolean,
    private val stat: SourceState
) {
    fun check() {
        val (current, times) = state(file)
        if (!matches(current) || times.modified != meta.times.modified) changed()
    }

    fun writePayload(output: OutputStream, check: () -> Unit, progress: (Long) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        fun copy(input: FileInputStream) {
            if (!matches(sourceState(Os.fstat(input.fd)))) changed()
            streamBytes(input, output, meta.size, check, progress, digest)
            if (input.read() >= 0) changed()
        }
        if (AndroidFolderAccess.remote(file)) {
            AndroidFolderAccess.input(file).use(::copy)
        } else {
            val descriptor = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
            try {
                FileInputStream(descriptor).use(::copy)
            } finally {
                if (descriptor.valid()) Os.close(descriptor)
            }
        }
        this.check()
        output.write(digest.digest())
    }

    private fun matches(current: SourceState): Boolean {
        val expectedType = if (directory) OsConstants.S_ISDIR(current.mode) else OsConstants.S_ISREG(current.mode)
        return stat.device == current.device && stat.inode == current.inode && expectedType &&
            (directory || current.size == meta.size) && stat.changed == current.changed && stat.changedNanos == current.changedNanos
    }

    private fun changed(): Nothing = throw IOException("源项目已变化：" + file.name)

    private data class SourceState(val device: Long, val inode: Long, val mode: Int, val size: Long,
                                   val changed: Long, val changedNanos: Long)

    companion object {
        private fun sourceState(stat: StructStat) = SourceState(stat.st_dev, stat.st_ino, stat.st_mode, stat.st_size,
            stat.st_ctime, if (Build.VERSION.SDK_INT >= 27) stat.st_ctim.tv_nsec else 0)

        private fun state(file: File): Pair<SourceState, FileTimes> =
            if (AndroidFolderAccess.remote(file)) {
                val stat = AndroidDataAccess.stat(file) ?: throw IOException("无法读取文件信息：" + file.name)
                SourceState(stat.device, stat.inode, stat.mode, stat.size, stat.changed, stat.changedNanos) to FileTimes.read(stat)
            } else sourceState(Os.lstat(file.path)) to FileTimes.read(file)

        fun inspect(requested: File, allowDirectory: Boolean = false, treeRecord: Boolean = false): LanSource {
            val file = AndroidFolderAccess.file(requested)
            val (stat, times) = state(file)
            val directory = OsConstants.S_ISDIR(stat.mode)
            require((OsConstants.S_ISREG(stat.mode) || (allowDirectory && directory)) && LanFile.validName(file.name)) {
                "无法发送文件或文件夹：" + file.name
            }
            // Directory streams carry names, sizes and times directly. Only legacy per-file
            // offers consume the random token and MIME type.
            if (treeRecord) return LanSource(file, LanFile("", file.name,
                if (directory) 0L else stat.size, times, ""), directory, stat)
            val mime = if (directory) "inode/directory" else
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase(Locale.ROOT))
                    ?: "application/octet-stream"
            return LanSource(file, LanFile(UUID.randomUUID().toString(), file.name,
                if (directory) 0L else stat.size, times, mime), directory, stat)
        }
    }
}

internal data class LanReceipt(val name: String, val timeWarnings: Int)
internal class HashMismatch : IOException("文件 SHA-256 校验失败")
internal const val LAN_DIGEST_BYTES = 32

internal object LanDestination {
    fun canSave(folder: File?, bytes: Long): Boolean {
        val target = folder?.let(AndroidFolderAccess::file) ?: return false
        return runCatching {
            requireDirectory(target)
            val volume = if (AndroidFolderAccess.remote(target)) File(target.path.substringBefore("/Android/data")) else target
            target.canWrite() && bytes <= volume.usableSpace
        }.getOrDefault(false)
    }

    fun requireDirectory(folder: File) {
        val directory = AndroidFolderAccess.file(folder)
        require(directory.isDirectory && directory.canonicalFile == directory) { "接收目录已移动或不可用" }
    }

    fun createDirectory(parent: File, name: String, renameOnConflict: Boolean): File {
        requireDirectory(parent)
        require(LanFile.validName(name)) { "文件夹名称无效" }
        for (index in 0..(if (renameOnConflict) 9999 else 0)) {
            val target = AndroidFolderAccess.child(parent, if (index == 0) name else "$name ($index)")
            if (target.mkdir()) return target
            if (!target.exists()) throw IOException("无法创建文件夹：" + target.name)
        }
        throw IOException("目标文件夹名称冲突：" + name)
    }

    fun save(
        folder: File,
        meta: LanFile,
        input: InputStream,
        check: () -> Unit,
        progress: (Long) -> Unit,
        renameOnConflict: Boolean = true
    ): LanReceipt {
        requireDirectory(folder)
        require(LanFile.validName(meta.name)) { "文件名无效" }
        val remote = AndroidFolderAccess.remote(folder)
        val staging = if (remote) AndroidFolderAccess.child(folder, ".filedoctor-lan-${UUID.randomUUID()}.part")
            else File.createTempFile(".filedoctor-lan-", ".part", folder)
        var stagingInode: AndroidFolderAccess.Inode? = null
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            AndroidFolderAccess.output(staging, exclusive = remote).use { output ->
                val stat = Os.fstat(output.fd)
                stagingInode = AndroidFolderAccess.Inode(stat.st_dev, stat.st_ino)
                streamBytes(input, output, meta.size, check, progress, digest)
                val expected = ByteArray(LAN_DIGEST_BYTES)
                DataInputStream(input).readFully(expected)
                if (!MessageDigest.isEqual(expected, digest.digest())) throw HashMismatch()
                output.fd.sync()
            }
            if (!owned(staging, stagingInode)) throw IOException("接收暂存文件已变化")
            val warnings = meta.times.restore(staging)
            check()
            requireDirectory(folder)
            val target = publish(staging, folder, meta.name, renameOnConflict)
            // Publishing can pass through the system's shared-storage layer. Verify the final path.
            val actual = runCatching { meta.times.restore(target) }.getOrDefault(warnings or 3)
            return LanReceipt(target.name, actual)
        } finally {
            runCatching { if (owned(staging, stagingInode) || (!remote && stagingInode == null)) staging.delete() }
        }
    }

    private fun owned(file: File, inode: AndroidFolderAccess.Inode?): Boolean {
        if (inode == null) return false
        val current = AndroidFolderAccess.identity(file) ?: return false
        return inode.device == current.device && inode.inode == current.inode && OsConstants.S_ISREG(current.mode)
    }

    private fun publish(staging: File, folder: File, name: String, renameOnConflict: Boolean): File {
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val suffix = if (dot > 0) name.substring(dot) else ""
        for (index in 0..(if (renameOnConflict) 9999 else 0)) {
            val target = AndroidFolderAccess.child(folder, if (index == 0) name else "$stem ($index)$suffix")
            if (!target.createNewFile()) continue
            val reserved = AndroidFolderAccess.identity(target) ?: throw IOException("目标文件已移动")
            var published = false
            try {
                if (!isReservation(reserved, target)) throw IOException("目标文件已变化")
                AndroidFolderAccess.move(staging, target, replace = true)
                published = true
                return target
            } finally {
                if (!published) runCatching {
                    if (isReservation(reserved, target)) target.delete()
                }
            }
        }
        throw IOException("目标文件名称冲突：" + name)
    }

    private fun isReservation(reserved: AndroidFolderAccess.Identity, target: File): Boolean {
        val current = AndroidFolderAccess.identity(target) ?: return false
        return reserved.device == current.device && reserved.inode == current.inode &&
            OsConstants.S_ISREG(current.mode) && current.size == 0L
    }
}

internal fun streamBytes(input: InputStream, output: OutputStream, size: Long,
                         check: () -> Unit, progress: (Long) -> Unit, digest: MessageDigest? = null) {
    val buffer = ByteArray(minOf(256L * 1024, size.coerceAtLeast(1)).toInt())
    var sent = 0L
    while (sent < size) {
        check()
        val count = input.read(buffer, 0, minOf(size - sent, buffer.size.toLong()).toInt())
        if (count < 0) throw EOFException("连接中断，文件未传完")
        output.write(buffer, 0, count)
        digest?.update(buffer, 0, count)
        sent += count
        progress(sent)
    }
}
