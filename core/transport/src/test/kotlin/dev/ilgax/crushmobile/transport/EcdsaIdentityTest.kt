package dev.ilgax.crushmobile.transport

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

class EcdsaIdentityTest {
    private var sshd: SshdHarness? = null
    private val transports = mutableListOf<SshTransport>()

    @AfterEach
    fun tearDown() {
        transports.forEach { it.close() }; sshd?.close()
    }

    private fun newKey(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    @Test
    fun `public key line has the OpenSSH shape`() {
        val kp = newKey()
        val line = EcdsaIdentity.openSshPublicKey(kp.public as ECPublicKey, "crush-mobile")
        val f = line.split(" ")
        assertEquals("ecdsa-sha2-nistp256", f[0])
        assertEquals("crush-mobile", f[2])
        val blob = java.util.Base64.getDecoder().decode(f[1])
        assertEquals(4 + 19 + 4 + 8 + 4 + 65, blob.size)
        assertTrue(EcdsaIdentity.fingerprint(kp.public as ECPublicKey).startsWith("SHA256:"))
    }

    @Test
    fun `der signature is split into r and s`() {
        val kp = newKey()
        val sig = java.security.Signature.getInstance("SHA256withECDSA").run {
            initSign(kp.private); update(byteArrayOf(1, 2, 3)); sign()
        }
        val (r, s) = EcdsaIdentity.parseDerSignature(sig)
        assertTrue(r.size in 31..33 && s.size in 31..33)
    }

    @Test
    fun `logs in to sshd with a JCA backed key`() {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val kp = newKey()
        s.authorize(EcdsaIdentity.openSshPublicKey(kp.public as ECPublicKey))
        // many signatures: r/s with high bits set or short encodings must all verify
        repeat(8) {
            val t = SshTransport(
                s.config(), CustomIdentity(EcdsaIdentity("test", kp.private, kp.public as ECPublicKey)),
                AcceptAnyHostKeyVerifier,
            ).also { transports += it }
            val out = t.openExec("echo ok").use { e -> e.stdout.readBytes().decodeToString().trim().also { e.waitForExit(10_000) } }
            assertEquals("ok", out)
        }
    }

    @Test
    fun `an unauthorized key is refused`() {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val kp = newKey()
        val t = SshTransport(
            s.config(), CustomIdentity(EcdsaIdentity("test", kp.private, kp.public as ECPublicKey)), AcceptAnyHostKeyVerifier,
        ).also { transports += it }
        assertThrows<SshAuthFailedException> { t.openExec("true") }
    }

    @Test
    fun `imported key inspection handles plain, encrypted and bad keys`() {
        val dir = java.nio.file.Files.createTempDirectory("keys")
        try {
            fun keygen(type: String, pass: String): ByteArray {
                val f = dir.resolve("k_${type}_${pass.length}")
                val p = ProcessBuilder("ssh-keygen", "-q", "-t", type, "-N", pass, "-f", f.toString()).redirectErrorStream(true).start()
                org.junit.jupiter.api.Assumptions.assumeTrue(runCatching { p.waitFor() == 0 }.getOrDefault(false), "ssh-keygen not available")
                return java.nio.file.Files.readAllBytes(f)
            }
            val ed = ImportedKeys.inspect(keygen("ed25519", ""))
            assertEquals("ssh-ed25519", ed.algorithm); assertFalse(ed.encrypted)
            val ec = ImportedKeys.inspect(keygen("ecdsa", ""))
            assertEquals("ecdsa-sha2-nistp256", ec.algorithm)
            val rsa = ImportedKeys.inspect(keygen("rsa", ""))
            assertEquals("ssh-rsa", rsa.algorithm)
            val enc = keygen("ed25519", "hunter2")
            assertThrows<InvalidKeyException> { ImportedKeys.inspect(enc) }
            assertThrows<InvalidKeyException> { ImportedKeys.inspect(enc, "wrong".toByteArray()) }
            val ok = ImportedKeys.inspect(enc, "hunter2".toByteArray())
            assertTrue(ok.encrypted); assertTrue(ok.fingerprint.startsWith("SHA256:"))
            assertThrows<InvalidKeyException> { ImportedKeys.inspect("not a key".toByteArray()) }
        } finally { dir.toFile().deleteRecursively() }
    }
}
