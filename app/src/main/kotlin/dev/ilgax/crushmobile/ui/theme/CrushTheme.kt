package dev.ilgax.crushmobile.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import dev.ilgax.crushmobile.theme.CrushPalette
import dev.ilgax.crushmobile.theme.ThemeResolver

/** Colors Material 3 has no slot for: status colors, diff colors and the raw Crush palette. */
@Immutable
class CrushExtras(val palette: CrushPalette) {
    val success = Color(palette.success)
    val warning = Color(palette.warning)
    val danger = Color(palette.destructive)
    val info = Color(palette.info)
    val busy = Color(palette.busy)
    val attention = Color(palette.attention)
    val yolo = Color(palette.yolo)
    val diffAddFg = Color(palette.diffInsertFg)
    val diffAddBg = Color(palette.diffInsertCodeBg)
    val diffAddGutter = Color(palette.diffInsertGutterBg)
    val diffDelFg = Color(palette.diffDeleteFg)
    val diffDelBg = Color(palette.diffDeleteCodeBg)
    val diffDelGutter = Color(palette.diffDeleteGutterBg)
    val codeBg = Color(palette.bgLeastVisible)
    val dark: Boolean = Color(palette.bgBase).luminance() < 0.5f
}

val LocalCrush = compositionLocalOf { CrushExtras(ThemeResolver.default) }

/** Material 3 object for the Crush extras, next to `MaterialTheme.colorScheme`. */
val MaterialTheme.crush: CrushExtras
    @Composable get() = LocalCrush.current

private fun onColor(c: Color) = if (c.luminance() > 0.5f) Color(0xFF111114) else Color(0xFFFFFFFF)

/** Maps a Crush palette onto a Material 3 color scheme (D26). */
fun CrushPalette.toColorScheme(): ColorScheme {
    val bg = Color(bgBase)
    val primary = Color(primary)
    val secondary = Color(secondary)
    val tertiary = Color(accent)
    val error = Color(error)
    val dark = bg.luminance() < 0.5f
    val fg = Color(fgBase)
    fun tint(c: Color, amount: Float) = lerp(bg, c, amount)
    val surfaceLow = lerp(bg, Color(bgLeastVisible), 0.5f)
    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = primary, onPrimary = Color(onPrimary),
        primaryContainer = tint(primary, 0.30f), onPrimaryContainer = fg, inversePrimary = primary,
        secondary = secondary, onSecondary = onColor(secondary),
        secondaryContainer = tint(secondary, 0.24f), onSecondaryContainer = fg,
        tertiary = tertiary, onTertiary = onColor(tertiary),
        tertiaryContainer = tint(tertiary, 0.24f), onTertiaryContainer = fg,
        background = bg, onBackground = fg, surface = bg, onSurface = fg,
        surfaceVariant = Color(bgLeastVisible), onSurfaceVariant = Color(fgSubtle), surfaceTint = primary,
        inverseSurface = fg, inverseOnSurface = bg,
        error = error, onError = onColor(error), errorContainer = tint(error, 0.28f), onErrorContainer = fg,
        outline = Color(fgMoreSubtle), outlineVariant = Color(separator), scrim = Color.Black,
        surfaceBright = Color(bgLessVisible), surfaceDim = bg,
        surfaceContainerLowest = bg, surfaceContainerLow = surfaceLow, surfaceContainer = Color(bgLeastVisible),
        surfaceContainerHigh = Color(bgLessVisible), surfaceContainerHighest = Color(bgMostVisible),
    )
}

private val Mono = FontFamily.Monospace

val CrushTypography = Typography().let { t ->
    t.copy(
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = t.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp),
        bodyMedium = t.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
        labelSmall = t.labelSmall.copy(fontWeight = FontWeight.Medium),
    )
}

val CrushShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp),
)

/** Monospace text style used for code, commands and diffs. */
val CodeStyle = TextStyle(fontFamily = Mono, fontSize = 13.sp, lineHeight = 18.sp)

/** The app theme: [palette] is what Crush itself would show for the open workspace. */
@Composable
fun CrushTheme(palette: CrushPalette = ThemeResolver.default, content: @Composable () -> Unit) {
    val scheme = remember(palette) { palette.toColorScheme() }
    val extras = remember(palette) { CrushExtras(palette) }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val c = WindowCompat.getInsetsController(window, view)
            c.isAppearanceLightStatusBars = !extras.dark
            c.isAppearanceLightNavigationBars = !extras.dark
        }
    }
    CompositionLocalProvider(LocalCrush provides extras) {
        MaterialTheme(colorScheme = scheme, typography = CrushTypography, shapes = CrushShapes, content = content)
    }
}
