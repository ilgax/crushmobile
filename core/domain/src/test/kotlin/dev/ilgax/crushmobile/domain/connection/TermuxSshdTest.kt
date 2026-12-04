package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.api.CrushApi
import dev.ilgax.crushmobile.domain.termux.SetupStamp
import dev.ilgax.crushmobile.domain.termux.TermuxResult
import dev.ilgax.crushmobile.domain.termux.TermuxRunner
import dev.ilgax.crushmobile.domain.termux.TermuxScripts
import dev.ilgax.crushmobile.domain.termux.TermuxSetupKeeper
import dev.ilgax.crushmobile.domain.termux.TermuxSetupPolicy
import dev.ilgax.crushmobile.transport.FileKeyIdentity
import dev.ilgax.crushmobile.transport.SshConfig
import dev.ilgax.crushmobile.transport.SshTransport
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * The Termux scripts against a real, non-root sshd and a real `crush server`, both started by
 * [TermuxScripts] as user `crushtest` (D32): the generated sshd config must allow the unix-socket
 * forward Crush needs, an old config must be fixed by re-running setup, and a refused forward must
 * be reported as such without touching the running server.
 */
class TermuxSshdTest {
    private val user = "crushtest"
    private lateinit var root: Path
    private lateinit var home: Path
    private lateinit var app: Path
    private lateinit var clientKey: Path
    private var port = 0
    private val transports = mutableListOf<SshTransport>()

    private class Out(val exit: Int, val stdout: String, val stderr: String)

    private fun asUser(script: String): Out {
        val pb = ProcessBuilder("runuser", "-u", user, "--", "env", "HOME=$home", "PREFIX=/usr", "PATH=/usr/sbin:/usr/local/bin:/usr/bin:/bin",
            "XDG_CONFIG_HOME=$home/.config", "XDG_DATA_HOME=$home/.local/share", "CRUSH_DISABLE_METRICS=1", "DO_NOT_TRACK=1",
            "sh", "-c", script).directory(home.toFile())
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText()
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        return Out(p.exitValue(), out, err)
    }

    private fun setup() {
        val bin = System.getenv("CRUSH_BIN")
        assumeTrue(!bin.isNullOrBlank() && Files.isExecutable(Path.of(bin)), "CRUSH_BIN not set or not executable")
        assumeTrue(System.getProperty("user.name") == "root", "needs root to run sshd as a test user")
        assumeTrue(Files.isExecutable(Path.of("/usr/sbin/sshd")) && Files.isExecutable(Path.of("/usr/sbin/runuser")), "sshd/runuser missing")
        assumeTrue(ProcessBuilder("id", user).start().waitFor() == 0, "user $user missing")
        // StrictModes (kept on, as on the phone) rejects keys below /tmp; use the test user's real home.
        val base = Path.of("/home/$user")
        assumeTrue(Files.isDirectory(base), "$base missing")
        root = Files.createTempDirectory(base, "termux-sshd")
        home = Files.createDirectories(root.resolve("home"))
        app = home.resolve(".crush-mobile")
        port = ServerSocket(0).use { it.localPort }
        clientKey = root.resolve("client")
        assertEquals(0, ProcessBuilder("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", clientKey.toString()).start().waitFor())
        assertEquals(0, ProcessBuilder("chown", "-R", "$user:$user", root.toString()).start().waitFor())
        assertEquals(0, ProcessBuilder("chmod", "755", root.toString()).start().waitFor())
        val pub = Files.readString(Path.of("$clientKey.pub")).trim().split(" ").take(2).joinToString(" ")
        val w = asUser(TermuxScripts.writeSshConfig(pub, port))
        assertEquals(0, w.exit, w.stderr)
        Files.createDirectories(app.resolve("bin"))
        Files.copy(Path.of(bin!!), app.resolve("bin/crush"))
        assertEquals(0, ProcessBuilder("chown", "-R", "$user:$user", app.toString()).start().waitFor())
        assertEquals(0, ProcessBuilder("chmod", "755", app.resolve("bin/crush").toString()).start().waitFor())
    }

