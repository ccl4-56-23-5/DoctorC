package local.bookdoctorc

import android.content.Context
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object ClmPlaybackKey {
    private const val ASSET = "mook_clm_playback.bin"
    private const val VERSION = 1
    private const val KEY_SIZE = 32
    private const val NONCE_SIZE = 12
    private const val TAG_SIZE = 16
    private const val NONCE_OFFSET = 1 + KEY_SIZE
    private const val CIPHERTEXT_OFFSET = NONCE_OFFSET + NONCE_SIZE

    fun read(context: Context): CharArray? = try {
        val material = context.assets.open(ASSET).use { it.readBytes() }
        try { decrypt(material) } finally { material.fill(0) }
    } catch (_: FileNotFoundException) {
        null
    }

    internal fun decrypt(material: ByteArray): CharArray {
        if (material.size <= CIPHERTEXT_OFFSET + TAG_SIZE || material[0].toInt() != VERSION) {
            throw IOException("CLM读取材料无效")
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = SecretKeySpec(material, 1, KEY_SIZE, "AES")
        val nonce = GCMParameterSpec(TAG_SIZE * Byte.SIZE_BITS, material, NONCE_OFFSET, NONCE_SIZE)
        cipher.init(Cipher.DECRYPT_MODE, key, nonce)
        cipher.updateAAD(material, 0, 1)
        val plain = cipher.doFinal(material, CIPHERTEXT_OFFSET, material.size - CIPHERTEXT_OFFSET)
        try {
            val decoded = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plain))
            return CharArray(decoded.remaining()).also {
                decoded.get(it)
                if (decoded.hasArray()) decoded.array().fill('\u0000')
            }
        } finally {
            plain.fill(0)
        }
    }
}
