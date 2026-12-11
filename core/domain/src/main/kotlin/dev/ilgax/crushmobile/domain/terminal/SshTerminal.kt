package dev.ilgax.crushmobile.domain.terminal

import dev.ilgax.crushmobile.domain.connection.CrushServerLauncher
import dev.ilgax.crushmobile.domain.connection.shellQuote
import dev.ilgax.crushmobile.transport.SshTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Runs the agent's terminals as PTYs on the machine the app's SSH connection leads to (D66): the remote server, or
 * Termux on this device through its own sshd. One exec channel with a pty per terminal, on the connection's shared SSH session.
 */
public class SshTerminalLauncher(private val transport: SshTransport) : TerminalLauncher {
    override suspend fun start(command: String, workingDir: String, cols: Int, rows: Int): TerminalProcess = withContext(Dispatchers.IO) {
        val pidFile = "\${TMPDIR:-/tmp}/crush-mobile-term-${UUID.randomUUID().toString().take(12)}.pid"
        val exec = try {
            transport.openExec("sh -c " + shellQuote(script(command, workingDir, pidFile)), pty = true, cols = cols, rows = rows, ptyType = "xterm-256color")
        } catch (e: IOException) {
            throw IOException("could not open a terminal channel: ${e.message}", e)
        }
        SshTerminalProcess(transport, exec, pidFile)
    }

    public companion object {
        /**
         * What the remote `sh` runs: records the process group (to kill it as a whole), sets the environment Crush gives
         * its terminals (`interactiveEnvVars` and `CrushEnvMarkers`), enters [workingDir], runs [command] in the user's
         * shell (an interactive shell for an empty command) and ends with its exit status.
         */
        internal fun script(command: String, workingDir: String, pidFile: String): String = buildString {
            append(CrushServerLauncher.PATH_PREFIX).append('\n')
            append("f=\"").append(pidFile).append("\"\n")
            append("pg=\$(ps -o pgid= -p \$\$ 2>/dev/null | tr -d ' ')\n")
            append("[ -n \"\$pg\" ] || pg=\$(sed -n 's/^[0-9]* ([^)]*) [A-Za-z] [0-9]* \\([0-9]*\\) .*/\\1/p' /proc/\$\$/stat 2>/dev/null)\n")
            append("[ -n \"\$pg\" ] || pg=\$\$\n")
            append("echo \"\$pg\" > \"\$f\"\n")
            append("export TERM=xterm-256color COLORTERM=truecolor CLICOLOR_FORCE=1 FORCE_COLOR=1 CRUSH=1 AGENT=crush AI_AGENT=crush\n")
            append("cd ").append(shellQuote(workingDir)).append(" || { rm -f \"\$f\"; exit 1; }\n")
            if (command.isEmpty()) append("\"\${SHELL:-sh}\" -i\n") else append("\"\${SHELL:-sh}\" -c ").append(shellQuote(command)).append('\n')
            append("ec=\$?\n")
            append("rm -f \"\$f\"\n")
            append("exit \$ec\n")
        }

        /** Kills the group recorded in [pidFile] (a separate channel: the terminal's own may be wedged). */
        internal fun killScript(pidFile: String): String =
            "f=\"$pidFile\"; p=\$(cat \"\$f\" 2>/dev/null); rm -f \"\$f\"; " +
                "if [ -n \"\$p\" ]; then kill -s KILL -- \"-\$p\" 2>/dev/null || kill -s KILL \"\$p\" 2>/dev/null; fi; exit 0"
    }
}

private class SshTerminalProcess(
    private val transport: SshTransport,
    private val exec: SshTransport.Exec,
    private val pidFile: String,
) : TerminalProcess {
    override val output: Flow<ByteArray> = flow {
        val buf = ByteArray(32 * 1024)
        while (true) {
            val n = exec.stdout.read(buf)
            if (n < 0) break
            emit(buf.copyOf(n))
        }
    }.flowOn(Dispatchers.IO)

    private val writeLock = Any()

    override suspend fun write(data: ByteArray) {
        withContext(Dispatchers.IO) { synchronized(writeLock) { exec.stdin.write(data); exec.stdin.flush() } }
    }

    override fun resize(cols: Int, rows: Int) {
        thread(isDaemon = true, name = "terminal-resize") { runCatching { exec.resize(cols, rows) } }
    }

    override fun kill() {
        thread(isDaemon = true, name = "terminal-kill") {
            runCatching { transport.openExec("sh -c " + shellQuote(SshTerminalLauncher.killScript(pidFile))).use { it.waitForExit(5_000) } }
            // The group is gone, so the channel normally ends by itself; if not (a dropped session), end it here.
            runCatching { if (exec.waitForExit(3_000) == null) exec.close() }
        }
    }

    override suspend fun exitStatus(): Int? = withContext(Dispatchers.IO) { exec.waitForExit(3_000)?.takeIf { it >= 0 } }

    override fun close() { runCatching { exec.close() } }
}
