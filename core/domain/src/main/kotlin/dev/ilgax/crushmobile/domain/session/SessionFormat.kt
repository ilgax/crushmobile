package dev.ilgax.crushmobile.domain.session

import java.util.Locale

/** Number formats of the TUI sidebar (`common.formatTokensAndCost`). */
public object SessionFormat {
    /** 950 -> "950", 12_300 -> "12.3K", 12_000 -> "12K", 1_500_000 -> "1.5M". */
    public fun tokens(n: Long): String {
        val s = when {
            n >= 1_000_000 -> String.format(Locale.ROOT, "%.1fM", n / 1_000_000.0)
            n >= 1_000 -> String.format(Locale.ROOT, "%.1fK", n / 1_000.0)
            else -> n.toString()
        }
        return s.replace(".0K", "K").replace(".0M", "M")
    }

    /** "$0.12". */
    public fun cost(c: Double): String = String.format(Locale.ROOT, "$%.2f", c)
}
