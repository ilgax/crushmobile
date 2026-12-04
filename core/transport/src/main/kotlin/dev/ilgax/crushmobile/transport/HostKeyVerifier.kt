package dev.ilgax.crushmobile.transport

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

/** What the server presented during the SSH handshake. */
public class PresentedHostKey(
    /** As OpenSSH writes it in known_hosts: `host`, or `[host]:port` for non-22 ports. */
    public val hostSpec: String,
    /** e.g. `ssh-ed25519`. */
    public val keyType: String,
    /** Raw public-key blob (the base64 payload of an authorized_keys line). */
    public val keyBlob: ByteArray,
) {
    /** `SHA256:<base64 no padding>`, the format `ssh-keygen -l` prints. */
    public val fingerprintSha256: String
        get() = fingerprintSha256(keyBlob)

    /** Host part of [hostSpec] (brackets removed). */
    public val host: String
        get() = if (hostSpec.startsWith("[") && hostSpec.contains("]:")) hostSpec.substring(1, hostSpec.lastIndexOf("]:")) else hostSpec

    /** Port part of [hostSpec] (22 when it has none). */
    public val port: Int
        get() = if (hostSpec.startsWith("[") && hostSpec.contains("]:")) {
            hostSpec.substring(hostSpec.lastIndexOf("]:") + 2).toIntOrNull() ?: 22
        } else 22

    public companion object {
        /** `SHA256:<base64 no padding>` of a raw public-key blob, like OpenSSH. */
        public fun fingerprintSha256(blob: ByteArray): String = "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))
    }
}

/**
 * Decides whether to trust a server's host key. Called on the connecting
 * thread; implementations that prompt the user must bridge to the UI
 * themselves (and fail closed on timeout). Returning false rejects the key; an
 * implementation may instead throw an [IOException] subclass (e.g.
 * [HostKeyChangedException]), which [SshTransport] rethrows unchanged.
 */
public fun interface HostKeyVerifier {
    public fun verify(key: PresentedHostKey): Boolean
}

/** Trusts every key. Tests only. */
public object AcceptAnyHostKeyVerifier : HostKeyVerifier {
    override fun verify(key: PresentedHostKey): Boolean = true
}

/**
 * Strict verification against OpenSSH `known_hosts` content: unknown hosts and
 * changed keys are both rejected (no trust-on-first-use).
 */
public class KnownHostsVerifier(knownHosts: String) : HostKeyVerifier {
    private val repo: HostKeyRepository = JSch().apply {
        setKnownHosts(ByteArrayInputStream(knownHosts.toByteArray()))
    }.hostKeyRepository

    override fun verify(key: PresentedHostKey): Boolean =
        repo.check(key.hostSpec, key.keyBlob) == HostKeyRepository.OK
}

/** Adapts a [HostKeyVerifier] to JSch's repository SPI. */
internal class VerifierRepository(private val verifier: HostKeyVerifier) : HostKeyRepository {
    /** Why verification failed, when the verifier threw; JSch would only report a generic error. */
    @Volatile var failure: IOException? = null
        private set

    override fun check(host: String, key: ByteArray): Int {
        val presented = PresentedHostKey(host, blobType(key), key)
        return try {
            if (verifier.verify(presented)) HostKeyRepository.OK else HostKeyRepository.NOT_INCLUDED
        } catch (e: IOException) {
            failure = e
            HostKeyRepository.NOT_INCLUDED
        }
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {}
    override fun remove(host: String?, type: String?) {}
    override fun remove(host: String?, type: String?, key: ByteArray?) {}
    override fun getKnownHostsRepositoryID(): String = "crush-mobile"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()

    private fun blobType(blob: ByteArray): String {
        if (blob.size < 4) return "unknown"
        val len = ((blob[0].toInt() and 0xff) shl 24) or ((blob[1].toInt() and 0xff) shl 16) or
            ((blob[2].toInt() and 0xff) shl 8) or (blob[3].toInt() and 0xff)
        return if (len in 1..(blob.size - 4)) String(blob, 4, len) else "unknown"
    }
}
