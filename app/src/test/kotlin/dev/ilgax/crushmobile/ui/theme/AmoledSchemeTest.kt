package dev.ilgax.crushmobile.ui.theme

import androidx.compose.ui.graphics.Color
import dev.ilgax.crushmobile.theme.CrushThemes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class AmoledSchemeTest {
    private val dark = CrushThemes.CHARMTONE_PANTHER

    private fun surfaces(s: androidx.compose.material3.ColorScheme) = listOf(
        s.background, s.surface, s.surfaceDim, s.surfaceBright, s.surfaceVariant, s.inverseOnSurface,
        s.surfaceContainerLowest, s.surfaceContainerLow, s.surfaceContainer, s.surfaceContainerHigh, s.surfaceContainerHighest,
    )

    @Test fun `amoled makes the background and plain surfaces black on a dark palette`() {
        val s = dark.toColorScheme(amoled = true)
        for (c in listOf(s.background, s.surface, s.surfaceDim, s.surfaceContainerLowest, s.inverseOnSurface)) assertEquals(Color.Black, c)
    }

    @Test fun `amoled keeps the card containers grey and distinct from the background`() {
        val plain = dark.toColorScheme()
        val s = dark.toColorScheme(amoled = true)
        assertEquals(plain.surfaceContainer, s.surfaceContainer)
        assertEquals(plain.surfaceContainerHigh, s.surfaceContainerHigh)
        assertEquals(plain.surfaceContainerHighest, s.surfaceContainerHighest)
        assertEquals(plain.surfaceVariant, s.surfaceVariant)
        assertNotEquals(Color.Black, s.surfaceContainer)
        assertNotEquals(Color.Black, s.surfaceContainerLow)
    }

    @Test fun `a container equal to the old background is lifted`() {
        val p = dark.copy(bgLeastVisible = dark.bgBase)
        val s = p.toColorScheme(amoled = true)
        assertNotEquals(Color.Black, s.surfaceContainer)
        assertNotEquals(Color.Black, s.surfaceVariant)
    }

    @Test fun `light palettes and the default ignore the setting`() {
        val light = CrushThemes.ROSE_PINE_DAWN
        assertEquals(surfaces(light.toColorScheme()), surfaces(light.toColorScheme(amoled = true)))
        assertEquals(surfaces(dark.toColorScheme()), surfaces(dark.toColorScheme(amoled = false)))
        assertNotEquals(Color.Black, dark.toColorScheme().background)
    }
}