    @AfterEach
    fun tearDown() {
        transports.forEach { runCatching { it.close() } }
        if (::root.isInitialized) {
            runCatching { ProcessBuilder("pkill", "-u", user).start().waitFor() }
            root.toFile().deleteRecursively()
        }
    }

    private fun transport() = SshTransport(
        SshConfig("127.0.0.1", port, user, remoteSocketPath = app.resolve("crush.sock").toString(), connectTimeoutMs = 10_000),
        FileKeyIdentity(clientKey), dev.ilgax.crushmobile.transport.AcceptAnyHostKeyVerifier,
    ).also { transports += it }

    private fun healthy(t: SshTransport): Boolean = runBlocking {
        try { CrushApi(t.okHttpClient()).health(); true } catch (_: IOException) { false }
    }

    @Test
    fun `the generated sshd config lets the app reach the crush socket`() {
        setup()
        val r = asUser(TermuxScripts.startServices)
        assertEquals(0, r.exit, r.stderr)
        assertTrue(healthy(transport()), "health over direct-streamlocal")
    }

    @Test
    fun `rerunning setup fixes an old sshd config without replacing the running server`() {
        setup()
        assertEquals(0, asUser(TermuxScripts.startServices).exit)
        val serverPid = Files.readString(app.resolve("server.pid")).trim()

        // The config the first release shipped: AllowTcpForwarding no blocks unix sockets too.
        val cfg = app.resolve("sshd_config")
        Files.writeString(cfg, Files.readString(cfg).replace("AllowTcpForwarding local", "AllowTcpForwarding no"))
        val restart = asUser(TermuxScripts.startServices)
        assertEquals(0, restart.exit, restart.stderr)
        assertTrue("restarting" in restart.stdout, restart.stdout)

        // The root cause of the phone bug: with "no", sshd denies the unix-socket forward.
        val t = transport()
        assertTrue(!healthy(t), "AllowTcpForwarding no must block the socket forward")
        val sock = app.resolve("crush.sock").toString()
        val refused = assertThrows<ServerUnreachableException> {
            runBlocking { CrushServerLauncher(t, sock, "x").ensureStarted(sock, { "refused" }) { healthy(t) } }
        }
        assertTrue("AllowStreamLocalForwarding" in refused.message!! && "Last check: refused" in refused.message!!, refused.message)
        assertEquals(0, asUser("[ -S '$sock' ]").exit, "the live server's socket must not be removed")
        assertEquals(serverPid, Files.readString(app.resolve("server.pid")).trim())
        assertEquals(0, asUser("kill -0 $serverPid").exit)

        // Re-running the setup (config written again, services started) repairs it, same server.
        assertEquals(0, asUser(TermuxScripts.writeSshConfig(Files.readString(Path.of("$clientKey.pub")).trim().split(" ").take(2).joinToString(" "), port)).exit)
        val fix = asUser(TermuxScripts.startServices)
        assertTrue("restarting" in fix.stdout, fix.stdout)
        assertTrue("crush server already running" in fix.stdout, fix.stdout)
        assertTrue(healthy(transport()))
        assertEquals(serverPid, Files.readString(app.resolve("server.pid")).trim())
    }

    @Test
    fun `a restart stops the recorded server before replacing its socket`() {
        setup()
        assertEquals(0, asUser(TermuxScripts.startServices).exit)
        val old = Files.readString(app.resolve("server.pid")).trim()
        assertEquals(0, asUser("rm -f '${app.resolve("crush.sock")}'").exit) // socket lost, process alive
        val r = asUser(TermuxScripts.startServices)
        assertEquals(0, r.exit, r.stderr)
        assertTrue("crush server started" in r.stdout, r.stdout)
        assertTrue(asUser("kill -0 $old").exit != 0, "old server should be gone")
    }

