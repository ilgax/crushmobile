package dev.ilgax.crushmobile.domain.session

/** How full a session's context window is (D50). */
public enum class ContextLevel { Normal, Warning, Critical }

/**
 * The number the Crush TUI shows in its header: `(completion tokens + prompt tokens) / context window of the
 * session's model * 100`, cut to a whole percent (`internal/ui/model/header.go` in v0.105.0). A "~" is added
 * when Crush marks the usage as estimated.
 */
public object ContextUsage {
    /** Whole percent (not capped, it can pass 100); null when the window is unknown. */
    public fun percent(promptTokens: Long, completionTokens: Long, contextWindow: Long?): Int? {
        if (contextWindow == null || contextWindow <= 0) return null
        return ((completionTokens + promptTokens).toDouble() / contextWindow * 100).toInt()
    }

    public fun level(percent: Int): ContextLevel = when {
        percent >= 95 -> ContextLevel.Critical
        percent >= 80 -> ContextLevel.Warning
        else -> ContextLevel.Normal
    }

    /** The text the TUI prints, e.g. `42%` or `~42%`. */
    public fun label(percent: Int, estimated: Boolean): String = (if (estimated) "~" else "") + "$percent%"
}
