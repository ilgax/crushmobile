package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.transport.SshTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Result of a finished remote command. [exit] is null when it did not end within the timeout. */
public class ExecResult(public val exit: Int?, public val stdout: String, public val stderr: String) {
    public val ok: Boolean get() = exit == 0
}

/** Runs [command] over SSH (no PTY) and collects its output; [stdin] is written and closed first. */
public suspend fun SshTransport.run(command: String, timeoutMs: Long = 30_000, stdin: ByteArray? = null): ExecResult =
    withContext(Dispatchers.IO) {
        openExec(command).use { e ->
            if (stdin != null) { e.stdin.write(stdin); e.stdin.flush() }
            e.stdin.close()
            coroutineScope {
                val out = async(Dispatchers.IO) { e.stdout.readBytes().decodeToString() }
                val err = async(Dispatchers.IO) { e.stderr.readBytes().decodeToString() }
                val exit = e.waitForExit(timeoutMs)
                if (exit == null) e.close() // unblocks the readers
                ExecResult(exit, out.await(), err.await())
            }
        }
    }

/** POSIX single-quote quoting of one word. */
public fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