    @Test
    fun `a socket without a live server is stale and gets replaced`() {
        setup()
        assertEquals(0, asUser(TermuxScripts.startServices).exit)
        val old = Files.readString(app.resolve("server.pid")).trim()
        assertEquals(0, asUser("kill -9 $old; sleep 0.5; [ -S '${app.resolve("crush.sock")}' ]").exit, "socket file should survive a kill -9")
        val t = transport()
        val sock = app.resolve("crush.sock").toString()
        val launcher = CrushServerLauncher(
            t, sock, app.resolve("bin/crush").toString(),
            env = mapOf("HOME" to home.toString(), "XDG_CONFIG_HOME" to "$home/.config", "XDG_DATA_HOME" to "$home/.local/share", "CRUSH_DISABLE_METRICS" to "1"),
            startTimeoutMs = 20_000,
        )
        runBlocking { launcher.ensureStarted(sock) { healthy(t) } }
        assertTrue(healthy(t))
    }

    private class MemStamp : SetupStamp {
        var key: String? = null
        override fun load() = key
        override fun save(key: String) { this.key = key }
    }

    private fun countServers(): Int {
        val sock = app.resolve("crush.sock")
        // The pattern is assembled at run time so this script's own command line cannot match it.
        val out = asUser(
            "A='server --host unix://'; B='$sock'; P=\"\$A\$B\"; n=0; " +
                "for f in /proc/[0-9]*/cmdline; do c=\$(tr '\\0' ' ' < \"\$f\" 2>/dev/null) || continue; " +
                "case \"\$c\" in *\"\$P\"*) n=\$((n+1));; esac; done; echo \$n",
        )
        return out.stdout.trim().toInt()
    }

    @Test
    fun `an old install without stamps is repaired by the keeper and strays are stopped`() {
        setup()
        assertEquals(0, asUser(TermuxScripts.startServices).exit)
        val sock = app.resolve("crush.sock")
        // State of the phone bug: old config, sshd running with it, no stamps, and an orphaned
        // server (socket unlinked) next to the one that owns the new socket.
        val cfg = app.resolve("sshd_config")
        Files.writeString(cfg, Files.readString(cfg).replace("AllowTcpForwarding local", "AllowTcpForwarding no"))
        asUser("rm -f '${app.resolve("sshd.applied")}' '${app.resolve("setup.version")}' '$sock'")
        val second = asUser("nohup '${app.resolve("bin/crush")}' server --host 'unix://$sock' >/dev/null 2>&1 < /dev/null & sleep 1.5; echo started")
        assertEquals(0, second.exit, second.stderr)
        assertEquals(2, countServers())

        val runner = object : TermuxRunner {
            override suspend fun run(script: String, timeoutMs: Long): TermuxResult = asUser(script).let { TermuxResult(it.exit, it.stdout, it.stderr) }
        }
        val pub = Files.readString(Path.of("$clientKey.pub")).trim()
        val appKey = object : dev.ilgax.crushmobile.domain.profile.AppKey {
            override fun identity() = throw UnsupportedOperationException()
            override fun publicKeyOpenSsh() = pub
            override fun fingerprint() = "x"
            override fun regenerate() {}
        }
        val stamp = MemStamp()
        val keeper = TermuxSetupKeeper(runner, appKey, dev.ilgax.crushmobile.transport.InMemoryKnownHostsStore(), stamp, appVersionCode = 7, sshPort = port)
        var announced = 0
        assertTrue(runBlocking { keeper.ensureCurrent { announced++ } })
        assertEquals(1, announced)
        assertEquals(TermuxSetupPolicy.key(7), stamp.key)
        assertEquals(TermuxScripts.SETUP_VERSION.toString(), Files.readString(app.resolve("setup.version")).trim())
        assertEquals(1, countServers(), "strays must be stopped")
        assertTrue(healthy(transport()), "the repaired sshd must forward the socket")
        // a second connect needs no Termux round trip at all
        assertTrue(!runBlocking { keeper.ensureCurrent { announced++ } })
        assertEquals(1, announced)
    }
}
