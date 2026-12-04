package dev.ilgax.crushmobile.theme

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThemeResolverTest {
    private fun cfg(s: String) = Json.parseToJsonElement(s)

    @Test
    fun `all seven built-in themes are present`() {
        assertEquals(
            listOf("charmtone-panther", "gruvbox-dark", "keanu", "kitt", "rose-pine", "rose-pine-dawn", "rose-pine-moon"),
            CrushThemes.names,
        )
        CrushThemes.names.forEach { assertEquals(it, ThemeResolver.resolve(it).name) }
    }

    @Test
    fun `alias and case resolve`() {
        assertSame(CrushThemes.CHARMTONE_PANTHER, ThemeResolver.resolve("charmtone"))
        assertSame(CrushThemes.GRUVBOX_DARK, ThemeResolver.resolve("Gruvbox-Dark"))
    }

    @Test
    fun `unknown or missing falls back to charmtone-panther`() {
        assertSame(CrushThemes.CHARMTONE_PANTHER, ThemeResolver.resolve(null))
        assertSame(CrushThemes.CHARMTONE_PANTHER, ThemeResolver.resolve("my-own-theme"))
        assertSame(CrushThemes.CHARMTONE_PANTHER, ThemeResolver.fromConfig(null))
    }

    @Test
    fun `reads active_theme from the config`() {
        val c = cfg("""{"options":{"tui":{"active_theme":"rose-pine-moon"}}}""")
        assertEquals("rose-pine-moon", ThemeResolver.activeThemeName(c))
        assertSame(CrushThemes.ROSE_PINE_MOON, ThemeResolver.fromConfig(c))
    }

    @Test
    fun `legacy theme string is used only without active_theme`() {
        assertEquals("kitt", ThemeResolver.activeThemeName(cfg("""{"options":{"tui":{"theme":"kitt"}}}""")))
        assertEquals(
            "keanu",
            ThemeResolver.activeThemeName(cfg("""{"options":{"tui":{"active_theme":"keanu","theme":"kitt"}}}""")),
        )
        // a user theme table is an object, not a name
        assertNull(ThemeResolver.activeThemeName(cfg("""{"options":{"tui":{"theme":{"x":{"base":"charmtone"}}}}}""")))
    }

    @Test
    fun `missing sections give null`() {
        assertNull(ThemeResolver.activeThemeName(cfg("{}")))
        assertNull(ThemeResolver.activeThemeName(cfg("""{"options":{}}""")))
        assertNull(ThemeResolver.activeThemeName(cfg("""{"options":5}""")))
    }

    @Test
    fun `palette values are opaque ARGB`() {
        CrushThemes.byName.values.forEach { assertTrue(it.bgBase ushr 24 == 0xFFL, it.name) }
    }
}
