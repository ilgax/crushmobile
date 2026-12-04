package dev.ilgax.crushmobile.data

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM sealing of small secrets. The key comes from [key] (an Android Keystore key in the
 * app, so it never leaves the secure hardware; a plain key in tests). Output is `iv || ciphertext`;
 * [aad] binds a blob to its purpose so files cannot be swapped.
 */
public class AesGcmCipher(private val key: () -> SecretKey) {
    private val random = SecureRandom()

    public fun encrypt(plain: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
        c.updateAAD(aad)
        return iv + c.doFinal(plain)
    }

    /** @throws java.security.GeneralSecurityException if the blob was tampered with or [aad] differs */
    public fun decrypt(blob: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        require(blob.size > IV_BYTES) { "ciphertext too short" }
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, blob.copyOfRange(0, IV_BYTES)))
        c.updateAAD(aad)
        return c.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
    }

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
