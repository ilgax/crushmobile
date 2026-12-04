package dev.ilgax.crushmobile.transport

import com.jcraft.jsch.Identity
import java.io.ByteArrayOutputStream
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.util.Base64

/**
 * A JSch [Identity] for an ECDSA P-256 key held behind the JCA, signing with
 * `SHA256withECDSA`. On Android the [PrivateKey] is an Android Keystore handle, so the key
 * material never enters the app process and cannot be exported; in tests it is a plain
 * software key. Wire formats follow RFC 5656 (`ecdsa-sha2-nistp256`).
 */
public class EcdsaIdentity(
    private val name: String,
    private val privateKey: PrivateKey,
    publicKey: ECPublicKey,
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
        val der = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(data)
            sign()
        }
        val (r, s) = parseDerSignature(der)
        val inner = ByteArrayOutputStream().apply { writeString(r); writeString(s) }.toByteArray()
        return ByteArrayOutputStream().apply { writeString(ALGORITHM.toByteArray()); writeString(inner) }.toByteArray()
    }

    public companion object {
        public const val ALGORITHM: String = "ecdsa-sha2-nistp256"

        /** `string "ecdsa-sha2-nistp256", string "nistp256", string Q` (uncompressed point). */
        public fun publicKeyBlob(key: ECPublicKey): ByteArray {
            require(key.params.curve.field.fieldSize == 256) { "only P-256 keys are supported" }
            val x = unsigned(key.w.affineX.toByteArray(), 32)
            val y = unsigned(key.w.affineY.toByteArray(), 32)
            val point = byteArrayOf(0x04) + x + y
            return ByteArrayOutputStream().apply {
                writeString(ALGORITHM.toByteArray()); writeString("nistp256".toByteArray()); writeString(point)
            }.toByteArray()
        }

        /** The key as an `authorized_keys` / `.pub` line: `ecdsa-sha2-nistp256 <base64> <comment>`. */
        public fun openSshPublicKey(key: ECPublicKey, comment: String = ""): String =
            "$ALGORITHM ${Base64.getEncoder().encodeToString(publicKeyBlob(key))}" + if (comment.isEmpty()) "" else " $comment"

        /** `SHA256:...` fingerprint of the key, as `ssh-keygen -l` prints it. */
        public fun fingerprint(key: ECPublicKey): String = PresentedHostKey.fingerprintSha256(publicKeyBlob(key))

        private fun unsigned(b: ByteArray, size: Int): ByteArray {
            val stripped = if (b.size > size && b[0] == 0.toByte()) b.copyOfRange(b.size - size, b.size) else b
            return ByteArray(size - stripped.size) + stripped
        }

        /** Splits a DER `SEQUENCE { INTEGER r, INTEGER s }`; the integers are already valid SSH mpints. */
        internal fun parseDerSignature(der: ByteArray): Pair<ByteArray, ByteArray> {
            var i = 0
            fun len(): Int {
                var l = der[i++].toInt() and 0xff
                if (l and 0x80 != 0) {
                    val n = l and 0x7f
                    l = 0
                    repeat(n) { l = (l shl 8) or (der[i++].toInt() and 0xff) }
                }
                return l
            }
            require(der[i++] == 0x30.toByte()) { "not a DER signature" }
            len()
            fun int(): ByteArray {
                require(der[i++] == 0x02.toByte()) { "not a DER integer" }
                val l = len()
                return der.copyOfRange(i, i + l).also { i += l }
            }
            return int() to int()
        }

        private fun ByteArrayOutputStream.writeString(b: ByteArray) {
            write(b.size ushr 24); write(b.size ushr 16); write(b.size ushr 8); write(b.size)
            write(b)
        }
    }
}
