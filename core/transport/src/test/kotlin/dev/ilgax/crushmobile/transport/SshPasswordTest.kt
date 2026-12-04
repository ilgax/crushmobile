package dev.ilgax.crushmobile.transport

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

class SshPasswordTest {
    private var sshd: SshdHarness? = null
    private val transports = mutableListOf<SshTransport>()

    @AfterEach
    fun tearDown() {
        transports.forEach { it.close() }; sshd?.close()
    }

    private class Provider(private val answer: String?) : PasswordProvider {
        val calls = CopyOnWriteArrayList<Pair<String, String>>()
        val lastReturned = AtomicReference<CharArray?>()
        override fun password(host: String, user: String): CharArray? {
            calls += host to user
            return answer?.toCharArray().also { lastReturned.set(it) }
        }
    }

    private fun whoami(s: SshdHarness, identity: SshIdentity?, provider: PasswordProvider?): String {
        val t = SshTransport(
            s.config(user = SshdHarness.PASSWORD_USER), identity, AcceptAnyHostKeyVerifier, provider,
        ).also { transports += it }
        return t.openExec("id -un").use { e ->
            val out = e.stdout.readBytes().decodeToString().trim()
            e.waitForExit(10_000)
            out
        }
    }

    @Test
    fun `password only login works through password auth`() {
        val s = SshdHarness.startOrSkip(PasswordMode.PasswordOnly).also { sshd = it }
        val p = Provider(SshdHarness.PASSWORD)
        assertEquals(SshdHarness.PASSWORD_USER, whoami(s, null, p))
        assertEquals(listOf("127.0.0.1" to SshdHarness.PASSWORD_USER), p.calls)
        assertTrue(p.lastReturned.get()!!.all { it == '\u0000' }, "password CharArray was not zeroed")
    }

    @Test
    fun `password only login works through keyboard-interactive`() {
        val s = SshdHarness.startOrSkip(PasswordMode.KeyboardInteractiveOnly).also { sshd = it }
        val p = Provider(SshdHarness.PASSWORD)
        assertEquals(SshdHarness.PASSWORD_USER, whoami(s, null, p))
        assertEquals(1, p.calls.size)
    }

    @Test
    fun `wrong password fails cleanly and asks only once`() {
        for (mode in listOf(PasswordMode.PasswordOnly, PasswordMode.KeyboardInteractiveOnly, PasswordMode.Both)) {
            val s = SshdHarness.startOrSkip(mode)
            try {
                val p = Provider("not-the-password")
                assertThrows<SshAuthFailedException>("mode $mode") { whoami(s, null, p) }
                assertEquals(1, p.calls.size, "mode $mode")
            } finally { transports.forEach { it.close() }; transports.clear(); s.close() }
        }
    }

    @Test
    fun `null from the provider cancels`() {
        val s = SshdHarness.startOrSkip(PasswordMode.Both).also { sshd = it }
        val p = Provider(null)
        assertThrows<SshAuthCancelledException> { whoami(s, null, p) }
        assertEquals(1, p.calls.size, "cancel must not re-prompt for the next method")
    }

    @Test
    fun `key is preferred and the password is never requested when the key works`() {
        val s = SshdHarness.startOrSkip(PasswordMode.Both).also { sshd = it }
        val p = Provider(SshdHarness.PASSWORD)
        assertEquals(SshdHarness.PASSWORD_USER, whoami(s, s.identity(), p))
        assertEquals(0, p.calls.size)
    }

    @Test
    fun `password is the fallback when the key is not accepted`() {
        val s = SshdHarness.startOrSkip(PasswordMode.Both).also { sshd = it }
        val p = Provider(SshdHarness.PASSWORD)
        assertEquals(SshdHarness.PASSWORD_USER, whoami(s, s.unauthorizedIdentity(), p))
        assertEquals(1, p.calls.size)
    }

    @Test
    fun `no password provider means key only`() {
        val s = SshdHarness.startOrSkip(PasswordMode.Both).also { sshd = it }
        assertThrows<SshAuthFailedException> { whoami(s, s.unauthorizedIdentity(), null) }
        assertThrows<IllegalArgumentException> { SshTransport(s.config(), null, AcceptAnyHostKeyVerifier) }
    }
}
