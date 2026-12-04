package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertTrue

class TerminalCommandTest {
    private val p = ConnectionProfile("id", "n", host = "h", user = "u", crushCommand = "~/.crush-mobile/bin/crush")

    @Test fun runsCrushInTheWorkspace() {
        val c = TerminalCommand.build(p, "/home/u/my proj")
        assertTrue("cd '/home/u/my proj' && exec \"\$HOME/.crush-mobile/bin/crush\"" in c, c)
        assertTrue("TERM=xterm-256color" in c)
    }

    @Test fun quotesHostilePaths() {
        val c = TerminalCommand.build(p, "/x'; rm -rf /; '")
        assertTrue("cd '/x'\\''; rm -rf /; '\\'''" in c, c)
    }

    @Test fun fallsBackToLoginShell() {
        assertTrue("-l" in TerminalCommand.build(p, null))
    }

    @Test fun localBridgeCopiesInputIntoTheFifo(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        val fifo = dir.resolve("in with space.fifo")
        assertEquals(0, ProcessBuilder("mkfifo", fifo.toString()).start().waitFor())
        val p = ProcessBuilder("sh", "-c", TerminalCommand.localInputBridge(fifo.toString())).start()
        val reader = java.nio.file.Files.newInputStream(fifo)
        p.outputStream.use { it.write("ls\r\u001b[A".toByteArray()) }
        val got = ByteArray(7)
        var n = 0
        while (n < got.size) { val r = reader.read(got, n, got.size - n); if (r < 0) break; n += r }
        assertEquals("ls\r\u001b[A", String(got, 0, n))
        p.waitFor(); reader.close()
    }
}
