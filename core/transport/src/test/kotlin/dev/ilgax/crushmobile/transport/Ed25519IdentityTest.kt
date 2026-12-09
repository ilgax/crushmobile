package dev.ilgax.crushmobile.transport

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature

class Ed25519IdentityTest {
    private var sshd: SshdHarness? = null
    private val transports = mutableListOf<SshTransport>()

    @AfterEach
    fun tearDown() {
        transports.forEach { it.close() }; sshd?.close()
    }

    private fun newKey(): KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    @Test
    fun `public key line has the OpenSSH shape`() {
        val kp = newKey()
        val line = Ed25519Identity.openSshPublicKey(kp.public, "crush-mobile")
        val f = line.split(" ")
        assertEquals("ssh-ed25519", f[0])
        assertEquals("crush-mobile", f[2])
        val blob = java.util.Base64.getDecoder().decode(f[1])
        assertEquals(4 + 11 + 4 + 32, blob.size)
        assertEquals(kp.public.encoded.takeLast(32), blob.takeLast(32))
        assertTrue(Ed25519Identity.fingerprint(kp.public).startsWith("SHA256:"))
    }

    @Test
    fun `a non Ed25519 key is rejected`() {
        val ec = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        assertThrows<IllegalArgumentException> { Ed25519Identity.publicKeyBlob(ec.public) }
    }

    @Test
    fun `signature blob wraps a 64 byte signature`() {
        val kp = newKey()
        val sig = Ed25519Identity("test", kp.private, kp.public).getSignature(byteArrayOf(1, 2, 3))
        assertEquals(4 + 11 + 4 + 64, sig.size)
        val raw = sig.copyOfRange(sig.size - 64, sig.size)
        assertTrue(Signature.getInstance("Ed25519").run { initVerify(kp.public); update(byteArrayOf(1, 2, 3)); verify(raw) })
    }

    @Test
    fun `logs in to sshd with a JCA backed key`() {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val kp = newKey()
        s.authorize(Ed25519Identity.openSshPublicKey(kp.public))
        val t = SshTransport(
            s.config(), CustomIdentity(Ed25519Identity("test", kp.private, kp.public)), AcceptAnyHostKeyVerifier,
        ).also { transports += it }
        val out = t.openExec("echo ok").use { e -> e.stdout.readBytes().decodeToString().trim().also { e.waitForExit(10_000) } }
        assertEquals("ok", out)
    }

    @Test
    fun `an unauthorized key is refused`() {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val kp = newKey()
        val t = SshTransport(
            s.config(), CustomIdentity(Ed25519Identity("test", kp.private, kp.public)), AcceptAnyHostKeyVerifier,
        ).also { transports += it }
        assertThrows<SshAuthFailedException> { t.openExec("true") }
    }
}
