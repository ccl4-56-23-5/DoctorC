package local.bookdoctorc

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class MusicMoveTest {
    private val audio = ByteArray(350013) { (it * 19).toByte() }

    @Test fun multipleBuffersPreserveContent() {
        val output = ByteArrayOutputStream()
        val hash = MusicMove.digest(audio.inputStream(), output)
        assertArrayEquals(audio, output.toByteArray())
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(audio), hash)
    }

    @Test fun truncatedOrChangedReadbackFails() {
        val hash = MusicMove.digest(audio.inputStream(), null)
        assertFalse(hash.contentEquals(MusicMove.digest(audio.copyOf(audio.size - 1).inputStream(), null)))
        audio[147012]++
        assertFalse(hash.contentEquals(MusicMove.digest(audio.inputStream(), null)))
    }

    @Test(expected = IOException::class) fun fullDestinationCannotReturnSuccess() {
        MusicMove.digest(audio.inputStream(), object : OutputStream() {
            override fun write(value: Int) { throw IOException("No space left") }
        })
    }
}
