package dev.ilgax.crushmobile.domain.termux

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class ShizukuSkillTest {
    @TempDir lateinit var tmp: Path

    private class Out(val exit: Int, val stdout: String, val stderr: String)

    private fun sh(script: String, env: Map<String, String> = emptyMap()): Out {
        // Via a file: a non-ASCII `-c` argument is mangled in a POSIX-locale JVM.
        val file = Files.createTempFile(tmp, "script", ".sh")
        Files.writeString(file, script)
        val pb = ProcessBuilder("sh", file.toString()).directory(tmp.toFile())
        pb.environment().remove("XDG_CONFIG_HOME")
        pb.environment().remove("RISH_APPLICATION_ID")
        pb.environment()["HOME"] = tmp.toString()
        pb.environment()["PREFIX"] = tmp.resolve("usr").toString()
        pb.environment()["PATH"] = "/usr/sbin:/usr/local/bin:/usr/bin:/bin"
        pb.environment().putAll(env)
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText()
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        Files.delete(file)
        return Out(p.exitValue(), out, err)
    }

    private val dir get() = tmp.resolve(".config/crush/skills/shizuku")
    private val file get() = dir.resolve("SKILL.md")

    @Test
    fun `install writes a valid skill file`() {
        val r = sh(ShizukuSkill.install)
        assertEquals(0, r.exit, r.stderr)
        assertEquals("skill ok", r.stdout.trim())
        val text = Files.readString(file)
        assertEquals(ShizukuSkill.skillMd, text)
        val lines = text.lines()
        assertEquals("---", lines[0])
        val end = lines.drop(1).indexOf("---") + 1
        assertTrue(end > 1)
        val front = lines.subList(1, end).associate { it.substringBefore(':') to it.substringAfter(": ") }
        assertEquals("shizuku", front["name"])
        assertEquals(dir.fileName.toString(), front["name"])
        val desc = front["description"]!!
        assertTrue(desc.isNotBlank() && desc.length <= 1024)
        assertEquals(ShizukuSkill.MARKER, lines[end + 1])
    }

    @Test
    fun `install honours XDG_CONFIG_HOME`() {
        val xdg = tmp.resolve("xdg")
        assertEquals(0, sh(ShizukuSkill.install, mapOf("XDG_CONFIG_HOME" to xdg.toString())).exit)
        assertTrue(Files.exists(xdg.resolve("crush/skills/shizuku/SKILL.md")))
    }

    @Test
    fun `install is idempotent`() {
        assertEquals(0, sh(ShizukuSkill.install).exit)
        val first = Files.readString(file)
        assertEquals(0, sh(ShizukuSkill.install).exit)
        assertEquals(first, Files.readString(file))
    }

    @Test
    fun `remove deletes the file and the empty directory`() {
        sh(ShizukuSkill.install)
        val r = sh(ShizukuSkill.remove)
        assertEquals(0, r.exit, r.stderr)
        assertEquals("removed", r.stdout.trim())
        assertFalse(Files.exists(file))
        assertFalse(Files.exists(dir))
    }

    @Test
    fun `remove keeps a foreign SKILL md`() {
        Files.createDirectories(dir)
        Files.writeString(file, "---\nname: shizuku\n---\nmine\n")
        val r = sh(ShizukuSkill.remove)
        assertEquals(0, r.exit, r.stderr)
        assertEquals("kept: not ours", r.stdout.trim())
        assertTrue(Files.exists(file))
    }

    @Test
    fun `probe reports nothing on a bare home`() {
        val p = ShizukuSkill.parseProbe(sh(ShizukuSkill.probe).stdout)
        assertEquals(ShizukuProbe(false, null, false), p)
    }

    @Test
    fun `probe finds skill rish and dex`() {
        sh(ShizukuSkill.install)
        Files.writeString(tmp.resolve("rish"), "echo hi\n")
        Files.writeString(tmp.resolve("rish_shizuku.dex"), "x")
        val p = ShizukuSkill.parseProbe(sh(ShizukuSkill.probe).stdout)
        assertTrue(p.skillInstalled)
        assertEquals(tmp.resolve("rish").toString(), p.rishPath)
        assertTrue(p.dexPresent)
    }

    @Test
    fun `probe does not count a foreign skill file`() {
        Files.createDirectories(dir)
        Files.writeString(file, "other\n")
        assertFalse(ShizukuSkill.parseProbe(sh(ShizukuSkill.probe).stdout).skillInstalled)
    }

    @Test
    fun `check prints the output of rish`() {
        Files.writeString(tmp.resolve("rish"), "echo \"uid=2000(shell) app=\$RISH_APPLICATION_ID args=\$*\"\n")
        val r = sh(ShizukuSkill.check)
        assertEquals(0, r.exit, r.stderr)
        assertEquals("uid=2000(shell) app=com.termux args=-c id", r.stdout.trim())
    }

    @Test
    fun `check passes on the exit code of rish`() {
        Files.writeString(tmp.resolve("rish"), "echo 'Shizuku not running' >&2\nexit 3\n")
        val r = sh(ShizukuSkill.check)
        assertEquals(3, r.exit)
        assertTrue(r.stdout.contains("Shizuku not running"))
    }

    @Test
    fun `check without rish exits 2`() {
        val r = sh(ShizukuSkill.check)
        assertEquals(2, r.exit)
        assertEquals("rish not found", r.stdout.trim())
    }

    @Test
    fun `parseProbe reads key value lines`() {
        val p = ShizukuSkill.parseProbe("skill=1\nrish=/a/b/rish\ndex=0\n")
        assertEquals(ShizukuProbe(true, "/a/b/rish", false), p)
        assertNull(ShizukuSkill.parseProbe("rish=\n").rishPath)
    }

    private fun runInstallRish(): RishInstallResult {
        val r = sh(ShizukuSkill.installRish)
        return ShizukuSkill.parseInstallRish(r.exit, r.stdout, r.stderr)
    }

    private fun downloads(): Path = Files.createDirectories(tmp.resolve("storage/downloads"))

    @Test
    fun `installRish without storage access asks for it`() {
        assertEquals(RishInstallResult.NeedsStorage, runInstallRish())
        assertFalse(Files.exists(tmp.resolve("usr/bin/rish")))
    }

    @Test
    fun `installRish with empty Downloads reports missing files`() {
        downloads()
        assertEquals(RishInstallResult.FilesMissing, runInstallRish())
        Files.writeString(downloads().resolve("rish"), "echo hi\n")
        assertEquals(RishInstallResult.FilesMissing, runInstallRish())
    }

    @Test
    fun `installRish copies both files with the right modes and overwrites`() {
        val bin = Files.createDirectories(tmp.resolve("usr/bin"))
        Files.writeString(bin.resolve("rish"), "old\n")
        Files.writeString(bin.resolve("rish_shizuku.dex"), "old")
        bin.resolve("rish_shizuku.dex").toFile().setWritable(false)
        Files.writeString(downloads().resolve("rish"), "echo new\n")
        Files.writeString(downloads().resolve("rish_shizuku.dex"), "dex")
        assertEquals(RishInstallResult.Installed, runInstallRish())
        assertEquals("echo new\n", Files.readString(bin.resolve("rish")))
        assertEquals("dex", Files.readString(bin.resolve("rish_shizuku.dex")))
        assertTrue(Files.isExecutable(bin.resolve("rish")))
        assertEquals("r--------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(bin.resolve("rish_shizuku.dex"))))
        assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(bin.resolve("rish"))))
        // And the probe now finds it.
        assertEquals(bin.resolve("rish").toString(), ShizukuSkill.parseProbe(sh(ShizukuSkill.probe).stdout).rishPath)
    }

    @Test
    fun `installRish finds the newest pair in a subfolder`() {
        val bin = Files.createDirectories(tmp.resolve("usr/bin"))
        val old = Files.createDirectories(downloads().resolve("old export"))
        val new = Files.createDirectories(downloads().resolve("shizuku"))
        Files.writeString(old.resolve("rish"), "echo old\n")
        Files.writeString(old.resolve("rish_shizuku.dex"), "old")
        Files.writeString(new.resolve("rish"), "echo new\n")
        Files.writeString(new.resolve("rish_shizuku.dex"), "new")
        old.resolve("rish_shizuku.dex").toFile().setLastModified(1_000_000_000L)
        new.resolve("rish_shizuku.dex").toFile().setLastModified(2_000_000_000L)
        assertEquals(RishInstallResult.Installed, runInstallRish())
        assertEquals("echo new\n", Files.readString(bin.resolve("rish")))
    }

    @Test
    fun `installRish prefers the rish folder over a newer pair elsewhere`() {
        val bin = Files.createDirectories(tmp.resolve("usr/bin"))
        val pref = Files.createDirectories(downloads().resolve("rish"))
        val other = Files.createDirectories(downloads().resolve("other"))
        Files.writeString(pref.resolve("rish"), "echo pref\n")
        Files.writeString(pref.resolve("rish_shizuku.dex"), "p")
        Files.writeString(other.resolve("rish"), "echo other\n")
        Files.writeString(other.resolve("rish_shizuku.dex"), "o")
        pref.resolve("rish_shizuku.dex").toFile().setLastModified(1_000_000_000L)
        other.resolve("rish_shizuku.dex").toFile().setLastModified(2_000_000_000L)
        assertEquals(RishInstallResult.Installed, runInstallRish())
        assertEquals("echo pref\n", Files.readString(bin.resolve("rish")))
    }

    @Test
    fun `installRish ignores a dex without rish beside it`() {
        Files.writeString(Files.createDirectories(downloads().resolve("x")).resolve("rish_shizuku.dex"), "d")
        assertEquals(RishInstallResult.FilesMissing, runInstallRish())
    }

    @Test
    fun `parseInstallRish maps exit codes and markers`() {
        assertEquals(RishInstallResult.Installed, ShizukuSkill.parseInstallRish(0, "rish=installed\n"))
        assertEquals(RishInstallResult.NeedsStorage, ShizukuSkill.parseInstallRish(10, "rish=need-storage\n"))
        assertEquals(RishInstallResult.FilesMissing, ShizukuSkill.parseInstallRish(11, "rish=missing\n"))
        assertEquals(RishInstallResult.Failed("copy failed"), ShizukuSkill.parseInstallRish(1, "", "copy failed\n"))
        assertEquals(RishInstallResult.Failed("The script failed (exit 1)."), ShizukuSkill.parseInstallRish(1, ""))
    }
}
