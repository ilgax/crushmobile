package dev.ilgax.crushmobile.domain.terminal

import dev.ilgax.crushmobile.transport.KnownHostsVerifier
import dev.ilgax.crushmobile.transport.SshTransport
import dev.ilgax.crushmobile.transport.SshdHarness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** The terminal launcher over a real sshd: the wrapper script, the environment, the exit status and the process-group kill. */
class SshTerminalLauncherTest {
    private var sshd: SshdHarness? = null
    private var transport: SshTransport? = null

    @AfterEach fun tearDown() { runCatching { transport?.close() }; runCatching { sshd?.close() } }

    private fun launcher(): SshTerminalLauncher {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val t = SshTransport(s.config(), s.identity(), KnownHostsVerifier(s.knownHostsLine)).also { transport = it }
        return SshTerminalLauncher(t)
    }

    private suspend fun TerminalProcess.text(): String = output.toList().joinToString("") { String(it) }

    @Test fun scriptEntersTheDirectoryAndRunsTheCommandInTheShell() {
        val s = SshTerminalLauncher.script("echo 'a b'", "/x y", "/tmp/p.pid")
        assertTrue("cd '/x y' || " in s, s)
        assertTrue("\"\${SHELL:-sh}\" -c 'echo '\\''a b'\\'''" in s, s)
        assertTrue("CRUSH=1 AGENT=crush AI_AGENT=crush" in s)
        assertTrue("\"\${SHELL:-sh}\" -i" in SshTerminalLauncher.script("", "/w", "/tmp/p.pid"))
    }

    @Test fun runsACommandWithTheCrushEnvironmentAndReportsItsExitCode() = runBlocking {
        val l = launcher()
        val dir = Files.createTempDirectory("term").also { it.toFile().setReadable(true, false); it.toFile().setExecutable(true, false) }
        val p = l.start("printf '%s|%s|%s|%s\\n' \"\$TERM\" \"\$CRUSH\" \"\$AGENT\" \"\$(pwd)\"; exit 7", dir.toString(), 100, 30)
        val out = withTimeout(20_000) { p.text() }
        assertTrue("xterm-256color|1|crush|${dir.toRealPath()}" in out.replace("\r", ""), out)
        assertEquals(7, withTimeout(20_000) { p.exitStatus() })
        p.close()
    }

    @Test fun theCommandSeesATerminalOfTheRequestedSize() = runBlocking {
        val l = launcher()
        val p = l.start("stty size", System.getProperty("java.io.tmpdir"), 97, 31)
        val out = withTimeout(20_000) { p.text() }
        assertTrue("31 97" in out, out)
        p.close()
    }

    @Test fun inputReachesTheProgram() = runBlocking {
        val l = launcher()
        val p = l.start("read x; echo got:\$x", System.getProperty("java.io.tmpdir"), 80, 24)
        p.write("hello\r".toByteArray())
        val out = withTimeout(20_000) { p.text() }
        assertTrue("got:hello" in out, out)
        p.close()
    }

    @Test fun aMissingDirectoryEndsTheSessionNonZero() = runBlocking {
        val l = launcher()
        val p = l.start("echo hi", "/definitely/not/here", 80, 24)
        withTimeout(20_000) { p.text() }
        assertEquals(1, withTimeout(20_000) { p.exitStatus() })
        p.close()
    }

    @Test fun killEndsTheWholeProcessGroup() = runBlocking {
        val l = launcher()
        val tmp = System.getProperty("java.io.tmpdir")
        val p = l.start("sleep 31337 & sleep 31338; wait", tmp, 80, 24)
        Thread.sleep(1000)
        assertTrue(pgrep("sleep 31337") && pgrep("sleep 31338"))
        p.kill()
        withTimeout(20_000) { p.text() }
        val end = System.currentTimeMillis() + 10_000
        while ((pgrep("sleep 31337") || pgrep("sleep 31338")) && System.currentTimeMillis() < end) Thread.sleep(100)
        assertFalse(pgrep("sleep 31337"))
        assertFalse(pgrep("sleep 31338"))
        p.close()
    }

    private fun pgrep(pattern: String): Boolean = ProcessBuilder("pgrep", "-f", pattern).start().waitFor() == 0
}
