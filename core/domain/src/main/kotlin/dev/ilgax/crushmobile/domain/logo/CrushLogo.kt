package dev.ilgax.crushmobile.domain.logo

import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.pow
import kotlin.random.Random

/**
 * Port of Crush v1.0.0's logo (`internal/ui/logo`: `Render`, `letterforms.go`, `rand.go`), Crush only
 * (no Hypercrush). Produces the logo as rows of text, one character per terminal cell, plus a role per cell
 * so the UI can colour it like the TUI (field, title gradient, "Charm" text, version).
 */

/** What a cell is for; the UI maps a role to a theme colour (D69). */
public object LogoRole {
    public const val NONE: Char = ' '
    /** Diagonal stripes (`FieldColor`). */
    public const val FIELD: Char = 'F'
    /** Block letters, coloured by the title gradient `TitleColorA` to `TitleColorB`. */
    public const val TITLE: Char = 'T'
    /** "Charm™" (`CharmColor`). */
    public const val CHARM: Char = 'C'
    /** Version text (`VersionColor`). */
    public const val VERSION: Char = 'V'
}

/**
 * A rendered logo. [rows] and [roles] have the same shape: `roles[i][j]` is the [LogoRole] of `rows[i][j]`.
 * Cell `j` of a [LogoRole.TITLE] run is at gradient position `j - titleStart` of [titleWidth] cells.
 */
public class LogoGrid(
    public val rows: List<String>,
    public val roles: List<String>,
    public val titleStart: Int,
    public val titleWidth: Int,
)

/** Go's `cachedRandN`: one random number per range size, drawn once and then kept. */
public class LogoRandom(private val nextInt: (Int) -> Int = { Random.nextInt(it) }) {
    private val cache = HashMap<Int, Int>()

    @Synchronized
    public fun cachedRandN(n: Int): Int = cache.getOrPut(n) { nextInt(n) }
}

public object CrushLogo {
    private const val DIAG = "╱"
    private const val CHARM = " Charm™"
    private const val SPACING = 1
    private const val LEFT_WIDTH = 6

    /** The one random source of the app run: the stretched letter is picked once per app start. */
    public val appRandom: LogoRandom = LogoRandom()

    /**
     * Go's `Render`. [compact] is the sidebar version (never stretched), otherwise the wide one for the main
     * pane, truncated to [width] cells when [width] > 0. With [stretch] false no letter is stretched.
     */
    public fun render(
        version: String,
        compact: Boolean,
        width: Int = 0,
        stretch: Boolean = true,
        random: LogoRandom = appRandom,
    ): LogoGrid {
        val letterforms = listOf(::letterC, ::letterR, ::letterU, ::letterSAlt, ::letterH)
        val stretchIndex = if (!compact && stretch) random.cachedRandN(letterforms.size) else -1
        val crush = renderWord(stretchIndex, random, letterforms)
        val crushWidth = crush.maxOf { it.length }

        val maxVersionWidth = crushWidth - CHARM.length - 1
        val ver = truncate(version, maxVersionWidth)
        val gap = max(0, crushWidth - CHARM.length - ver.length)
        val meta = CHARM + " ".repeat(gap) + ver
        val metaRoles = LogoRole.CHARM.toString().repeat(CHARM.length) + " ".repeat(gap) + LogoRole.VERSION.toString().repeat(ver.length)
        val titleRoles = LogoRole.TITLE.toString().repeat(crushWidth)
        val block = listOf(meta) + crush
        val blockRoles = listOf(metaRoles) + crush.map { titleRoles }

        if (compact) {
            val field = DIAG.repeat(crushWidth)
            val fieldRoles = LogoRole.FIELD.toString().repeat(crushWidth)
            return LogoGrid(
                rows = listOf(field, field) + block + listOf(field, ""),
                roles = listOf(fieldRoles, fieldRoles) + blockRoles + listOf(fieldRoles, ""),
                titleStart = 0, titleWidth = crushWidth,
            )
        }

        val fieldHeight = block.size
        val rightWidth = max(15, width - crushWidth - LEFT_WIDTH - 2) // 2 for the gap.
        val rows = ArrayList<String>()
        val roles = ArrayList<String>()
        // The Go fields end with a newline, so both are one row taller than the title block (a blank last row).
        for (i in 0..fieldHeight) {
            val row = StringBuilder()
            val role = StringBuilder()
            fun put(text: String, r: Char) { row.append(text); role.append(r.toString().repeat(text.length)) }
            if (i < fieldHeight) {
                put(DIAG.repeat(LEFT_WIDTH), LogoRole.FIELD)
                put(" ", LogoRole.NONE)
                row.append(block[i]); role.append(blockRoles[i])
                put(" ", LogoRole.NONE)
                val w = rightWidth - i
                put(DIAG.repeat(w), LogoRole.FIELD)
                put(" ".repeat(rightWidth - w), LogoRole.NONE)
            } else {
                put(" ".repeat(LEFT_WIDTH + 1 + crushWidth + 1 + rightWidth), LogoRole.NONE)
            }
            val r = row.toString()
            if (width > 0 && r.length > width) { rows += r.take(width); roles += role.toString().take(width) } else { rows += r; roles += role.toString() }
        }
        return LogoGrid(rows, roles, titleStart = LEFT_WIDTH + 1, titleWidth = crushWidth)
    }

    /** Go's `ansi.Truncate(s, n, "…")`. */
    private fun truncate(s: String, n: Int): String = when {
        n <= 0 -> ""
        s.length <= n -> s
        else -> s.take(n - 1) + "…"
    }

