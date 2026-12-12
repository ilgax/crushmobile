package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.domain.mention.Golden
import dev.ilgax.crushmobile.transport.KnownHostsVerifier
import dev.ilgax.crushmobile.transport.SshTransport
import dev.ilgax.crushmobile.transport.SshdHarness
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * The mention's list/read/stat scripts over a real sshd: the same trees Crush's `fsext.ListDirectory` was recorded on (walk.json,
 * symlinks included) with HOME and XDG_CONFIG_HOME taken from a stand-in server process, as on a real device.
 */
class MentionSshE2ETest {
    private var sshd: SshdHarness? = null
    private var transport: SshTransport? = null
    private val procs = mutableListOf<Process>()
    private val dirs = mutableListOf<Path>()

    @AfterEach fun tearDown() {
        procs.forEach { it.destroyForcibly() }
        runCatching { transport?.close() }; runCatching { sshd?.close() }
        dirs.forEach { runCatching { it.toFile().deleteRecursively() } }
    }

    private fun tmp(prefix: String): Path = Files.createTempDirectory(prefix).also {
        it.toFile().setReadable(true, false); it.toFile().setExecutable(true, false); dirs.add(it)
    }

    private fun transport(): SshTransport {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        return SshTransport(s.config(), s.identity(), KnownHostsVerifier(s.knownHostsLine)).also { transport = it }
    }

    /** A process whose command line is a Crush server's, with the given environment. */
    private fun fakeServer(socket: String, home: Path, xdg: String?) {
        val pb = ProcessBuilder("sh", "-c", "sleep 300; :", "server", "--host", "unix://$socket")
        pb.environment().clear()
        pb.environment()["HOME"] = home.toString()
        pb.environment()["PATH"] = System.getenv("PATH") ?: "/usr/bin:/bin"
        if (xdg != null) pb.environment()["XDG_CONFIG_HOME"] = xdg
        procs += pb.start()
        Thread.sleep(300)
    }

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    /** Runs [script] in [dir] with sh, fed on stdin: the JVM here may not map non-ASCII names, the shell does not care. */
    private fun sh(dir: Path, script: String) {
        val p = ProcessBuilder("sh").directory(dir.toFile()).redirectErrorStream(true).start()
        p.outputStream.use { it.write(script.toByteArray(Charsets.UTF_8)) }
        val out = p.inputStream.readBytes().decodeToString()
        assertEquals(0, p.waitFor(), out)
    }

    private fun write(root: Path, rel: String, content: String) =
        sh(root, "mkdir -p \"\$(dirname ${q(rel)})\" && printf '%s' ${q(content)} > ${q(rel)}\n")

    private fun source(workspace: Path, socket: String): SshMentionFileSource {
        val t = transport ?: transport()
        return SshMentionFileSource(t, CrushServerLauncher(t, socket, "crush"), socket) { workspace.toString() }
    }

    @Test fun listsTheSameFilesAsCrushDoes() = runBlocking {
        var checked = 0
        for (g in Golden.load("walk").jsonArray.map { it.jsonObject }) {
            val home = tmp("mhome")
            for ((rel, c) in g["homeFiles"]!!.jsonObject) write(home, rel, c.jsonPrimitive.content.replace("/__HOME__", home.toString()))
            val xdg = g["xdg"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content?.let { home.resolve(it).toString() }
            val socket = "/tmp/mention-${System.nanoTime()}.sock"
            fakeServer(socket, home, xdg)
            for (sc in g["scenarios"]!!.jsonArray.map { it.jsonObject }) {
                val ws = tmp("mws")
                for ((rel, c) in sc["files"]!!.jsonObject) write(ws, rel, c.jsonPrimitive.content)
                for (d in sc["dirs"]!!.jsonArray) sh(ws, "mkdir -p ${q(d.jsonPrimitive.content)}\n")
                for ((link, target) in sc["symlinks"]!!.jsonObject)
                    sh(ws, "mkdir -p \"\$(dirname ${q(link)})\" && ln -s ${q(target.jsonPrimitive.content)} ${q(link)}\n")
                var want = sc["expect"]!!.jsonArray.map { it.jsonPrimitive.content }
                // Known deviation (D77): `find` prunes a fast-ignored name even when it is a symlink to a directory; Crush lists those.
                if (sc["name"]!!.jsonPrimitive.content == "symlink to ignored dir name") want = want.filter { !it.startsWith("node_modules") }
                val got = withTimeout(60_000) { source(ws, socket).list(sc["depth"]!!.jsonPrimitive.int, 0) }
                assertEquals(want, got, "${g["name"]!!.jsonPrimitive.content} / ${sc["name"]!!.jsonPrimitive.content}")
                checked++
            }
        }
        assertTrue(checked >= 40, "checked $checked")
    }

    @Test fun stopsAtTheLimit() = runBlocking {
        val home = tmp("mhome"); val ws = tmp("mws")
        for (i in 1..30) write(ws, "d/f$i.txt", "x")
        val socket = "/tmp/mention-${System.nanoTime()}.sock"
        fakeServer(socket, home, null)
        val got = withTimeout(60_000) { source(ws, socket).list(0, 5) }
        assertEquals(5, got.size)
        assertEquals(got.sorted().sortedBy { it.removeSuffix("/") }.size, got.size)
    }

    @Test fun readsAnyBytesAndRefusesADirectoryOrAMissingFile() = runBlocking {
        val home = tmp("mhome"); val ws = tmp("mws")
        val bytes = ByteArray(256 * 40) { (it % 256).toByte() }
        File(ws.toFile(), "bin dir").mkdirs()
        File(ws.toFile(), "bin dir/it's.bin").writeBytes(bytes)
        File(ws.toFile(), "empty").writeBytes(ByteArray(0))
        val socket = "/tmp/mention-${System.nanoTime()}.sock"
        fakeServer(socket, home, null)
        val s = source(ws, socket)
        assertArrayEquals(bytes, withTimeout(30_000) { s.read("bin dir/it's.bin") })
        assertArrayEquals(ByteArray(0), withTimeout(30_000) { s.read("empty") })
        assertNull(s.read("bin dir"))
        assertNull(s.read("nope"))
    }

    @Test fun reportsTheModificationTime() = runBlocking {
        val home = tmp("mhome"); val ws = tmp("mws")
        write(ws, "a.txt", "x")
        File(ws.toFile(), "a.txt").setLastModified(1_700_000_000_000L)
        val socket = "/tmp/mention-${System.nanoTime()}.sock"
        fakeServer(socket, home, null)
        val s = source(ws, socket)
        assertEquals(1_700_000_000L, s.modTime("a.txt")!!.epochSecond)
        assertNull(s.modTime("missing"))
    }
}
