package dev.ilgax.crushmobile.domain.mention

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GitConfigTest {
    @Test
    fun `reads core excludesfile`() {
        assertEquals("~/.gi", GitConfig.excludesFile("[user]\n name = a\n[core]\n\texcludesfile = ~/.gi\n"))
        assertEquals("/x", GitConfig.excludesFile("[CORE]\nExcludesFile=/x # c\n"))
        assertEquals("/b", GitConfig.excludesFile("[core]\nexcludesfile=/a\n[core]\nexcludesfile=/b"))
        assertEquals("/q y", GitConfig.excludesFile("[core]\nexcludesfile = \"/q y\"\n"))
    }

    @Test
    fun `ignores other sections`() {
        assertEquals("", GitConfig.excludesFile("[other]\nexcludesfile=/a\n[core \"x\"]\nexcludesfile=/b\n"))
        assertEquals("", GitConfig.excludesFile(""))
        assertEquals("", GitConfig.excludesFile("# [core]\nexcludesfile=/a"))
    }
}
