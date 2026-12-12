package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.domain.mention.DirIgnoreFiles
import dev.ilgax.crushmobile.domain.mention.GitConfig
import dev.ilgax.crushmobile.domain.mention.ListedEntry
import dev.ilgax.crushmobile.domain.mention.MentionFileSource
import dev.ilgax.crushmobile.domain.mention.MentionIgnore
import dev.ilgax.crushmobile.domain.mention.MentionListing
import dev.ilgax.crushmobile.transport.SshTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.awaitCancellation
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lists and reads the workspace's files for the `@` mention over the connection's SSH session (D77), because the files are on
 * the machine that runs Crush. Binary-safe: the listing is NUL-separated records on a raw exec stream and a file is its raw
 * stdout. HOME and XDG_CONFIG_HOME come from the running server's environment as D43/D55 do. Needs POSIX `find`, `base64`,
 * `stat` and `cat` only (Termux's bootstrap has them; there is no git or ripgrep there).
 */
internal class SshMentionFileSource(
    private val transport: SshTransport,
    private val launcher: CrushServerLauncher,
    private val socket: String,
    private val listTimeoutMs: Long = 120_000,
    private val workspace: () -> String,
) : MentionFileSource {

    override suspend fun list(depth: Int, limit: Int): List<String> = withContext(Dispatchers.IO) {
        val command = "sh -c " + shellQuote(listScript(depth))
        transport.openExec(command).use { e ->
            e.stdin.write(launcher.patterns(socket) + (workspace() + "\n").toByteArray())
            e.stdin.flush()
            e.stdin.close()
            val timedOut = AtomicBoolean(false)
            coroutineScope {
                val watchdog = launch { delay(listTimeoutMs); timedOut.set(true); e.close() }
                // A closed popup cancels the listing: the blocked read must be woken by closing the channel.
                val closer = launch { try { awaitCancellation() } finally { e.close() } }
                try {
                    parseList(e.stdout, limit, timedOut = { timedOut.get() })
                } catch (x: IOException) {
                    coroutineContext.ensureActive()
                    throw x
                } finally {
                    closer.cancel()
                    watchdog.cancel()
                }
            }
        }
    }

    /** Reads the records of [listScript]; the exec is closed by the caller (and early here when the limit is reached). */
    private suspend fun parseList(stdout: InputStream, limit: Int, timedOut: () -> Boolean): List<String> {
        val dec = Base64.getDecoder()
        fun text(b64: ByteArray) = String(dec.decode(b64), Charsets.UTF_8)
        var home = ""
        var gitConfig: String? = null
        var configBroken = false
        var gitDefault: String? = null
        var crushGlobal: String? = null
        val dirFiles = HashMap<String, Pair<List<String>?, List<String>?>>()
        var collector: MentionListing.Collector? = null
        val reader = NulReader(stdout)
        var sawList = false
        try {
            while (true) {
                val f = reader.next() ?: break
                if (f.isEmpty()) continue
                val tag = f[0].toInt().toChar()
                val body = String(f, 1, f.size - 1, Charsets.UTF_8)
                when (tag) {
                    '!' -> throw ScriptError(body)
                    'E' -> home = body
                    'G' -> gitConfig = text(f.copyOfRange(1, f.size))
                    'Q' -> configBroken = true
                    'D' -> gitDefault = text(f.copyOfRange(1, f.size))
                    'R' -> crushGlobal = text(f.copyOfRange(1, f.size))
                    'I' -> {
                        val content = reader.next() ?: break
                        val rel = body.removePrefix("./")
                        val dir = rel.substringBeforeLast('/', "")
                        val lines = text(content).split("\n")
                        val cur = dirFiles[dir] ?: (null to null)
                        dirFiles[dir] = if (rel.substringAfterLast('/') == ".gitignore") lines to cur.second else cur.first to lines
                    }
                    'L' -> {
                        sawList = true
                        val gitGlobal = if (configBroken) null else globalExcludes(home, gitConfig, gitDefault)
                        val ignore = MentionIgnore(gitGlobal?.split("\n"), crushGlobal?.split("\n"), dirFiles.mapValues { DirIgnoreFiles(it.value.first, it.value.second) })
                        collector = MentionListing.Collector(ignore, limit)
                    }
                    'd', 'f' -> {
                        val c = collector ?: continue
                        c.add(ListedEntry(body.removePrefix("./"), tag == 'd'))
                        if (c.full) break
                    }
                }
            }
        } catch (e: ScriptError) {
            throw e
        } catch (e: IOException) {
            // A channel closed by the watchdog ends the stream; any other read failure before the list starts is an error.
            if (!sawList && !timedOut()) throw e
        }
        if (!sawList) throw IOException(if (timedOut()) "Listing the files timed out" else "Cannot list the files of the workspace")
        return collector!!.result()
    }

    /** `gitGlobalIgnorePatterns`: `core.excludesfile` of the global git config, else `<config dir>/git/ignore` (read here already). */
    private suspend fun globalExcludes(home: String, gitConfig: String?, gitDefault: String?): String? {
        val configured = gitConfig?.let { GitConfig.excludesFile(it) }.orEmpty()
        if (configured.isEmpty()) return gitDefault
        // home.Long: a leading "~" or "~/" is the home directory.
        val path = if (home.isNotEmpty() && configured.startsWith("~") && (configured.length == 1 || configured[1] == '/')) home + configured.substring(1) else configured
        return read(path)?.toString(Charsets.UTF_8)
    }

    override suspend fun modTime(path: String): Instant? {
        val r = transport.run("sh -c " + shellQuote(STAT_SCRIPT) + " sh " + shellQuote(workspace()) + " " + shellQuote(path), 30_000)
        if (!r.ok) return null
        val m = r.stdout.trim()
        val sec = m.substringBefore('.').toLongOrNull() ?: return null
        val frac = m.substringAfter('.', "").take(9).padEnd(9, '0').toIntOrNull() ?: 0
        return Instant.ofEpochSecond(sec, frac.toLong())
    }

    override suspend fun read(path: String): ByteArray? = withContext(Dispatchers.IO) {
        transport.openExec("sh -c " + shellQuote(READ_SCRIPT) + " sh " + shellQuote(workspace()) + " " + shellQuote(path)).use { e ->
            e.stdin.close()
            coroutineScope {
                val err = async { runCatching { e.stderr.readBytes() } }
                val out = e.stdout.readBytes()
                err.await()
                if (e.waitForExit(30_000) == 0) out else null
            }
        }
    }

    private class ScriptError(message: String) : IOException(message)

    /** NUL-terminated fields; null at the end of the stream. */
    private class NulReader(stream: InputStream) {
        private val input = stream.buffered(64 * 1024)
        private val buf = java.io.ByteArrayOutputStream()

        fun next(): ByteArray? {
            buf.reset()
            while (true) {
                val b = input.read()
                if (b < 0) return if (buf.size() == 0) null else buf.toByteArray()
                if (b == 0) return buf.toByteArray()
                buf.write(b)
            }
        }
    }

    companion object {
        private val prunes = MentionIgnore.FAST_IGNORE_DIRS.joinToString(" -o ") { "-name " + shellQuote(it) }

        /**
         * stdin: the two server command-line patterns, then the workspace path. Output (NUL-terminated records, the first
         * character is the kind): `E` HOME, `G` the global git config (base64), `Q` that it cannot be read, `D` git's default
         * excludes file, `R` Crush's global ignore file, then `I<path>` and its base64 content for every `.gitignore` and
         * `.crushignore` below the workspace, `L`, and the entries `d<path>` and `f<path>` of `find -L`. The fast-ignored
         * directories are pruned, so find never enters them. stderr is silenced; a failure is a `!` record.
         */
        fun listScript(depth: Int): String {
            val max = if (depth > 0) "-maxdepth $depth " else ""
            val walk = "find -L . -mindepth 1 $max\\( -type d \\( $prunes \\) -prune \\) -o"
            return $$"""
            exec 2>/dev/null
            read -r p1; read -r p2; IFS= read -r ws
            pid=""
            for f in /proc/[0-9]*/cmdline; do
              q=${f#/proc/}; q=${q%/cmdline}
              cmd=$(tr '\0' ' ' < "$f" 2>/dev/null) || continue
              case "$cmd" in *"$p1"*|*"$p2"*) pid="$q"; break;; esac
            done
            envof() { tr '\0' '\n' < "/proc/$pid/environ" 2>/dev/null | sed -n "s/^$1=//p" | head -n 1; }
            if [ -n "$pid" ] && [ -r "/proc/$pid/environ" ]; then H=$(envof HOME); XC=$(envof XDG_CONFIG_HOME)
            else H="$HOME"; XC="$XDG_CONFIG_HOME"; fi
            cd "$ws" || { printf '!Cannot enter %s\000' "$ws"; exit 0; }
            printf 'E%s\000' "$H"
            cfg=""
            for c in ${XC:+"$XC/git/config"} "$H/.gitconfig" "$H/.config/git/config"; do
              if [ -e "$c" ]; then cfg="$c"; break; fi
            done
            if [ -n "$cfg" ]; then
              if [ -r "$cfg" ]; then printf 'G%s\000' "$(base64 < "$cfg" | tr -d '\n')"; else printf 'Q\000'; fi
            fi
            cd0="${XC:-$H/.config}"
            dump() { if [ -f "$2" ] && [ -r "$2" ]; then printf '%s%s\000' "$1" "$(base64 < "$2" | tr -d '\n')"; fi; }
            dump D "$cd0/git/ignore"
            dump R "$cd0/crush/ignore"
            """.trimIndent() + "\n" +
                "$walk -type f \\( -name .gitignore -o -name .crushignore \\) -exec sh -c " +
                shellQuote("for f; do printf 'I%s\\000%s\\000' \"\$f\" \"\$(base64 < \"\$f\" | tr -d '\\n')\"; done") + " sh {} +\n" +
                "printf 'L\\000'\n" +
                "$walk -exec sh -c " +
                shellQuote("for p; do if [ -d \"\$p\" ]; then printf 'd%s\\000' \"\$p\"; else printf 'f%s\\000' \"\$p\"; fi; done") + " sh {} +\n" +
                "exit 0\n"
        }

        /** args: the workspace, the path. Exit 41 for a directory, 42 for a file that cannot be read; else the file's bytes. */
        val READ_SCRIPT = $$"""
            cd "$1" || exit 40
            f=$2
            [ -d "$f" ] && exit 41
            [ -r "$f" ] || exit 42
            cat < "$f"
        """.trimIndent()

        /** args: the workspace, the path. Prints the modification time in seconds, with nanoseconds when `stat` has them. */
        val STAT_SCRIPT = $$"""
            cd "$1" || exit 40
            f=$2
            m=$(stat -L -c %.9Y -- "$f" 2>/dev/null)
            case "$m" in ''|*[!0-9.]*) m=$(stat -L -c %Y -- "$f" 2>/dev/null);; esac
            case "$m" in ''|*[!0-9.]*) m=$(stat -L -f %m -- "$f" 2>/dev/null);; esac
            case "$m" in ''|*[!0-9.]*) exit 43;; esac
            printf '%s' "$m"
        """.trimIndent()
    }
}
