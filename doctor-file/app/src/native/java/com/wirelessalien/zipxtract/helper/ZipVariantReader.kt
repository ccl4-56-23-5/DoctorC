package com.wirelessalien.zipxtract.helper

import net.lingala.zip4j.crypto.AesCipherUtil
import net.lingala.zip4j.crypto.PBKDF2.MacBasedPRF
import net.lingala.zip4j.headers.HeaderReader
import net.lingala.zip4j.io.inputstream.ZipInputStream
import net.lingala.zip4j.model.FileHeader
import net.lingala.zip4j.model.Zip4jConfig
import net.lingala.zip4j.model.enums.EncryptionMethod
import net.lingala.zip4j.util.RawIO
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Read-only UA-signature ZIP variant. Zip4j reads the headers and decodes the entries. */
internal class ZipVariantReader private constructor(private val source: SignatureFile, private val check: () -> Unit) {
    private val raw = RawIO()
    private val directory = findDirectory()
    val headers: List<FileHeader>
    private var passwordSuffix: Int? = null

    init {
        val signatures = ArrayList<Long>(directory.count + 3)
        var at = directory.start
        repeat(directory.count) {
            check()
            if (at > directory.limit - 46 || signature(at) != CENTRAL) damaged()
            signatures += at
            source.seek(at + 28)
            val variableSize = raw.readShortLittleEndian(source) +
                raw.readShortLittleEndian(source) + raw.readShortLittleEndian(source)
            at += 46 + variableSize
            if (at > directory.limit) damaged()
        }
        signatures += directory.end
        signatures.addAll(directory.zip64Signatures)
        source.useSignatures(signatures, directory.end + 22)
        val model = HeaderReader().readAllHeaders(source, config)
        headers = model.centralDirectory?.fileHeaders.orEmpty()
        if (model.isSplitArchive || headers.size != directory.count ||
            headers.any { it.diskNumberStart != 0 || it.offsetLocalHeader < 0 ||
                it.offsetLocalHeader > directory.start - 30 || it.uncompressedSize < 0 || it.compressedSize < 0 }) damaged()
    }

