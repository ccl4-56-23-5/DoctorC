package local.bookdoctorc

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object LegacyClmPassphrase {
    private const val ALIAS = "mook.clm.passphrase.v1"
    private const val IV_SIZE = 12

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "clm-passphrase"))
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    // Upgrades can still read files opened with an earlier, locally saved credential.
    fun read(context: Context): String? = runCatching {
        val data = file(context).readFully()
        val key = keys().getKey(ALIAS, null) as? SecretKey ?: return null
        require(data.size > IV_SIZE + 16)
        val cipher = cipher()
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, IV_SIZE))
        val value = cipher.doFinal(data, IV_SIZE, data.size - IV_SIZE)
        try { value.toString(Charsets.UTF_8) } finally { value.fill(0) }
    }.getOrNull()
}
