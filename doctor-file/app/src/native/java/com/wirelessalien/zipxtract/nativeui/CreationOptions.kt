package com.wirelessalien.zipxtract.nativeui
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class CreationOptions(val format:String="7Z",val passwordEnabled:Boolean=false,
    val password:String="",val split:Boolean=false,val splitMb:Long=64,val delete:Boolean=false){
    companion object {
        fun sourceDirectory(paths:List<String>):File=File(paths.first()).absoluteFile.parentFile
            ?:throw IllegalArgumentException("没有源目录")

        private const val PREFS = "native_creation_options"
        private const val KEY = "filedoctor.archive.creation"
        private const val IV_SIZE = 12
        private val formats = setOf("7Z", "ZIP", "TAR_ONLY", "gz", "xz", "bzip2", "lzma", "zstd")

        fun defaultFormat(context: Context): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("format", "7Z")?.takeIf { it in formats } ?: "7Z"

        fun load(context: Context): CreationOptions {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val password = runCatching {
                val bytes = passwordFile(context).readFully()
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, bytes.copyOfRange(0, IV_SIZE)))
                val plain = cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE)
                try { plain.toString(Charsets.UTF_8) } finally { plain.fill(0) }
            }.getOrDefault("")
            return CreationOptions(
                format = defaultFormat(context),
                passwordEnabled = prefs.getBoolean("use_password", false),
                password = password,
                split = prefs.getBoolean("split", false),
                splitMb = prefs.getLong("split_mb", 64).coerceIn(1, 1048576),
                delete = prefs.getBoolean("delete_verified", false)
            )
        }

        fun save(context: Context, before: CreationOptions, after: CreationOptions) {
            if (before == after) return
            if (before.password != after.password) {
                val file = passwordFile(context)
                if (after.password.isEmpty()) {
                    file.delete()
                } else {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
                    check(cipher.iv.size == IV_SIZE)
                    val plain = after.password.toByteArray(Charsets.UTF_8)
                    val encrypted = try { cipher.doFinal(plain) } finally { plain.fill(0) }
                    val output = file.startWrite()
                    try {
                        output.write(cipher.iv)
                        output.write(encrypted)
                        file.finishWrite(output)
                    } catch (error: Exception) {
                        file.failWrite(output)
                        throw error
                    }
                }
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("format", after.format)
                .putBoolean("use_password", after.passwordEnabled)
                .putBoolean("split", after.split)
                .putLong("split_mb", after.splitMb)
                .putBoolean("delete_verified", after.delete)
                .apply()
        }

        private fun passwordFile(context: Context): AtomicFile =
            AtomicFile(File(context.noBackupFilesDir, "archive-creation-password"))

        fun retireLegacyOptions(context: Context) {
            context.getSharedPreferences("native_creation_secure", Context.MODE_PRIVATE).edit().clear().apply()
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("sevenzip.creation.password.v1") }
        }

        private fun key(create: Boolean): SecretKey {
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (keys.getKey(KEY, null) as? SecretKey)?.let { return it }
            check(create) { "Archive password key is unavailable" }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build())
            }.generateKey()
        }
    }
}
