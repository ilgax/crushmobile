package dev.ilgax.crushmobile.transport

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

class TofuHostKeyTest {
    private var sshd: SshdHarness? = null
    private val transports = mutableListOf<SshTransport>()

    @AfterEach
    fun tearDown() {
        transports.forEach { it.close() }; sshd?.close()
    }

    private class Recorder(private val answer: Boolean) : HostKeyPrompt {
        val calls = CopyOnWriteArrayList<List<Any>>()
        override fun confirmUnknown(host: String, port: Int, keyType: String, sha256Fingerprint: String): Boolean {
            calls += listOf(host, port, keyType, sha256Fingerprint)
            return answer
        }
    }

    private fun connect(s: SshdHarness, store: KnownHostsStore, prompt: HostKeyPrompt) {
        val t = SshTransport(s.config(), s.identity(), TofuHostKeyVerifier(store, prompt)).also { transports += it }
        t.openExec("true").use { it.waitForExit(10_000) }
        t.close()
    }

    private fun expectedFingerprint(s: SshdHarness): String {
        val blob = java.util.Base64.getDecoder().decode(s.hostPublicKey.split(" ")[1])
        return PresentedHostKey.fingerprintSha256(blob)
    }

    @Test
    fun `first connect prompts and stores, second connect does not prompt`() {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val store = InMemoryKnownHostsStore()
        val prompt = Recorder(true)
        connect(s, store, prompt)
        assertEquals(1, prompt.calls.size)
        assertEquals(listOf("127.0.0.1", s.port, "ssh-ed25519", expectedFingerprint(s)), prompt.calls[0])
        assertTrue(prompt.calls[0][3].toString().matches(Regex("SHA256:[A-Za-z0-9+/]{43}")))
        assertEquals(1, store.lookup("[127.0.0.1]:${s.port}").size)

        connect(s, store, prompt)
        assertEquals(1, prompt.calls.size)
    }

    @Test
    fun `rejected prompt fails and stores nothing`() {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val store = InMemoryKnownHostsStore()
        val prompt = Recorder(false)
        val ex = assertThrows<HostKeyRejectedException> { connect(s, store, prompt) }
        assertEquals(expectedFingerprint(s), ex.fingerprint)
        assertEquals(1, prompt.calls.size)
        assertTrue(store.lookup("[127.0.0.1]:${s.port}").isEmpty())
    }

    @Test
    fun `changed host key is rejected without prompting`() {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val store = InMemoryKnownHostsStore()
        val prompt = Recorder(true)
        connect(s, store, prompt)
        val before = expectedFingerprint(s)
        s.restartWithNewHostKey()
        val ex = assertThrows<HostKeyChangedException> { connect(s, store, prompt) }
        assertEquals(1, prompt.calls.size, "changed key must not prompt")
        assertEquals(listOf(before), ex.knownFingerprints)
        assertEquals(expectedFingerprint(s), ex.presentedFingerprint)
    }

    @Test
    fun `file store persists across instances in known_hosts format`(@TempDir tmp: Path) {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val file = tmp.resolve("sub/known_hosts")
        connect(s, FileKnownHostsStore(file), Recorder(true))
        val line = Files.readString(file).trim()
        assertEquals("[127.0.0.1]:${s.port} " + s.hostPublicKey.split(" ").take(2).joinToString(" "), line)

        val prompt = Recorder(true)
        connect(s, FileKnownHostsStore(file), prompt) // new instance reads the file
        assertEquals(0, prompt.calls.size)
        // The strict verifier accepts the very same file content.
        val t = SshTransport(s.config(), s.identity(), KnownHostsVerifier(Files.readString(file))).also { transports += it }
        t.openExec("true").use { it.waitForExit(10_000) }
    }
}
