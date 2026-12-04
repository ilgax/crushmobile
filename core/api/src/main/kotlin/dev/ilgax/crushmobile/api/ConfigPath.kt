package dev.ilgax.crushmobile.api

/**
 * Dotted config paths as `config/set` and `config/remove` take them (the server edits the JSON
 * file with sjson). A map key such as a provider id or MCP server name may contain characters
 * with a meaning in such paths, so each segment is escaped.
 */
public object ConfigPath {
    /** Characters sjson treats specially in a path segment; each gets a backslash. */
    private const val SPECIAL = ".*?\\|#@:"

    public fun escape(segment: String): String = buildString {
        for (c in segment) {
            if (c in SPECIAL) append('\\')
            append(c)
        }
    }

    /** Joins already-known [segments] (map keys, field names) into one path, escaping each. */
    public fun of(vararg segments: String): String = segments.joinToString(".") { escape(it) }

    /** Fills the `*` and `[]`-free template (e.g. `providers.*.base_url`) with the map keys in [keys], in order. */
    public fun bind(template: String, vararg keys: String): String {
        var i = 0
        return template.split('.').joinToString(".") { seg ->
            if (seg == "*") escape(keys.getOrNull(i++) ?: error("missing key for $template")) else seg
        }
    }
}
