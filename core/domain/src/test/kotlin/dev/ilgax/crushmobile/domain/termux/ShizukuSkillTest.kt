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
}
