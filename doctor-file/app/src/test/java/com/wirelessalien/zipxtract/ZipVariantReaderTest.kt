package com.wirelessalien.zipxtract

import com.wirelessalien.zipxtract.helper.ZipVariantReader
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipVariantReaderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun publishedAesSampleUsesKnownPasswordAndVerifiesItsPayload() {
        // Small AES interoperability fixture.
        val fixture = """
            5541 0304 3300 0908 6300 0000 0000 0000
            0000 0000 0000 0b00 0000 0800 0b00 7465
            7374 2e74 7874 0199 0700 0100 4145 0308
            008f 7330 97a0 b4c0 7a21 5788 22c1 a6f6
            8b19 ef96 3038 8dac 879d f34f 6969 7856
            366c de4c a894 1998 4914 5541 0708 fed1
            887a 2900 0000 0b00 0000 5541 0102 3303
            3300 0908 6300 0000 0000 fed1 887a 2900
            0000 0b00 0000 0800 3300 0000 0000 0000
            8000 b081 0000 0000 7465 7374 2e74 7874
            0199 0700 0100 4145 0308 0051 1a24 0017
            0020 0077 df26 3f49 1233 56d2 8a4a 8715
            d25b f5b9 80be eeb5 03ca b46e a61a c9f3
            320e da55 4105 0600 0000 0001 0001 0069
            0000 006a 0000 0000 00c1 76ec 436f 1bfb
            ed8a fe2b bece 534c 916b e11d 724b 0139
            8985 d6c3 cc23 2023 e402 01b0 be3c 99af
            a5d5 2ee7 6ed6 c541 019a 45b6 5b65 6ded
            2e11 e56b 0ed7 ffdd 5c
        """.filterNot(Char::isWhitespace).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val file = temp.newFile("known.dzip").apply { writeBytes(fixture) }
        ZipVariantReader.read(file, {}) { archive ->
            val header = archive.headers.single()
            assertEquals("test.txt", header.fileName)
            assertThrows(IOException::class.java) { archive.copy(header, "wrong", ByteArrayOutputStream()) }
            val output = ByteArrayOutputStream()
            archive.copy(header, "123456789", output)
            assertEquals("hello,world", output.toString("UTF-8"))
        }
        fixture[0x57] = (fixture[0x57].toInt() xor 1).toByte()
        file.writeBytes(fixture)
        ZipVariantReader.read(file, {}) { archive ->
            assertThrows(IOException::class.java) { archive.copy(archive.headers.single(), "123456789", ByteArrayOutputStream()) }
        }
    }

    @Test fun emptyArchiveAndZip64DirectoryUseTheCorrectRecordOffsets() {
        val empty = temp.newFile("empty.dzip").apply {
            writeBytes(byteArrayOf(0x55, 0x41, 5, 6) + ByteArray(18 + 64))
        }
        ZipVariantReader.read(empty, {}) { assertTrue(it.headers.isEmpty()) }

        val payload = ByteArray(180_000).also { java.util.Random(472).nextBytes(it) }
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            zip.putNextEntry(ZipEntry("资料/文件.txt"))
            zip.write(payload)
            zip.closeEntry()
        }
        val zip = buffer.toByteArray()
        val endAt = zip.size - 22
        val end = ByteBuffer.wrap(zip, endAt, 22).slice().order(ByteOrder.LITTLE_ENDIAN)
        val size = end.getInt(12)
        val offset = end.getInt(16)
        for (record in listOf(0, offset, endAt)) { zip[record] = 0x55; zip[record + 1] = 0x41 }
        val zip64 = ByteBuffer.allocate(76).order(ByteOrder.LITTLE_ENDIAN)
        zip64.putInt(0x06064155).putLong(44).putShort(45).putShort(45).putInt(0).putInt(0)
            .putLong(1).putLong(1).putLong(size.toLong()).putLong(offset.toLong())
            .putInt(0x07064155).putInt(0).putLong(endAt.toLong()).putInt(1)
        end.putInt(12, -1).putInt(16, -1)
        val file = temp.newFile("zip64.dzip").apply {
            writeBytes(zip.copyOfRange(0, endAt) + zip64.array() + zip.copyOfRange(endAt, zip.size) + ByteArray(64))
        }
        ZipVariantReader.read(file, {}) { archive ->
            val header = archive.headers.single()
            assertEquals("资料/文件.txt", header.fileName)
            val output = ByteArrayOutputStream()
            archive.copy(header, null, output)
            assertArrayEquals(payload, output.toByteArray())
        }
    }
}
