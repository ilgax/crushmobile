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

class KnownHostsRemoveTest {
    @org.junit.jupiter.api.io.TempDir lateinit var dir: java.nio.file.Path

    private fun key(b: Int) = StoredHostKey("ssh-ed25519", byteArrayOf(b.toByte(), 1, 2))

    @org.junit.jupiter.api.Test
    fun `file store forgets a host and keeps everything else`() {
        val f = dir.resolve("known_hosts")
        java.nio.file.Files.writeString(f, "# my hosts\nother,[h]:1 ssh-ed25519 AAEC\n|1|salt|hash ssh-ed25519 AAEC\n")
        val s = FileKnownHostsStore(f)
        s.add("[127.0.0.1]:8122", key(1))
        s.add("[127.0.0.1]:8122", key(2))
        s.add("example.org", key(3))
        assertEquals(2, s.lookup("[127.0.0.1]:8122").size)
        s.remove("[127.0.0.1]:8122")
        assertEquals(0, s.lookup("[127.0.0.1]:8122").size)
        assertEquals(1, s.lookup("example.org").size)
        s.remove("[h]:1")
        val text = java.nio.file.Files.readString(f)
        assertTrue(text.contains("# my hosts") && text.contains("|1|salt|hash"), text)
        assertTrue(text.contains("other ssh-ed25519 AAEC"), text)
        assertTrue(!text.contains("[h]:1"), text)
        assertEquals(setOf("other", "example.org"), s.all().keys)
    }

    @org.junit.jupiter.api.Test
    fun `memory store forgets a host`() {
        val s = InMemoryKnownHostsStore()
        s.add("a", key(1)); s.add("b", key(2))
        s.remove("a")
        assertEquals(setOf("b"), s.all().keys)
    }
}
