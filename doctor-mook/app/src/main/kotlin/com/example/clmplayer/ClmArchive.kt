package com.example.clmplayer

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import local.bookdoctorc.ClmPlaybackKey
import local.bookdoctorc.LegacyClmPassphrase
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.util.Base64
import javax.crypto.AEADBadTagException

internal data class ClmTrack(val name: String, val entry: ClmEntry, val comments: JSONObject? = null, val xml: ClmEntry? = null)
internal class ClmArchive(val id: String, val title: String, val cover: ByteArray, val tracks: List<ClmTrack>, val container: ClmContainer) : Closeable {
    fun commentStream(track: ClmTrack): java.io.InputStream? {
        val xml = track.xml ?: return null
        val source = container.reader(xml)
        return object : java.io.InputStream() {
            private var pos = 0L
            private val one = ByteArray(1)
            override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                val n = source.readAt(pos, bytes, offset, length)
                if (n > 0) pos += n
                return n
            }
            override fun close() = source.close()
        }
    }
    override fun close() = container.close()
}
private class DocumentSource(private val afd: AssetFileDescriptor) : ClmSource {
    private val start = afd.startOffset
    override val size: Long
    init {
        try {
            Os.lseek(afd.fileDescriptor, 0, OsConstants.SEEK_CUR)
            size = if (afd.declaredLength >= 0) afd.declaredLength else afd.parcelFileDescriptor.statSize - start
            require(size > 0) { "文件长度不可用" }
        } catch (e: Exception) { afd.close(); throw IOException("此文件位置不支持直接随机读取，请选择手机本地存储中的 CLM", e) }
    }
    override fun readAt(position: Long, target: ByteArray, offset: Int, count: Int): Int =
        Os.pread(afd.fileDescriptor, target, offset, count, start + position)
    override fun close() = afd.close()
}
internal object ClmArchiveReader {
    private fun openContainer(context: Context, uri: Uri, cancellation: CancellationSignal): ClmContainer {
        cancellation.throwIfCanceled()
        var authFailure: IOException? = null
        val playbackKey = ClmPlaybackKey.read(context)
        if (playbackKey != null) {
            try {
                return openWithKey(context, uri, cancellation, playbackKey)
            } catch (failure: IOException) {
                if (failure.cause !is AEADBadTagException) throw failure
                authFailure = failure
            }
        }
        val legacy = LegacyClmPassphrase.read(context)?.toCharArray()
            ?: throw (authFailure ?: IOException("当前构建缺少CLM读取材料，请使用发布版"))
        return openWithKey(context, uri, cancellation, legacy)
    }

    private fun openWithKey(context: Context, uri: Uri, cancellation: CancellationSignal, key: CharArray): ClmContainer {
        try {
            val afd = context.contentResolver.openAssetFileDescriptor(uri, "r", cancellation)
                ?: throw IOException("无法读取CLM")
            return ClmContainer(DocumentSource(afd), key)
        } finally {
            key.fill('\u0000')
        }
    }

    private fun manifest(container: ClmContainer, cancellation: CancellationSignal): JSONObject {
        cancellation.throwIfCanceled()
        return parseManifest(container)
    }
    private fun parseManifest(container: ClmContainer): JSONObject {
        val value = JSONObject(container.manifest)
        require(value.getString("format") == "clm" && value.getInt("version") == container.version) { "CLM 目录版本错误" }
        return value
    }

    fun title(context: Context, uri: Uri, cancellation: CancellationSignal): String =
        openContainer(context, uri, cancellation).use { manifest(it, cancellation).optString("title") }

    fun read(context: Context, uri: Uri, cancellation: CancellationSignal): ClmArchive {
        val container = openContainer(context, uri, cancellation)
        try {
            return readEntries(container, cancellation::throwIfCanceled)
        } catch (e: Exception) { container.close(); throw e }
    }

    internal fun readEntries(container: ClmContainer, check: () -> Unit = {}): ClmArchive {
        check()
        val manifest = parseManifest(container)
        fun entry(json: JSONObject, ordinal: Int) = ClmEntry(
            json.getLong("offset"), json.getLong("length"),
            Base64.getDecoder().decode(json.getString("noncePrefix")), ordinal, json.getString("mime")
        )
        val cover = entry(manifest.getJSONObject("cover"), 0)
        require(cover.length in 1..8388608) { "封面大小无效" }
        val list = manifest.getJSONArray("tracks")
        require(list.length() in 1..100000) { "CLM 音轨数量无效" }
        val payloads = mutableListOf<ClmEntry>()
        val tracks = (0 until list.length()).map { i ->
            val value = list.getJSONObject(i)
            val dm = value.optJSONObject("danmaku")
            val xml = if (container.version == 3 && dm != null) {
                require(dm.getString("encoding") == "xml-entry" && !dm.has("data"))
                val part = entry(dm.getJSONObject("entry"), list.length() + 1 + payloads.size)
                require(part.mime == "application/xml" && part.length > 0L && part.length == dm.getLong("length"))
                payloads.add(part)
                part
            } else null
            ClmTrack(value.getString("name"), entry(value, i + 1), dm, xml)
        }
        check()
        container.validate(listOf(cover) + tracks.map { it.entry } + payloads)
        val bytes = ByteArray(cover.length.toInt())
        container.reader(cover).use { it.readAt(0, bytes, 0, bytes.size) }
        check()
        return ClmArchive(container.id, manifest.optString("title", "CLM 专辑"), bytes, tracks, container)
    }
}
