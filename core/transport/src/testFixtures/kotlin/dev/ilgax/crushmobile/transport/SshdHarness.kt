package dev.ilgax.crushmobile.transport

import org.junit.jupiter.api.Assumptions
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Which password-style methods the harness's sshd offers (besides public key). */
enum class PasswordMode { None, PasswordOnly, KeyboardInteractiveOnly, Both }

/**
 * Starts a throw-away OpenSSH server on 127.0.0.1 with key-only auth (or, with a
 * [PasswordMode], also password / keyboard-interactive for the local user [PASSWORD_USER],
 * created with `useradd` when missing and left in place; needs root, else the test skips)
 * and a freshly generated client key. Skips the calling test (via JUnit assumptions)
 * when sshd / ssh-keygen are not available.
 */
class SshdHarness private constructor(private val dir: Path, val port: Int, private var process: Process) : Closeable {
    val clientKey: Path = dir.resolve("client_ed25519")
    val hostPublicKey: String get() = Files.readString(dir.resolve("host_ed25519.pub")).trim()
    val user: String = System.getProperty("user.name") ?: "root"

    /** Known-hosts line for the generated host key. */
    val knownHostsLine: String
        get() = "[127.0.0.1]:$port " + hostPublicKey.split(" ").take(2).joinToString(" ")

    fun config(remoteSocketPath: String = "/nonexistent", user: String = this.user) = SshConfig(
        host = "127.0.0.1", port = port, user = user, remoteSocketPath = remoteSocketPath,
        connectTimeoutMs = 10_000, keepAliveIntervalMs = 2_000, keepAliveMaxMissed = 2,
    )

    fun identity(): SshIdentity = FileKeyIdentity(clientKey)

    /** Authorizes one more public key (an `authorized_keys` line) for login. */
    fun authorize(publicKeyLine: String) {
        Files.writeString(dir.resolve("authorized_keys"), publicKeyLine + "\n", java.nio.file.StandardOpenOption.APPEND)
    }

    /** A valid private key that sshd does not know. */
    fun unauthorizedIdentity(): SshIdentity {
        val f = dir.resolve("other_ed25519")
        if (!Files.exists(f)) run(dir, "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", f.toString())
        return FileKeyIdentity(f)
    }

    /** Stops sshd, generates a new host key and starts sshd again on the same port. */
    fun restartWithNewHostKey() {
        stop()
        Files.delete(dir.resolve("host_ed25519")); Files.delete(dir.resolve("host_ed25519.pub"))
        run(dir, "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", dir.resolve("host_ed25519").toString())
        process = launch(dir, port)
        waitListening(process, dir, port)
    }

    private fun stop() {
        process.destroy()
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
    }

    override fun close() {
        process.destroy()
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
        dir.toFile().deleteRecursively()
    }

    companion object {
        const val SSHD = "/usr/sbin/sshd"

        const val PASSWORD_USER = "crushtest"
        const val PASSWORD = "s3cret-Pa55"

        fun startOrSkip(passwords: PasswordMode = PasswordMode.None): SshdHarness {
            Assumptions.assumeTrue(Files.isExecutable(Path.of(SSHD)), "sshd not installed")
            // sshd refuses to start without its privilege-separation directory.
            val privsep = Path.of("/run/sshd")
            if (!Files.isDirectory(privsep)) try { Files.createDirectories(privsep) } catch (_: Exception) { }
            Assumptions.assumeTrue(Files.isDirectory(privsep), "/run/sshd missing and not creatable")

            if (passwords != PasswordMode.None) ensurePasswordUser()
            val dir = Files.createTempDirectory("sshd-test")
            run(dir, "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", dir.resolve("host_ed25519").toString())
            run(dir, "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", dir.resolve("client_ed25519").toString())
            Files.copy(dir.resolve("client_ed25519.pub"), dir.resolve("authorized_keys"))
            if (passwords != PasswordMode.None) {
                // sshd reads authorized_keys as the (unprivileged) login user.
                run(dir, "chmod", "755", dir.toString())
                run(dir, "chmod", "644", dir.resolve("authorized_keys").toString())
            }
            // Passwords need PAM for keyboard-interactive; plain password auth works without it.
            val pam = passwords != PasswordMode.None && Files.exists(Path.of("/etc/pam.d/sshd"))
            val pw = if (passwords == PasswordMode.PasswordOnly || passwords == PasswordMode.Both) "yes" else "no"
            val kbd = if (passwords == PasswordMode.KeyboardInteractiveOnly || passwords == PasswordMode.Both) "yes" else "no"
            val port = ServerSocket(0).use { it.localPort }
            val cfg = dir.resolve("sshd_config")
            Files.writeString(
                cfg,
                """
                Port $port
                ListenAddress 127.0.0.1
                HostKey ${dir.resolve("host_ed25519")}
                PidFile ${dir.resolve("sshd.pid")}
                AuthorizedKeysFile ${dir.resolve("authorized_keys")}
                PasswordAuthentication $pw
                KbdInteractiveAuthentication $kbd
                PubkeyAuthentication yes
                AllowStreamLocalForwarding yes
                StrictModes no
                PermitRootLogin prohibit-password
                UsePAM ${if (pam) "yes" else "no"}
                LogLevel ERROR
                """.trimIndent() + "\n",
            )
            val p = launch(dir, port)
            waitListening(p, dir, port)
            return SshdHarness(dir, port, p)
        }

        private fun launch(dir: Path, port: Int): Process =
            ProcessBuilder(SSHD, "-D", "-e", "-f", dir.resolve("sshd_config").toString(), "-p", port.toString())
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve("sshd.log").toFile())
                .start()

        private fun waitListening(p: Process, dir: Path, port: Int) {
            val deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline) {
                if (!p.isAlive) {
                    val log = runCatching { Files.readString(dir.resolve("sshd.log")) }.getOrDefault("")
                    dir.toFile().deleteRecursively()
                    skip("sshd exited: $log")
                }
                try {
                    Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 200) }
                    return
                } catch (_: Exception) {
                    Thread.sleep(50)
                }
            }
            p.destroyForcibly()
            skip("sshd did not start listening")
        }

        private fun ensurePasswordUser() {
            Assumptions.assumeTrue(System.getProperty("user.name") == "root", "password tests need root to use a local test user")
            val exists = ProcessBuilder("id", PASSWORD_USER).redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() == 0 }
            val tmp = Files.createTempDirectory("pwuser")
            try {
                if (!exists) run(tmp, "useradd", "-m", "-s", "/bin/sh", PASSWORD_USER)
                val p = ProcessBuilder("chpasswd").redirectErrorStream(true).start()
                p.outputStream.use { it.write("$PASSWORD_USER:$PASSWORD\n".toByteArray()) }
                val out = p.inputStream.readBytes().decodeToString()
                check(p.waitFor() == 0) { "chpasswd failed: $out" }
            } catch (e: Exception) {
                skip("cannot create the password test user: ${e.message}")
            } finally { tmp.toFile().deleteRecursively() }
        }

        private fun skip(msg: String): Nothing = throw org.opentest4j.TestAbortedException(msg)

        private fun run(dir: Path, vararg cmd: String) {
            val p = ProcessBuilder(*cmd).directory(dir.toFile()).redirectErrorStream(true).start()
            val out = p.inputStream.readBytes().decodeToString()
            check(p.waitFor() == 0) { "${cmd.joinToString(" ")} failed: $out" }
        }
    }
}
