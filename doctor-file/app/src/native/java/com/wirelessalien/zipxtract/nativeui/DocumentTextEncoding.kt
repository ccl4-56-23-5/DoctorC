package com.wirelessalien.zipxtract.nativeui

import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset

/** BOMs and UTF-8 take precedence over the legacy Chinese code page. */
internal object DocumentTextEncoding {
    fun guess(file: File): String? {
        val sample = AndroidFolderAccess.input(file).use { source ->
            val bytes = ByteArray(8192)
            val count = source.read(bytes).coerceAtLeast(0)
            bytes.copyOf(count)
        }
        val first = sample.firstOrNull()?.toInt()?.and(255)
        val second = sample.getOrNull(1)?.toInt()?.and(255)
        if (first == 0xff && second == 0xfe || first == 0xfe && second == 0xff) return null
        if (sample.size >= 6) {
            val pairs = sample.size / 2
            var evenZeros = 0
            var oddZeros = 0
            for (i in 0 until pairs) {
                if (sample[i * 2] == 0.toByte()) evenZeros++
                if (sample[i * 2 + 1] == 0.toByte()) oddZeros++
            }
            if (oddZeros > pairs / 2 && evenZeros < pairs / 5) return "utf-16le"
            if (evenZeros > pairs / 2 && oddZeros < pairs / 5) return "utf-16be"
        }
        if (decode(sample, Charsets.UTF_8) != null) return null
        val gb = decode(sample, Charset.forName("GB18030"))
        if (gb != null && gb.any { it in '\u3400'..'\u9fff' }) return "gb18030"
        return "windows-1252"
    }

    private fun decode(bytes: ByteArray, charset: Charset): CharBuffer? {
        val output = CharBuffer.allocate(bytes.size)
        val result = charset.newDecoder().decode(ByteBuffer.wrap(bytes), output, false)
        return if (result.isError) null else output.flip() as CharBuffer
    }
}
