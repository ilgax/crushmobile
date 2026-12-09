package dev.ilgax.crushmobile.transport

import com.jcraft.jsch.Identity
import java.io.ByteArrayOutputStream
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.util.Base64

/**
 * A JSch [Identity] for an Ed25519 key held behind the JCA, signing with `Ed25519`. On Android
 * the [PrivateKey] is an Android Keystore handle (Android 13+), so the key material never enters
 * the app process; in tests it is a plain software key. Wire formats follow RFC 8709
 * (`ssh-ed25519`).
 */
public class Ed25519Identity(
    private val name: String,
    private val privateKey: PrivateKey,
    publicKey: PublicKey,
) : Identity {
    private val blob: ByteArray = publicKeyBlob(publicKey)

    override fun setPassphrase(passphrase: ByteArray?): Boolean = true
    override fun getPublicKeyBlob(): ByteArray = blob.copyOf()
    override fun getAlgName(): String = ALGORITHM
    override fun getName(): String = name
    override fun isEncrypted(): Boolean = false
    override fun decrypt(): Boolean = true
    override fun clear() {}

    override fun getSignature(data: ByteArray): ByteArray {
        val sig = Signature.getInstance("Ed25519").run {
            initSign(privateKey)
            update(data)
            sign()
        }
        check(sig.size == 64) { "unexpected Ed25519 signature length ${sig.size}" }
        return ByteArrayOutputStream().apply { writeString(ALGORITHM.toByteArray()); writeString(sig) }.toByteArray()
    }

    public companion object {
        public const val ALGORITHM: String = "ssh-ed25519"

        // X.509 SubjectPublicKeyInfo for Ed25519: 12-byte header (OID 1.3.101.112), then the 32-byte key.
        private val SPKI_PREFIX = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)

        /** `string "ssh-ed25519", string key` (32 raw bytes). */
        public fun publicKeyBlob(key: PublicKey): ByteArray {
            val enc = requireNotNull(key.encoded) { "public key has no encoded form" }
            require(enc.size == SPKI_PREFIX.size + 32 && enc.copyOfRange(0, SPKI_PREFIX.size).contentEquals(SPKI_PREFIX)) {
                "not an Ed25519 public key"
            }
            return ByteArrayOutputStream().apply {
                writeString(ALGORITHM.toByteArray()); writeString(enc.copyOfRange(SPKI_PREFIX.size, enc.size))
            }.toByteArray()
        }

        /** The key as an `authorized_keys` / `.pub` line: `ssh-ed25519 <base64> <comment>`. */
        public fun openSshPublicKey(key: PublicKey, comment: String = ""): String =
            "$ALGORITHM ${Base64.getEncoder().encodeToString(publicKeyBlob(key))}" + if (comment.isEmpty()) "" else " $comment"

        /** `SHA256:...` fingerprint of the key, as `ssh-keygen -l` prints it. */
        public fun fingerprint(key: PublicKey): String = PresentedHostKey.fingerprintSha256(publicKeyBlob(key))
    }
}
