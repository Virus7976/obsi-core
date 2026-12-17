package app.obsi.core.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Locks passwords and keys before they go to a file. The lock key lives in the phone's key safe
 * (Android Keystore) and never leaves this phone, so a copied file shows no password.
 *
 * Old files with plain text still read. A locked value that cannot be opened (the app's data came
 * from another phone) reads as empty, so you type that password again.
 */
object Secrets {
    private const val ALIAS = "obsi-secrets"
    private const val TAG = "sealed1:"

    fun seal(plain: String): String {
        if (plain.isEmpty() || plain.startsWith(TAG)) return plain
        return runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            TAG + Base64.getEncoder().encodeToString(c.iv + c.doFinal(plain.toByteArray()))
        }.getOrDefault(plain) // No key safe (unit tests): stays as it was.
    }

    fun open(text: String): String {
        if (!text.startsWith(TAG)) return text
        return runCatching {
            val all = Base64.getDecoder().decode(text.removePrefix(TAG))
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
            String(c.doFinal(all, 12, all.size - 12))
        }.getOrDefault("")
    }

    fun isSealed(text: String) = text.startsWith(TAG)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return g.generateKey()
    }
}
