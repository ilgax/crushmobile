package dev.ilgax.crushmobile.domain.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiffEngineTest {
    @Test
    fun `single changed line with context`() {
        val d = DiffEngine.diff("a\nb\nc\nd\n", "a\nB\nc\nd\n")
        assertEquals(1, d.additions); assertEquals(1, d.removals)
        assertEquals(
            listOf("a", "b", "B", "c", "d"), d.lines.map { it.text },
        )
        assertEquals(DiffLine.Kind.Removed, d.lines[1].kind)
        assertEquals(DiffLine.Kind.Added, d.lines[2].kind)
        assertEquals(2, d.lines[1].oldNo); assertEquals(2, d.lines[2].newNo)
    }

    @Test
    fun `new file is all additions`() {
        val d = DiffEngine.diff("", "x\ny\n", 0)
        assertEquals(2, d.additions); assertEquals(0, d.removals)
        assertTrue(d.lines.all { it.kind == DiffLine.Kind.Added })
    }

    @Test
    fun `identical text gives an empty diff`() {
        assertTrue(DiffEngine.diff("same\n", "same\n").isEmpty)
    }

    @Test
    fun `distant changes are separated by a gap marker`() {
        val old = (1..30).joinToString("\n") { "l$it" }
        val new = (1..30).joinToString("\n") { if (it == 2 || it == 28) "L$it" else "l$it" }
        val d = DiffEngine.diff(old, new)
        assertEquals(2, d.additions)
        assertTrue(d.lines.any { it.kind == DiffLine.Kind.Hunk })
        assertTrue(d.lines.none { it.text == "l15" })
    }

    @Test
    fun `parses a unified diff`() {
        val d = DiffEngine.parseUnified("--- a/f\n+++ b/f\n@@ -1,2 +1,2 @@\n keep\n-old\n+new\n")
        assertEquals(1, d.additions); assertEquals(1, d.removals)
        assertEquals(listOf(DiffLine.Kind.Hunk, DiffLine.Kind.Context, DiffLine.Kind.Removed, DiffLine.Kind.Added), d.lines.map { it.kind })
        assertEquals(2, d.lines[2].oldNo); assertEquals(2, d.lines[3].newNo)
    }
}
