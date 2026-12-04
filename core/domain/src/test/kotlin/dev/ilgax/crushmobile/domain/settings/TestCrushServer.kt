package dev.ilgax.crushmobile.domain.settings

import dev.ilgax.crushmobile.api.CrushApi
import dev.ilgax.crushmobile.api.CrushEvents
import dev.ilgax.crushmobile.transport.UnixSocketTransport
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * A real `crush server` (v0.105.0) on a unix socket with a throw-away HOME.
 * Skips the calling test when `CRUSH_BIN` is unset or not executable.
 * A hand-started server never idle-exits, so [close] kills it.
 */
class TestCrushServer private constructor(
    val root: Path,
    private val bin: String,
) : Closeable {
    val home: Path = root.resolve("home")
    val project: Path = root.resolve("proj")
    val socket: Path = root.resolve("c.sock")
    private var process: Process? = null
    private var transport: UnixSocketTransport? = null

    fun transport(): UnixSocketTransport = transport ?: error("not started")
    fun api(): CrushApi = CrushApi(transport().okHttpClient())
    fun events(): CrushEvents = CrushEvents(transport().okHttpClient())

    fun writeCrushrc(content: String) {
        val dir = Files.createDirectories(home.resolve(".config/crush"))
        Files.writeString(dir.resolve("crushrc"), content)
    }

    /**
     * @param clientSpawned emulate a server that a Crush client auto-started
     *   (`CRUSH_SPAWNED_SERVER=1`): workspaces close when their last client leaves
     *   and the server idle-exits. A hand-started server (the default here, and what
     *   a user runs over SSH) disables both (internal/cmd/server.go).
     */
    fun start(clientSpawned: Boolean = false) {
        Files.deleteIfExists(socket)
        val pb = ProcessBuilder(bin, "server", "--host", "unix://$socket")
            .redirectErrorStream(true)
            .redirectOutput(root.resolve("server.log").toFile())
        pb.environment().clear()
        pb.environment().apply {
            put("PATH", System.getenv("PATH") ?: "/usr/bin:/bin")
            put("HOME", home.toString())
            put("XDG_CONFIG_HOME", home.resolve(".config").toString())
            put("XDG_DATA_HOME", home.resolve(".local/share").toString())
            put("XDG_CACHE_HOME", home.resolve(".cache").toString())
            put("CRUSH_DISABLE_METRICS", "1")
            put("DO_NOT_TRACK", "1")
            if (clientSpawned) {
                put("CRUSH_SPAWNED_SERVER", "1")
                put("CRUSH_SERVER_IDLE_TIMEOUT", "600")
            }
        }
        process = pb.start()
        if (transport == null) transport = UnixSocketTransport(socket) // same path after a restart
        val api = api()
        val deadline = System.currentTimeMillis() + 60_000
        while (true) {
            check(process!!.isAlive) { "crush server exited:\n" + Files.readString(root.resolve("server.log")) }
            try {
                runBlocking { api.health() }
                return
            } catch (_: Exception) {
                if (System.currentTimeMillis() > deadline) error("crush server did not become healthy:\n" + Files.readString(root.resolve("server.log")))
                Thread.sleep(100)
            }
        }
    }

    /** Hard-kills the server (simulating a crash) without cleaning the temp dir. */
    fun kill() {
        process?.destroyForcibly()
        process?.waitFor(10, TimeUnit.SECONDS)
        process = null
    }

    fun log(): String = runCatching { Files.readString(root.resolve("server.log")) }.getOrDefault("")

    override fun close() {
        transport?.close()
        process?.let {
            it.destroy()
            if (!it.waitFor(10, TimeUnit.SECONDS)) it.destroyForcibly()
        }
        root.toFile().deleteRecursively()
    }

    companion object {
        fun binOrSkip(): String {
            val bin = System.getenv("CRUSH_BIN")
            Assumptions.assumeTrue(!bin.isNullOrBlank() && Files.isExecutable(Path.of(bin)), "CRUSH_BIN not set or not executable")
            return bin!!
        }

        /** Creates the directory layout; call [start] after optionally writing a crushrc. */
        fun create(): TestCrushServer {
            val bin = binOrSkip()
            val root = Files.createTempDirectory("ci")
            Files.createDirectories(root.resolve("home"))
            Files.createDirectories(root.resolve("proj"))
            return TestCrushServer(root, bin)
        }
    }
}
