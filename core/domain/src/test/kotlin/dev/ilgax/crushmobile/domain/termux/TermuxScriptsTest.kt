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
        Files.writeString(src.resolve("crush"), "#!/bin/sh\necho 'crush version 1.0.0'\n")
        src.resolve("crush").toFile().setExecutable(true)
        val asset = TermuxScripts.CRUSH_ASSET
        assertEquals(0, sh("tar -czf '${rel.resolve(asset)}' -C '${tmp.resolve("pkg")}' crush_x", tmp).exit)
        val sum = checksum ?: sh("sha256sum '${rel.resolve(asset)}'", tmp).stdout.substringBefore(' ')
        Files.writeString(
            rel.resolve("checksums.txt"),
            "deadbeef  crush_1.0.0_Linux_arm64.tar.gz\n" + (if (listed) "$sum  $asset\n" else "") + "cafe  $asset.sbom.json\n",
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
        assertEquals("crush version 1.0.0", sh("'$bin' --version", home).stdout.trim())
        assertNoDownloadLeftovers(home)
    }

    private fun assertNoDownloadLeftovers(home: Path) {
        assertFalse(Files.exists(home.resolve(".crush-mobile/download.part")))
        assertFalse(Files.exists(home.resolve(".crush-mobile/download.total")))
        assertFalse(Files.exists(home.resolve(".crush-mobile/download.asset")))
    }

    private fun partial(home: Path, bytes: ByteArray, asset: String = TermuxScripts.CRUSH_ASSET) {
        val app = Files.createDirectories(home.resolve(".crush-mobile"))
        Files.write(app.resolve("download.part"), bytes)
        Files.writeString(app.resolve("download.asset"), asset)
    }

    @Test
    fun `installCrush resumes a partial download`() {
        haveTools()
        val home = Files.createDirectories(tmp.resolve("home"))
        val rel = fakeRelease()
        val full = Files.readAllBytes(rel.resolve(TermuxScripts.CRUSH_ASSET))
        partial(home, full.copyOf(full.size / 2))
        val r = sh(TermuxScripts.installCrush(base = "file://$rel"), home)
        assertEquals(0, r.exit, r.stderr)
        assertTrue(r.stdout.contains("Resuming at ${full.size / 2} bytes"), r.stdout)
        assertTrue(r.stdout.contains("Checksum verified"))
        assertNoDownloadLeftovers(home)
    }

    @Test
    fun `installCrush drops a partial download of another release`() {
        haveTools()
        val home = Files.createDirectories(tmp.resolve("home"))
        val rel = fakeRelease()
        partial(home, ByteArray(40) { 7 }, asset = "crush_0.104.0_Android_arm64.tar.gz")
        val r = sh(TermuxScripts.installCrush(base = "file://$rel"), home)
        assertEquals(0, r.exit, r.stderr)
        assertFalse(r.stdout.contains("Resuming"))
        assertNoDownloadLeftovers(home)
    }

    @Test
    fun `installCrush keeps the partial file when the download keeps failing`() {
        haveTools()
        val home = Files.createDirectories(tmp.resolve("home"))
        val rel = fakeRelease()
        Files.delete(rel.resolve(TermuxScripts.CRUSH_ASSET))
        partial(home, ByteArray(40) { 7 })
        val r = sh(TermuxScripts.installCrush(base = "file://$rel"), home, mapOf("RETRY_PAUSE" to "0"))
        assertTrue(r.exit != 0)
        assertTrue(r.stdout.contains("retrying (4/5)"), r.stdout)
        assertTrue(r.stderr.contains("Download failed after 5 attempts"), r.stderr)
        assertEquals(40L, Files.size(home.resolve(".crush-mobile/download.part")))
        assertFalse(Files.exists(home.resolve(".crush-mobile/download.total")))
    }

    @Test
    fun `a corrupt resumed download fails the checksum once, then installs fresh`() {
        haveTools()
        val home = Files.createDirectories(tmp.resolve("home"))
        val rel = fakeRelease()
        val full = Files.readAllBytes(rel.resolve(TermuxScripts.CRUSH_ASSET))
        partial(home, ByteArray(full.size / 2) { 7 })
        val first = sh(TermuxScripts.installCrush(base = "file://$rel"), home)
        assertEquals(3, first.exit)
        assertNoDownloadLeftovers(home)
        val second = sh(TermuxScripts.installCrush(base = "file://$rel"), home)
        assertEquals(0, second.exit, second.stderr)
        assertNoDownloadLeftovers(home)
    }

    @Test
    fun `downloadProgress reports the total and the partial file size`() {
        val home = Files.createDirectories(tmp.resolve("home"))
        val app = Files.createDirectories(home.resolve(".crush-mobile"))
        assertEquals("total=\ngot=0", sh(TermuxScripts.downloadProgress, home).stdout.trim())
        Files.writeString(app.resolve("download.total"), "1000")
        Files.write(app.resolve("download.part"), ByteArray(250))
        val out = sh(TermuxScripts.downloadProgress, home).stdout
        assertEquals("total=1000\ngot=250", out.trim())
        assertEquals(0.25f, TermuxScripts.parseDownloadProgress(out))
    }

    @Test
    fun `parseDownloadProgress is null without a total and clamps to one`() {
        assertEquals(null, TermuxScripts.parseDownloadProgress("total=\ngot=10\n"))
        assertEquals(null, TermuxScripts.parseDownloadProgress("total=0\ngot=10\n"))
        assertEquals(null, TermuxScripts.parseDownloadProgress("garbage"))
        assertEquals(0f, TermuxScripts.parseDownloadProgress("total=10\ngot=0\n"))
        assertEquals(1f, TermuxScripts.parseDownloadProgress("total=10\ngot=99\n"))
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
        assertNoDownloadLeftovers(home)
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
        val parsed = TermuxScripts.parseProbe("user=u0_a1\narch=aarch64\nsshd=1\ncurl=0\ncrush=crush version 1.0.0\nsshd_running=1\n")
        assertEquals("u0_a1", parsed.user); assertTrue(parsed.archSupported); assertTrue(parsed.sshdInstalled)
        assertFalse(parsed.curlInstalled); assertEquals("crush version 1.0.0", parsed.crushVersion); assertTrue(parsed.sshdRunning)
        assertFalse(TermuxScripts.parseProbe("arch=x86_64").archSupported)
    }

    @Test
    fun `probe asks the running server for its version`() {
        assumeTrue(sh("command -v python3", tmp).exit == 0, "python3 not available")
        val home = Files.createDirectories(tmp.resolve("home"))
        val app = Files.createDirectories(home.resolve(".crush-mobile"))
        // a real socket file (the probe tests -S) and a curl that answers like the server
        val bind = ProcessBuilder("python3", "-c", "import socket,sys; s=socket.socket(socket.AF_UNIX); s.bind(sys.argv[1])", app.resolve("crush.sock").toString())
        assertEquals(0, bind.start().waitFor())
        val bin = Files.createDirectories(tmp.resolve("fakebin"))
        Files.writeString(bin.resolve("curl"), "#!/bin/sh\necho '{\"version\": \"v0.105.0\", \"commit\":\"abc\"}'\n")
        bin.resolve("curl").toFile().setExecutable(true)
        val out = sh(TermuxScripts.probe, home, mapOf("PATH" to "$bin:/usr/bin:/bin")).stdout
        assertEquals("v0.105.0", TermuxScripts.parseProbe(out).serverVersion)
    }

    @Test
    fun `probe reports no server version without a socket`() {
        val home = Files.createDirectories(tmp.resolve("home"))
        assertEquals(null, TermuxScripts.parseProbe(sh(TermuxScripts.probe, home).stdout).serverVersion)
    }
}