    fun copy(header: FileHeader, password: String?, out: OutputStream) {
        val offset = header.offsetLocalHeader
        if (signature(offset) != LOCAL) damaged()
        source.seek(offset + 26)
        val data = offset + 30 + raw.readShortLittleEndian(source) + raw.readShortLittleEndian(source)
        val compressedSize = header.compressedSize
        if (data > directory.start || compressedSize > directory.start - data) damaged()
        val key = if (header.isEncrypted) {
            if (header.encryptionMethod != EncryptionMethod.AES) throw IOException("此DZIP加密方式暂不支持")
            if (password == null) throw IOException("请输入压缩包密码")
            findPassword(header, data, password)
        } else null

        source.seek(offset + 2)
        try {
            ZipInputStream(EntryInput(source, data + compressedSize), key, config).use { input ->
                val local = input.getNextEntry(header, false) ?: damaged()
                if (local.fileName != header.fileName || local.isEncrypted != header.isEncrypted ||
                    local.compressionMethod != header.compressionMethod ||
                    local.aesExtraDataRecord?.aesKeyStrength != header.aesExtraDataRecord?.aesKeyStrength ||
                    local.aesExtraDataRecord?.compressionMethod != header.aesExtraDataRecord?.compressionMethod ||
                    local.aesExtraDataRecord?.aesVersion != header.aesExtraDataRecord?.aesVersion) damaged()
                val buffer = ByteArray(BUFFER_SIZE)
                var remaining = header.uncompressedSize
                while (true) {
                    check()
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > remaining) damaged()
                    out.write(buffer, 0, count)
                    remaining -= count
                }
                if (remaining != 0L) damaged()
            }
        } finally { key?.fill('\u0000') }
    }

    private data class PasswordMatch(val suffix: Int, val mac: MacBasedPRF)

    private fun findPassword(header: FileHeader, data: Long, password: String): CharArray {
        val strength = header.aesExtraDataRecord?.aesKeyStrength ?: damaged()
        val salt = ByteArray(strength.saltLength)
        val verifier = ByteArray(2)
        val authentication = ByteArray(10)
        var remaining = header.compressedSize - salt.size - verifier.size - authentication.size
        if (remaining < 0) damaged()
        source.seek(data)
        source.readFully(salt)
        source.readFully(verifier)
        val ciphertext = source.filePointer
        // Zip4j's legacy password mode maps each char to a byte. Encode the user's text once,
        // then pass those UTF-8 bytes followed by the raw format byte without re-encoding.
        val bytes = password.toByteArray(Charsets.UTF_8)
        val key = CharArray(bytes.size + 1) { if (it < bytes.size) (bytes[it].toInt() and 255).toChar() else '\u0000' }
        bytes.fill(0)
        fun match(suffix: Int): PasswordMatch? {
            check()
            key[key.lastIndex] = suffix.toChar()
            val derived = AesCipherUtil.derivePasswordBasedKey(salt, key, strength, false)
            return try {
                if (MessageDigest.isEqual(verifier, AesCipherUtil.derivePasswordVerifier(derived, strength)))
                    PasswordMatch(suffix, AesCipherUtil.getMacBasedPRF(derived, strength)) else null
            } finally { derived.fill(0) }
        }
        try {
            val cached = passwordSuffix?.let(::match)
            val matches = if (cached != null) listOf(cached) else (1..255).mapNotNull(::match)
            if (matches.isEmpty()) throw IOException("压缩包密码错误")
            val suffix = if (matches.size == 1) matches.single().suffix else {
                // Resolve a collision in the two-byte verifier with the entry's full MAC.
                source.seek(ciphertext)
                val buffer = ByteArray(BUFFER_SIZE)
                while (remaining > 0) {
                    check()
                    val read = minOf(buffer.size.toLong(), remaining).toInt()
                    source.readFully(buffer, 0, read)
                    matches.forEach { it.mac.update(buffer, 0, read) }
                    remaining -= read
                }
                source.readFully(authentication)
                matches.singleOrNull {
                    MessageDigest.isEqual(authentication, it.mac.doFinal().copyOf(authentication.size))
                }?.suffix ?: throw IOException("压缩包密码错误或加密数据校验失败")
            }
            passwordSuffix = suffix
            key[key.lastIndex] = suffix.toChar()
            return key
        } catch (error: Exception) {
            key.fill('\u0000')
            throw error
        }
    }

    private data class Directory(
        val start: Long, val limit: Long, val count: Int, val end: Long,
        val zip64Signatures: List<Long> = emptyList()
    )

    private fun findDirectory(): Directory {
        val length = source.length()
        val tail = ByteArray(minOf(length, 22L + 65535 + 64).toInt())
        val start = length - tail.size
        source.seek(start)
        source.readFully(tail)
        for (index in tail.size - 22 downTo 0) {
            if (raw.readIntLittleEndian(tail, index) != END) continue
            val end = start + index
            val commentSize = raw.readShortLittleEndian(tail, index + 20)
            if (length - end - 22 - commentSize !in 0L..64L) continue
            if (raw.readShortLittleEndian(tail, index + 4) != 0 ||
                raw.readShortLittleEndian(tail, index + 6) != 0) continue
            val count = raw.readShortLittleEndian(tail, index + 10)
            if (count != raw.readShortLittleEndian(tail, index + 8)) continue
            val offset = raw.readIntLittleEndian(tail, index + 16).toLong() and 0xffffffffL
            val size = raw.readIntLittleEndian(tail, index + 12).toLong() and 0xffffffffL
            val locator = if (end >= 20) signature(end - 20) else 0
            if (locator == ZIP64_LOCATOR_UA || locator == ZIP64_LOCATOR_PK) return readZip64(end, locator)
            if (offset == 0xffffffffL || size == 0xffffffffL) continue
            if (validDirectory(offset, size, count.toLong(), end)) return Directory(offset, end, count, end)
        }
        damaged()
    }

    private fun readZip64(end: Long, locator: Int): Directory {
        val locatorOffset = end - 20
        source.seek(locatorOffset + 4)
        if (raw.readIntLittleEndian(source) != 0) damaged()
        val record = raw.readLongLittleEndian(source)
        if (raw.readIntLittleEndian(source) != 1 || record < 0 || record > locatorOffset - 56) damaged()
        val recordSignature = signature(record)
        if (recordSignature != ZIP64_END_UA && recordSignature != ZIP64_END_PK) damaged()
        val recordSize = raw.readLongLittleEndian(source)
        if (recordSize < 44 || recordSize != locatorOffset - record - 12) damaged()
        source.seek(record + 16)
        if (raw.readIntLittleEndian(source) != 0 || raw.readIntLittleEndian(source) != 0) damaged()
        val diskCount = raw.readLongLittleEndian(source)
        val count = raw.readLongLittleEndian(source)
        val size = raw.readLongLittleEndian(source)
        val offset = raw.readLongLittleEndian(source)
        if (count != diskCount || !validDirectory(offset, size, count, record)) damaged()
        val signatures = listOfNotNull(record.takeIf { recordSignature == ZIP64_END_UA },
            locatorOffset.takeIf { locator == ZIP64_LOCATOR_UA })
        return Directory(offset, record, count.toInt(), end, signatures)
    }

    private fun validDirectory(offset: Long, size: Long, count: Long, limit: Long): Boolean =
        offset in 0..limit && size == limit - offset && count in 0..minOf(MAX_ENTRIES, size / 46) &&
            (if (count == 0L) size == 0L else signature(offset) == CENTRAL)

    private fun signature(at: Long): Int {
        source.seek(at)
        return raw.readIntLittleEndian(source)
    }

    private class SignatureFile(file: File) : RandomAccessFile(file, "r") {
        private var positions = LongArray(0)
        private var logicalLength: Long? = null

        fun useSignatures(offsets: List<Long>, length: Long) {
            positions = offsets.sorted().toLongArray()
            logicalLength = length
        }

        override fun length(): Long = logicalLength ?: super.length()

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val start = filePointer
            val read = super.read(buffer, offset, length)
            if (read <= 0 || positions.isEmpty()) return read
            var index = positions.binarySearch(start - 1).let { if (it < 0) -it - 1 else it }
            while (index < positions.size && positions[index] < start + read) {
                val position = (positions[index] - start).toInt()
                if (position >= 0) buffer[offset + position] = 'P'.code.toByte()
                if (position + 1 < read) buffer[offset + position + 1] = 'K'.code.toByte()
                index++
            }
            return read
        }
    }

    private class EntryInput(private val file: RandomAccessFile, private val end: Long) : InputStream() {
        private var prefixRemaining = 2
        private val single = ByteArray(1)

        override fun read(): Int = if (read(single, 0, 1) == -1) -1 else single[0].toInt() and 255

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            var copied = 0
            while (copied < length && prefixRemaining > 0) {
                buffer[offset + copied++] = (if (prefixRemaining-- == 2) 'P' else 'K').code.toByte()
            }
            val count = minOf((length - copied).toLong(), end - file.filePointer).toInt()
            if (count <= 0) return if (copied == 0) -1 else copied
            file.readFully(buffer, offset + copied, count)
            return copied + count
        }
    }

    companion object {
        private const val LOCAL = 0x04034155
        private const val CENTRAL = 0x02014155
        private const val END = 0x06054155
        private const val ZIP64_END_UA = 0x06064155
        private const val ZIP64_END_PK = 0x06064b50
        private const val ZIP64_LOCATOR_UA = 0x07064155
        private const val ZIP64_LOCATOR_PK = 0x07064b50
        private const val MAX_ENTRIES = 100_000L
        private const val BUFFER_SIZE = 65_536
        private val config = Zip4jConfig(Charsets.UTF_8, BUFFER_SIZE, false)

        fun matches(file: File): Boolean = RandomAccessFile(file, "r").use {
            if (it.length() < 4) false else RawIO().readIntLittleEndian(it).let { magic -> magic == LOCAL || magic == END }
        }

        fun <T> read(file: File, check: () -> Unit, action: (ZipVariantReader) -> T): T =
            SignatureFile(file).use { action(ZipVariantReader(it, check)) }

        private fun damaged(): Nothing = throw IOException("DZIP结构无效、条目过多或分卷不完整")
    }
}
