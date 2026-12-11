package dev.ilgax.crushmobile.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.domain.logo.CrushLogo
import dev.ilgax.crushmobile.domain.logo.LogoRole

/** What the logo needs from the app: the stretch setting and the connected server's Crush version (D69). */
class LogoOptions(val stretch: Boolean = true, val version: String? = null)

val LocalLogoOptions = compositionLocalOf { LogoOptions() }

/**
 * The Crush terminal app's logo (D69), laid out by [CrushLogo.render] on a grid of terminal cells. Block
 * letters (U+2580 half blocks, full block) and the diagonal stripes are drawn as shapes filling their cell, so
 * there are no gaps whatever monospace font the device has; other characters ("Charm™", the version) are text,
 * one per cell. [compact] is the sidebar variant (drawer); otherwise the wide one (empty states), cut to the
 * available width like the TUI's Width truncation.
 */
@Composable
fun CrushWordmark(modifier: Modifier = Modifier, compact: Boolean = false) {
    val options = LocalLogoOptions.current
    val version = options.version.orEmpty()
    val cs = MaterialTheme.colorScheme
    // Crush's logo colours: field = primary, title = secondary to primary, Charm = secondary, version = primary.
    val field = cs.primary
    val charm = cs.secondary
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val availPx = if (constraints.hasBoundedWidth) constraints.maxWidth else with(density) { 360.dp.roundToPx() }
        val maxCell = with(density) { 8.dp.roundToPx() }
        val plain = remember(version, compact, options.stretch) { CrushLogo.render(version, compact, 0, options.stretch) }
        val needCols = plain.titleStart + plain.titleWidth + 1
        // Whole pixels per cell so rows and half blocks meet exactly; the cell is twice as tall as wide.
        val cellW = minOf(maxCell, availPx / needCols).coerceAtLeast(2)
        val cellH = cellW * 2
        val cols = availPx / cellW
        val grid = remember(version, compact, options.stretch, cols) {
            if (compact) plain else CrushLogo.render(version, compact, cols, options.stretch)
        }
        // The last row is blank in both variants (Go joins a trailing newline); the app spaces itself.
        val rows = remember(grid) { grid.rows.indices.toList().dropLastWhile { grid.rows[it].isBlank() } }
        val gradient = remember(grid, cs.primary, cs.secondary) {
            CrushLogo.gradient(grid.titleWidth, cs.secondary.toArgb() and 0xFFFFFF, cs.primary.toArgb() and 0xFFFFFF)
        }
        val gridCols = rows.maxOf { grid.rows[it].length }
        val widthPx = gridCols * cellW
        val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = with(density) { (cellW / 0.6f).toSp() })
        Canvas(
            Modifier.width(with(density) { widthPx.toDp() }).height(with(density) { (rows.size * cellH).toDp() })
                .semantics { contentDescription = "Crush" },
        ) {
            val stroke = maxOf(1f, cellW * 0.12f)
            rows.forEachIndexed { r, i ->
                val text = grid.rows[i]
                val roles = grid.roles[i]
                val y0 = (r * cellH).toFloat()
                text.forEachIndexed { j, ch ->
                    if (ch == ' ') return@forEachIndexed
                    val x0 = (j * cellW).toFloat()
                    val color = when (roles[j]) {
                        LogoRole.FIELD -> field
                        LogoRole.CHARM -> charm
                        LogoRole.TITLE -> Color(0xFF000000.toInt() or gradient[(j - grid.titleStart).coerceIn(0, gradient.size - 1)])
                        else -> field // version
                    }
                    when (ch) {
                        '█' -> drawRect(color, Offset(x0, y0), Size(cellW.toFloat(), cellH.toFloat()))
                        '▀' -> drawRect(color, Offset(x0, y0), Size(cellW.toFloat(), (cellH / 2).toFloat()))
                        '▄' -> drawRect(color, Offset(x0, y0 + cellH / 2), Size(cellW.toFloat(), (cellH / 2).toFloat()))
                        '╱' -> drawLine(color, Offset(x0, y0 + cellH), Offset(x0 + cellW, y0), stroke, StrokeCap.Butt)
                        else -> {
                            val layout = measurer.measure(ch.toString(), style)
                            drawText(layout, color, Offset(x0 + (cellW - layout.size.width) / 2f, y0 + (cellH - layout.size.height) / 2f))
                        }
                    }
                }
            }
        }
    }
}
