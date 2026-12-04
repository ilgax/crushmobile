package dev.ilgax.crushmobile.transport

import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.KeyPair

/** What [ImportedKeys.inspect] learned about a private key file. */
public class ImportedKeyInfo(
    /** `ssh-ed25519`, `ssh-rsa`, `ecdsa-sha2-nistp256`, ... */
    public val algorithm: String,
    public val encrypted: Boolean,
    /** `SHA256:...` of the public key; known without the passphrase. */
    public val fingerprint: String,
)

/** The file is not a private key JSch understands, or the passphrase is missing or wrong. */
public class InvalidKeyException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Validation of user-imported OpenSSH / PEM private keys before they are stored. */
public object ImportedKeys {
    /**
     * Parses [privateKey] and, when it is encrypted, checks [passphrase] against it.
     * @throws InvalidKeyException not a key, or encrypted and the passphrase is missing or wrong
     */
    public fun inspect(privateKey: ByteArray, passphrase: ByteArray? = null): ImportedKeyInfo {
        val kp = try {
            KeyPair.load(JSch(), privateKey, null)
        } catch (e: JSchException) {
            throw InvalidKeyException("Not a supported private key (${e.message})", e)
        } ?: throw InvalidKeyException("Not a supported private key")
        try {
            val encrypted = kp.isEncrypted
            if (encrypted) {
                if (passphrase == null || passphrase.isEmpty()) throw InvalidKeyException("The key is encrypted: enter its passphrase")
                if (!kp.decrypt(passphrase)) throw InvalidKeyException("Wrong passphrase")
            }
            val blob = kp.publicKeyBlob ?: throw InvalidKeyException("Cannot read the public key")
            return ImportedKeyInfo(algorithmOf(blob), encrypted, PresentedHostKey.fingerprintSha256(blob))
        } finally {
            kp.dispose()
        }
    }

    private fun algorithmOf(blob: ByteArray): String {
        if (blob.size < 4) return "unknown"
        val len = ((blob[0].toInt() and 0xff) shl 24) or ((blob[1].toInt() and 0xff) shl 16) or
            ((blob[2].toInt() and 0xff) shl 8) or (blob[3].toInt() and 0xff)
        return if (len in 1..(blob.size - 4)) String(blob, 4, len) else "unknown"
    }
}