    // --- letterforms.go ---

    private class Props(val width: Int, val minStretch: Int, val maxStretch: Int, val stretch: Boolean)

    /** Go's `joinLetterform` / `lipgloss.JoinHorizontal(Top, ...)`: blocks padded to their own width, top aligned. */
    private fun join(blocks: List<List<String>>): List<String> {
        val height = blocks.maxOf { it.size }
        val widths = blocks.map { b -> b.maxOf { it.length } }
        return List(height) { row ->
            buildString {
                blocks.forEachIndexed { i, b -> append((b.getOrNull(row) ?: "").padEnd(widths[i])) }
            }
        }
    }

    /** Go's `stretchLetterformPart`: [part] repeated its width (or, stretched, a cached random 'min..max' times). */
    private fun stretchPart(part: List<String>, p: Props, random: LogoRandom): List<String> {
        var lo = p.minStretch
        var hi = p.maxStretch
        if (hi < lo) { val t = lo; lo = hi; hi = t }
        val n = if (p.stretch) random.cachedRandN(hi - lo) + lo else p.width
        return join(List(n) { part })
    }

    internal fun letterC(stretch: Boolean, random: LogoRandom): List<String> = join(listOf(
        listOf("▄", "█", ""),
        stretchPart(listOf("▀", "", "▀", ""), Props(4, 7, 12, stretch), random),
    ))

    internal fun letterR(stretch: Boolean, random: LogoRandom): List<String> = join(listOf(
        listOf("█", "█", "▀", ""),
        stretchPart(listOf("▀", "▀", ""), Props(3, 7, 12, stretch), random),
        listOf("▄", "▄", "▀", ""),
    ))

    internal fun letterU(stretch: Boolean, random: LogoRandom): List<String> {
        val side = listOf("█", "█", "")
        return join(listOf(side, stretchPart(listOf("", "", "▀", ""), Props(3, 7, 12, stretch), random), side))
    }

    internal fun letterSAlt(stretch: Boolean, random: LogoRandom): List<String> = join(listOf(
        listOf("▄", "▀", "▀", ""),
        stretchPart(listOf("▀", "▀", "▀", ""), Props(3, 7, 12, stretch), random),
        listOf("▀", "█", ""),
    ))

    internal fun letterH(stretch: Boolean, random: LogoRandom): List<String> {
        val side = listOf("█", "█", "▀")
        return join(listOf(side, stretchPart(listOf("", "▀", ""), Props(3, 8, 12, stretch), random), side))
    }

    /** Go's `renderWord` with spacing 1: letters joined by a space column, then trimmed like `strings.TrimSpace`. */
    private fun renderWord(stretchIndex: Int, random: LogoRandom, letterforms: List<(Boolean, LogoRandom) -> List<String>>): List<String> {
        val rendered = letterforms.mapIndexed { i, f -> f(i == stretchIndex, random) }
        val spaced = rendered.flatMapIndexed { i, l -> if (i == 0) listOf(l) else listOf(listOf(" ".repeat(SPACING)), l) }
        return join(spaced).joinToString("\n").trim().split("\n")
    }

    // --- styles.ApplyForegroundGrad: lipgloss.Blend1D (CIELAB, go-colorful) ---

    /** [steps] opaque RGB colours (0xRRGGBB) from [from] to [to], blended in CIELAB like lipgloss `Blend1D`. */
    public fun gradient(steps: Int, from: Int, to: Int): IntArray {
        if (steps <= 0) return IntArray(0)
        if (steps == 1) return intArrayOf(from)
        val a = lab(from)
        val b = lab(to)
        return IntArray(steps) { i ->
            val t = i.toDouble() / (steps - 1)
            fromLab(a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1]), a[2] + t * (b[2] - a[2]))
        }
    }

    private val WHITE = doubleArrayOf(0.95047, 1.0, 1.08883)

    private fun linear(v: Int): Double {
        val c = (v and 0xFF) / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun delinear(v: Double): Double = if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1.0 / 2.4) - 0.055

    private fun labF(t: Double): Double = if (t > 6.0 * 6.0 * 6.0 / (29.0 * 29.0 * 29.0)) cbrt(t) else t / 3.0 / (6.0 / 29.0).pow(2) + 4.0 / 29.0

    private fun labFinv(t: Double): Double = if (t > 6.0 / 29.0) t * t * t else 3.0 * (6.0 / 29.0).pow(2) * (t - 4.0 / 29.0)

    private fun lab(rgb: Int): DoubleArray {
        val r = linear(rgb shr 16); val g = linear(rgb shr 8); val b = linear(rgb)
        val x = 0.4124564 * r + 0.3575761 * g + 0.1804375 * b
        val y = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b
        val z = 0.0193339 * r + 0.1191920 * g + 0.9503041 * b
        val fy = labF(y / WHITE[1])
        return doubleArrayOf(1.16 * fy - 0.16, 5.0 * (labF(x / WHITE[0]) - fy), 2.0 * (fy - labF(z / WHITE[2])))
    }

    private fun fromLab(l: Double, a: Double, b: Double): Int {
        val l2 = (l + 0.16) / 1.16
        val x = WHITE[0] * labFinv(l2 + a / 5.0)
        val y = WHITE[1] * labFinv(l2)
        val z = WHITE[2] * labFinv(l2 - b / 2.0)
        val r = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
        val g = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z
        val bl = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z
        fun c(v: Double): Int = (delinear(v).coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
        return (c(r) shl 16) or (c(g) shl 8) or c(bl)
    }
}
