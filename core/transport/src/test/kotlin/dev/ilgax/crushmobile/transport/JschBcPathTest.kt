package dev.ilgax.crushmobile.transport

import com.jcraft.jsch.JSch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class JschBcPathTest {
    private var sshd: SshdHarness? = null
    private val transports = mutableListOf<SshTransport>()

    @AfterEach
    fun tearDown() {
        transports.forEach { it.close() }; sshd?.close()
    }

    private fun exec(t: SshTransport) =
        t.openExec("echo ok").use { e -> e.stdout.readBytes().decodeToString().trim().also { e.waitForExit(10_000) } }

    @Test
    fun `config selects the bc implementations`() {
        JschConfig.ensureInstalled()
        assertEquals("com.jcraft.jsch.bc.SignatureEd25519", JSch.getConfig("ssh-ed25519"))
        assertEquals("com.jcraft.jsch.bc.KeyPairGenEdDSA", JSch.getConfig("keypairgen.eddsa"))
        assertEquals("com.jcraft.jsch.bc.XDH", JSch.getConfig("xdh"))
    }

    @Test
    fun `imported OpenSSH ed25519 key authenticates through bc`() {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val t = SshTransport(s.config(), s.identity(), AcceptAnyHostKeyVerifier).also { transports += it }
        assertEquals("ok", exec(t))
    }

    @Test
    fun `curve25519 key exchange works`() {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        JschConfig.ensureInstalled()
        val kex = "curve25519-sha256"
        val jsch = JSch()
        jsch.addIdentity(s.clientKey.toString())
        val session = jsch.getSession(s.user, "127.0.0.1", s.port)
        session.setConfig("StrictHostKeyChecking", "no")
        session.setConfig("kex", kex)
        session.setConfig("server_host_key", "ssh-ed25519")
        session.setConfig("PreferredAuthentications", "publickey")
        try {
            session.connect(10_000)
            assertEquals(kex, session.kexAlgorithm)
        } finally { session.disconnect() }
    }
}
