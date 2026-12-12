package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.transport.SshTransport
import kotlinx.coroutines.delay

/**
 * Makes sure a `crush server` listens on the profile's unix socket (R-A, D28): resolves the
 * socket path on the server, and starts the server there (detached, so it outlives the SSH
 * session and keeps workspaces open when the phone drops off) when no socket is present.
 */
/** The global config file of a Crush server and whether it was read from that server's own environment. */
internal data class GlobalConfigLocation(val path: String, val fromServer: Boolean)

internal class CrushServerLauncher(
    private val transport: SshTransport,
    private val socketPath: String,
    private val crushCommand: String,
    /** Extra `KEY=value` environment for the started server (tests point Crush at scratch dirs). */
    private val env: Map<String, String> = emptyMap(),
    private val startTimeoutMs: Long = 20_000,
    private val progress: (String) -> Unit = {},
) {
    // The login shell of the account may be fish/csh; the scripts here are POSIX sh.
    private suspend fun sh(script: String, timeoutMs: Long = 30_000): ExecResult =
        transport.run("sh -c " + shellQuote(script), timeoutMs)

    /** Absolute socket path on the server. */
    suspend fun resolveSocket(): String {
        val expr = expandable(socketPath, "socket path")
        val r = sh("printf %s $expr")
        if (!r.ok || r.stdout.isBlank()) throw ServerStartException("Cannot resolve the socket path $socketPath: ${r.stderr.trim()}")
        return r.stdout.trim()
    }

    /** True when something is bound to [socket] (not proof that it answers). */
    suspend fun socketExists(socket: String): Boolean = sh("[ -S ${shellQuote(socket)} ]").ok

    /** Starts the server unless [isUp] already finds one; returns once the socket appears. */
    suspend fun ensureStarted(socket: String, lastHealthError: () -> String? = { null }, isUp: suspend () -> Boolean) {
        if (socketExists(socket)) {
            if (isUp()) return
            // A socket that does not answer is only stale when no live `crush server` owns it:
            // sshd answers a refused forward and a dead socket alike (D33), and deleting the
            // socket of a live server would orphan it.
            if (liveServerPid(socket) != null) {
                val deadline = System.currentTimeMillis() + 5_000 // it may just be starting up
                while (System.currentTimeMillis() < deadline) {
                    delay(300)
                    if (isUp()) return
                }
                throw ServerUnreachableException(
                    "Crush is running but the app can't reach its socket: the SSH server may be refusing the forward " +
                        "(AllowStreamLocalForwarding / AllowTcpForwarding), or Crush isn't answering." +
                        (lastHealthError()?.let { "\nLast check: $it" }.orEmpty()),
                )
            }
        }
        progress("Starting Crush on the server")
        val crush = expandable(crushCommand, "crush command")
        val check = sh("$PATH_PREFIX command -v $crush >/dev/null 2>&1")
        if (!check.ok) throw CrushNotInstalledException(crushCommand)
        val r = sh(startScript(socket, crush), timeoutMs = 20_000)
        if (!r.ok) throw ServerStartException(r.stderr.ifBlank { r.stdout }.trim().ifBlank { "start script failed (exit ${r.exit})" })
        val deadline = System.currentTimeMillis() + startTimeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (socketExists(socket) && isUp()) return
            delay(300)
        }
        val log = sh("tail -n 15 ${shellQuote(logFile(socket))} 2>/dev/null").stdout.trim()
        val why = lastHealthError()?.let { "\nLast check: $it" }.orEmpty()
        throw ServerStartException("The server did not come up in ${startTimeoutMs / 1000}s." + why + if (log.isNotEmpty()) "\n\nServer log:\n$log" else "")
    }

    /**
     * PID of a live `crush server --host unix://<socket>` (matched on the resolved path and on the
     * profile's own spelling), found by scanning the cmdline files under /proc in POSIX sh: `pgrep` may be
     * missing. The patterns travel on stdin so this script's own command line cannot match.
     */
    private suspend fun liveServerPid(socket: String): String? {
        val p1 = "server --host unix://$socket"
        val p2 = "server --host unix://${socketPath.trim()}"
        val r = transport.run("sh -c " + shellQuote(FIND_SERVER_SCRIPT), 15_000, stdin = "$p1\n$p2\n".toByteArray())
        return r.stdout.trim().takeIf { r.ok && it.isNotEmpty() }
    }

    /** Both spellings of the server's command line, one per line, for the /proc scans (stdin keeps them off our own cmdline). */
    internal fun patterns(socket: String) = "server --host unix://$socket\nserver --host unix://${socketPath.trim()}\n".toByteArray()

    /**
     * Stops every live `crush server` of our socket (TERM, then KILL after 5 s) and removes the socket,
     * so the next [ensureStarted] starts a fresh one. The remote half of "Restart Crush" (D45).
     */
    suspend fun stopServer(socket: String) {
        val r = transport.run("sh -c " + shellQuote(STOP_SERVER_SCRIPT), 30_000, stdin = patterns(socket))
        if (!r.ok) throw ServerStartException("Cannot stop the Crush server: " + r.stderr.trim().ifBlank { "exit ${r.exit}" })
        sh("rm -f ${shellQuote(socket)}")
    }

    /**
     * Where the server's global config file is (`ScopeGlobal`, `config.GlobalConfigData()`): `$CRUSH_GLOBAL_DATA/crush.json`,
     * else `$XDG_DATA_HOME/crush/crush.json`, else `$HOME/.local/share/crush/crush.json`, taken from the
     * environment of the running server process (`/proc/<pid>/environ`), because that is what Crush resolved.
     * Without such a process the login shell's environment is used; [GlobalConfigLocation.fromServer] says which.
     */
    suspend fun globalConfigLocation(socket: String): GlobalConfigLocation {
        val r = transport.run("sh -c " + shellQuote(GLOBAL_CONFIG_SCRIPT), 15_000, stdin = patterns(socket))
        val lines = r.stdout.lines().filter { it.isNotBlank() }
        if (!r.ok || lines.size < 2) throw ServerStartException("Cannot work out where Crush keeps its global config: " + r.stderr.trim().ifBlank { "no HOME or XDG_DATA_HOME" })
        return GlobalConfigLocation(lines[1], lines[0] == "proc")
    }

    /**
     * The custom command files (D55): `$XDG_CONFIG_HOME/crush/commands` (else `$HOME/.config/crush/commands`),
     * `$HOME/.crush/commands` and [projectCommandsDir], paths resolved from the environment of the running server
     * as `commands.buildCommandSources` does. Nothing is read for a `CRUSH_CLEAN` server. Read-only.
     */
    suspend fun readCommandFiles(socket: String, projectCommandsDir: String): List<dev.ilgax.crushmobile.domain.chat.CommandFile> {
        val r = transport.run("sh -c " + shellQuote(COMMAND_FILES_SCRIPT), 30_000, stdin = patterns(socket) + (projectCommandsDir + "\n").toByteArray())
        if (!r.ok) throw ServerStartException("Cannot read the command files: " + r.stderr.trim().ifBlank { "exit ${r.exit}" })
        val sources = dev.ilgax.crushmobile.domain.chat.CommandSource.entries
        return r.stdout.lines().filter { it.isNotBlank() }.mapNotNull { line ->
            val f = line.split(' ')
            if (f.size != 3) return@mapNotNull null
            val src = f[0].toIntOrNull()?.let { sources.getOrNull(it) } ?: return@mapNotNull null
            runCatching {
                val dec = java.util.Base64.getDecoder()
                dev.ilgax.crushmobile.domain.chat.CommandFile(src, String(dec.decode(f[1]), Charsets.UTF_8), String(dec.decode(f[2]), Charsets.UTF_8))
            }.getOrNull()
        }
    }

    private fun logFile(socket: String) = socket.substringBeforeLast('/', ".") + "/server.log"

    private fun startScript(socket: String, crush: String): String {
        val dir = shellQuote(socket.substringBeforeLast('/', "."))
        val sock = shellQuote(socket)
        val exports = env.entries.joinToString(" ") { "export ${it.key}=${shellQuote(it.value)};" }
        // A leftover socket of a dead server would make the new one fail to bind.
        return "$PATH_PREFIX $exports mkdir -p $dir && rm -f $sock && " +
            "if command -v setsid >/dev/null 2>&1; then S=setsid; else S=; fi; " +
            "nohup \$S $crush server --host unix://$sock >> ${shellQuote(logFile(socket))} 2>&1 < /dev/null & " +
            "sleep 0.2; exit 0"
    }

    companion object {
        /** Reads two patterns from stdin; prints the pid of the first process whose command line contains one. */
        private val FIND_SERVER_SCRIPT = $$"""
            read -r p1; read -r p2
            for f in /proc/[0-9]*/cmdline; do
              pid=${f#/proc/}; pid=${pid%/cmdline}
              cmd=$(tr '\0' ' ' < "$f" 2>/dev/null) || continue
              case "$cmd" in *"$p1"*|*"$p2"*) echo "$pid"; exit 0;; esac
            done
            exit 1
        """.trimIndent()

        private val STOP_SERVER_SCRIPT = $$"""
            read -r p1; read -r p2
            PIDS=""
            for f in /proc/[0-9]*/cmdline; do
              pid=${f#/proc/}; pid=${pid%/cmdline}
              cmd=$(tr '\0' ' ' < "$f" 2>/dev/null) || continue
              case "$cmd" in *"$p1"*|*"$p2"*) PIDS="$PIDS $pid";; esac
            done
            for p in $PIDS; do kill "$p" 2>/dev/null; done
            i=0
            while [ $i -lt 25 ]; do
              up=0; for p in $PIDS; do kill -0 "$p" 2>/dev/null && up=1; done
              [ $up = 0 ] && break
              sleep 0.2; i=$((i + 1))
            done
            for p in $PIDS; do if kill -0 "$p" 2>/dev/null; then kill -9 "$p" 2>/dev/null; fi; done
            echo "$PIDS"
        """.trimIndent()

        private val GLOBAL_CONFIG_SCRIPT = $$"""
            read -r p1; read -r p2
            pid=""
            for f in /proc/[0-9]*/cmdline; do
              q=${f#/proc/}; q=${q%/cmdline}
              cmd=$(tr '\0' ' ' < "$f" 2>/dev/null) || continue
              case "$cmd" in *"$p1"*|*"$p2"*) pid="$q"; break;; esac
            done
            envof() { tr '\0' '\n' < "/proc/$pid/environ" 2>/dev/null | sed -n "s/^$1=//p" | head -n 1; }
            if [ -n "$pid" ] && [ -r "/proc/$pid/environ" ]; then
              src=proc; CG=$(envof CRUSH_GLOBAL_DATA); XD=$(envof XDG_DATA_HOME); H=$(envof HOME)
            else
              src=shell; CG="$CRUSH_GLOBAL_DATA"; XD="$XDG_DATA_HOME"; H="$HOME"
            fi
            if [ -n "$CG" ]; then p="$CG/crush.json"
            elif [ -n "$XD" ]; then p="$XD/crush/crush.json"
            elif [ -n "$H" ]; then p="$H/.local/share/crush/crush.json"
            else echo "no HOME" >&2; exit 3; fi
            echo "$src"; echo "$p"
        """.trimIndent()

        private val COMMAND_FILES_SCRIPT = $$"""
            read -r p1; read -r p2; read -r proj
            pid=""
            for f in /proc/[0-9]*/cmdline; do
              q=${f#/proc/}; q=${q%/cmdline}
              cmd=$(tr '\0' ' ' < "$f" 2>/dev/null) || continue
              case "$cmd" in *"$p1"*|*"$p2"*) pid="$q"; break;; esac
            done
            envof() { tr '\0' '\n' < "/proc/$pid/environ" 2>/dev/null | sed -n "s/^$1=//p" | head -n 1; }
            if [ -n "$pid" ] && [ -r "/proc/$pid/environ" ]; then
              H=$(envof HOME); XC=$(envof XDG_CONFIG_HOME); CL=$(envof CRUSH_CLEAN)
            else
              H="$HOME"; XC="$XDG_CONFIG_HOME"; CL="$CRUSH_CLEAN"
            fi
            case "$CL" in 1|t|T|true|TRUE|True) exit 0;; esac
            d0=""; d1=""
            if [ -n "$XC" ]; then d0="$XC/crush/commands"; elif [ -n "$H" ]; then d0="$H/.config/crush/commands"; fi
            if [ -n "$H" ]; then d1="$H/.crush/commands"; fi
            i=0
            for d in "$d0" "$d1" "$proj"; do
              if [ -n "$d" ] && [ -d "$d" ]; then
                find "$d" \( -type f -o -type l \) -iname '*.md' 2>/dev/null | while IFS= read -r f; do
                  [ -f "$f" ] || continue
                  rel=${f#"$d"/}
                  printf '%s %s %s\n' "$i" "$(printf %s "$rel" | base64 | tr -d '\n')" "$(base64 < "$f" | tr -d '\n')"
                done
              fi
              i=$((i+1))
            done
            exit 0
        """.trimIndent()

        // Non-interactive SSH shells rarely have the user's PATH additions.
        const val PATH_PREFIX = "export PATH=\"\$HOME/.local/bin:\$HOME/go/bin:/usr/local/bin:\$PATH\";"

        private val SAFE = Regex("[A-Za-z0-9._/@:+=,-]+")

        /**
         * A double-quoted shell word for [raw] in which a leading `~/` or `$HOME/` expands to the
         * home directory and nothing else can (so a profile cannot inject commands).
         */
        fun expandable(raw: String, what: String): String {
            val s = raw.trim()
            val rest = when {
                s == "~" || s == "\$HOME" -> return "\"\$HOME\""
                s.startsWith("~/") -> s.removePrefix("~/").let { "\"\$HOME/" to it }
                s.startsWith("\$HOME/") -> s.removePrefix("\$HOME/").let { "\"\$HOME/" to it }
                else -> "\"" to s
            }
            require(rest.second.isNotEmpty() && SAFE.matches(rest.second)) { "Unsupported characters in the $what: $raw" }
            return rest.first + rest.second + "\""
        }
    }
}
