package local.bookdoctorc

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal object MigrationBytes {
    fun save(resolver: android.content.ContentResolver, file: java.io.File, uri: android.net.Uri) {
        val size = file.length()
        val expected = checkNotNull(resolver.openOutputStream(uri, "wt")) { "无法打开保存位置" }.use { out ->
            file.inputStream().use { copy(it, out, size) }
        }
        val actual = checkNotNull(resolver.openInputStream(uri)) { "无法读取已保存的文件" }.use {
            copy(it, null, size)
        }
        check(actual == expected) { "保存的迁移文件校验失败" }
    }

    fun copy(input: InputStream, output: OutputStream?, size: Long): String {
        val (count, hash) = stream(input, output, size)
        require(count == size) { "文件内容不完整" }
        return hash
    }

    fun stream(input: InputStream, output: OutputStream?, size: Long = Long.MAX_VALUE): Pair<Long, String> {
        val buffer = ByteArray(128 * 1024)
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        while (true) {
            if (Thread.currentThread().isInterrupted) error("恢复已停止")
            val n = input.read(buffer)
            if (n < 0) break
            require(n <= size - count) { "文件超过声明大小" }
            digest.update(buffer, 0, n)
            output?.write(buffer, 0, n)
            count += n
        }
        return count to digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
