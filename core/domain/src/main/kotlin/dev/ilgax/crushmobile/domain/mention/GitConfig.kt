package dev.ilgax.crushmobile.domain.mention

/**
 * Reads `core.excludesfile` from the text of a git config file, as Crush asks go-git for it
 * (`cfg.Raw.Section("core").Options.Get("excludesfile")`): section and key names ignore case, the last value wins, a
 * `[core "x"]` subsection is not `[core]`. Quotes and `#` or `;` comments are understood; a line that is not a header or an
 * assignment is skipped. Returns "" when there is none (go-git's empty string).
 */
internal object GitConfig {
    fun excludesFile(text: String): String {
        var inCore = false
        var value = ""
        for (raw in text.split("\n")) {
            val line = goTrimSpace(raw)
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("[")) {
                val end = line.indexOf(']')
                if (end < 0) { inCore = false; continue }
                inCore = line.substring(1, end).trim().equals("core", ignoreCase = true)
                val rest = line.substring(end + 1).trim()
                if (inCore && rest.isNotEmpty() && !rest.startsWith("#") && !rest.startsWith(";")) assignment(rest)?.let { (k, v) -> if (k.equals("excludesfile", true)) value = v }
                continue
            }
            if (!inCore) continue
            assignment(line)?.let { (k, v) -> if (k.equals("excludesfile", true)) value = v }
        }
        return value
    }

    private fun assignment(line: String): Pair<String, String>? {
        val eq = line.indexOf('=')
        if (eq < 0) return null
        val key = line.substring(0, eq).trim()
        if (key.isEmpty() || !key[0].isLetter()) return null
        return key to unquote(line.substring(eq + 1))
    }

    private fun unquote(raw: String): String {
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        val s = raw.trim()
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length -> {
                    sb.append(when (val n = s[i + 1]) { 'n' -> '\n'; 't' -> '\t'; 'b' -> '\b'; else -> n })
                    i++
                }
                c == '"' -> quoted = !quoted
                !quoted && (c == '#' || c == ';') -> break
                else -> sb.append(c)
            }
            i++
        }
        return if (quoted) sb.toString() else sb.toString().trimEnd()
    }
}
