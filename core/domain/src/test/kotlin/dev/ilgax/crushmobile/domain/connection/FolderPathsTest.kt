package dev.ilgax.crushmobile.domain.connection

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class FolderPathsTest {
    @TempDir lateinit var home: Path

    private fun sh(script: String): Pair<Int, String> {
        val p = ProcessBuilder("sh", "-c", script).also { it.environment()["HOME"] = home.toString() }.start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    @Test fun `home-relative forms are recognised`() {
        assertTrue(FolderPaths.isHomeRelative("~") && FolderPaths.isHomeRelative("~/projects"))
        assertFalse(FolderPaths.isHomeRelative("/abs") || FolderPaths.isHomeRelative("~user/x") || FolderPaths.isHomeRelative("rel"))
    }

    @Test fun `inspect expands tilde and reports whether the folder exists`() {
        assertEquals(0 to "$home\n1\n", sh(FolderPaths.inspectScript("~")))
        assertEquals(0 to "$home\n1\n", sh(FolderPaths.inspectScript("~/")))
        assertEquals(0 to "$home/projects\n0\n", sh(FolderPaths.inspectScript("~/projects")))
        assertFalse(Files.exists(home.resolve("projects")), "inspecting must not create anything")
        Files.createDirectory(home.resolve("projects"))
        assertEquals(0 to "$home/projects\n1\n", sh(FolderPaths.inspectScript("~/projects")))
    }

    @Test fun `absolute paths are checked as typed`() {
        assertEquals(0 to "/nonexistent-dir-xyz\n0\n", sh(FolderPaths.inspectScript("/nonexistent-dir-xyz")))
        assertEquals(0 to "$home\n1\n", sh(FolderPaths.inspectScript(home.toString())))
    }

    @Test fun `create makes the folder with parents and odd names are quoted`() {
        val abs = "$home/my proj/it's \$x"
        assertEquals(0, sh(FolderPaths.createScript(abs)).first)
        assertTrue(Files.isDirectory(Path.of(abs)))
        assertEquals(0 to "$abs\n1\n", sh(FolderPaths.inspectScript("~/my proj/it's \$x")))
    }
}
