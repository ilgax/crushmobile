package dev.ilgax.crushmobile.domain.termux

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class TermuxScriptsTest {
    @TempDir lateinit var tmp: Path

    private class Out(val exit: Int, val stdout: String, val stderr: String)

    private fun sh(script: String, home: Path, env: Map<String, String> = emptyMap()): Out {
        val pb = ProcessBuilder("sh", "-c", script).directory(home.toFile())
        pb.environment()["HOME"] = home.toString()
        pb.environment()["PATH"] = "/usr/sbin:/usr/local/bin:/usr/bin:/bin"
        pb.environment().putAll(env)
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText()
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        return Out(p.exitValue(), out, err)
    }

    private fun haveTools() = listOf("curl", "sha256sum", "tar", "awk", "install", "mktemp").forEach {
        assumeTrue(sh("command -v $it", tmp).exit == 0, "$it not available")
    }

    /** A fake release directory: a tarball with `crush_x/crush` (a script), and a checksums.txt. */
    private fun fakeRelease(checksum: String? = null, listed: Boolean = true): Path {
        val rel = Files.createDirectories(tmp.resolve("release"))
        val src = Files.createDirectories(tmp.resolve("pkg/crush_x"))
        Files.writeString(src.resolve("crush"), "#!/bin/sh\necho 'crush version 0.105.0'\n")
        src.resolve("crush").toFile().setExecutable(true)
        val asset = TermuxScripts.CRUSH_ASSET
        assertEquals(0, sh("tar -czf '${rel.resolve(asset)}' -C '${tmp.resolve("pkg")}' crush_x", tmp).exit)
        val sum = checksum ?: sh("sha256sum '${rel.resolve(asset)}'", tmp).stdout.substringBefore(' ')
        Files.writeString(
            rel.resolve("checksums.txt"),
            "deadbeef  crush_0.105.0_Linux_arm64.tar.gz\n" + (if (listed) "$sum  $asset\n" else "") + "cafe  $asset.sbom.json\n",
        )
        return rel
    }

    @Test
    fun `installCrush verifies the checksum and installs the binary`() {
        haveTools()
        val home = Files.createDirectories(tmp.resolve("home"))
        val rel = fakeRelease()
        val r = sh(TermuxScripts.installCrush(base = "file://$rel"), home)
        assertEquals(0, r.exit, r.stderr)
        assertTrue(r.stdout.contains("Checksum verified"))
        val bin = home.resolve(".crush-mobile/bin/crush")
        assertTrue(Files.isExecutable(bin))
        assertEquals("crush version 0.105.0", sh("'$bin' --version", home).stdout.trim())
    }

    @Test
    fun `installCrush refuses a mismatching download and installs nothing`() {
        haveTools()
        val home = Files.createDirectories(tmp.resolve("home"))
        val rel = fakeRelease(checksum = "0".repeat(64))
        val r = sh(TermuxScripts.installCrush(base = "file://$rel"), home)
        assertEquals(3, r.exit)
        assertTrue(r.stderr.contains("Checksum mismatch"))
        assertFalse(Files.exists(home.resolve(".crush-mobile/bin/crush")))
    }

    @Test
    fun `installCrush refuses when checksums txt has no entry`() {
        haveTools()
        val home = Files.createDirectories(tmp.resolve("home"))
        val rel = fakeRelease(listed = false)
        val r = sh(TermuxScripts.installCrush(base = "file://$rel"), home)
        assertEquals(3, r.exit)
        assertFalse(Files.exists(home.resolve(".crush-mobile/bin/crush")))
    }

    @Test
    fun `sshd config is key only, loopback only and uses its own port`() {
        val cfg = TermuxScripts.sshdConfig(8122)
        assertTrue(cfg.contains("Port 8122"))
        assertTrue(cfg.contains("ListenAddress 127.0.0.1"))
        assertTrue(cfg.contains("PasswordAuthentication no"))
        assertTrue(cfg.contains("AuthenticationMethods publickey"))
        assertTrue(cfg.contains("AuthorizedKeysFile @APP@/authorized_keys"))
        assertTrue(cfg.contains("HostKey @APP@/ssh_host_ecdsa_key"))
        assertFalse(cfg.contains("ListenAddress 0.0.0.0"))
    }

    @Test
    fun `writeSshConfig writes the key, a host key and a config that sshd accepts`() {
        assumeTrue(sh("command -v ssh-keygen && command -v sshd", tmp).exit == 0, "openssh not available")
        assumeTrue(Files.isDirectory(Path.of("/run/sshd")) || runCatching { Files.createDirectories(Path.of("/run/sshd")) }.isSuccess, "/run/sshd")
        val home = Files.createDirectories(tmp.resolve("home"))
        val pub = "ecdsa-sha2-nistp256 AAAAE2VjZHNhLXNoYTItbmlzdHAyNTYAAAAIbmlzdHAyNTY= crush-mobile"
        val r = sh(TermuxScripts.writeSshConfig(pub), home, mapOf("PREFIX" to "/usr"))
        assertEquals(0, r.exit, r.stderr + r.stdout)
        val app = home.resolve(".crush-mobile")
        val auth = Files.readString(app.resolve("authorized_keys"))
        assertEquals("no-agent-forwarding,no-X11-forwarding,no-user-rc $pub\n", auth)
        val cfg = Files.readString(app.resolve("sshd_config"))
        assertTrue(cfg.contains("HostKey $app/ssh_host_ecdsa_key"), cfg)
        assertFalse(cfg.contains("@APP@"))
        val hk = r.stdout.lineSequence().first { it.startsWith("hostkey=") }
        assertTrue(hk.startsWith("hostkey=ecdsa-sha2-nistp256 AAAA"))
        // idempotent: the host key is kept
        val before = Files.readString(app.resolve("ssh_host_ecdsa_key.pub"))
        assertEquals(0, sh(TermuxScripts.writeSshConfig(pub), home, mapOf("PREFIX" to "/usr")).exit)
        assertEquals(before, Files.readString(app.resolve("ssh_host_ecdsa_key.pub")))
    }

    @Test
    fun `writeSshConfig rejects a key with quotes`() {
        assertThrows<IllegalArgumentException> { TermuxScripts.writeSshConfig("ecdsa x'; touch /tmp/x #") }
    }

    @Test
    fun `probe output round trips`() {
        val home = Files.createDirectories(tmp.resolve("home"))
        val p = TermuxScripts.parseProbe(sh(TermuxScripts.probe, home).stdout)
        assertTrue(p.user.isNotBlank())
        assertEquals(null, p.crushVersion)
        assertFalse(p.sshdRunning)
        val parsed = TermuxScripts.parseProbe("user=u0_a1\narch=aarch64\nsshd=1\ncurl=0\ncrush=crush version 0.105.0\nsshd_running=1\n")
        assertEquals("u0_a1", parsed.user); assertTrue(parsed.archSupported); assertTrue(parsed.sshdInstalled)
        assertFalse(parsed.curlInstalled); assertEquals("crush version 0.105.0", parsed.crushVersion); assertTrue(parsed.sshdRunning)
        assertFalse(TermuxScripts.parseProbe("arch=x86_64").archSupported)
    }
}
