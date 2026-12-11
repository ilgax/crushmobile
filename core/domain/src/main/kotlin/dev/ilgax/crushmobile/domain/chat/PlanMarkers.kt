package dev.ilgax.crushmobile.domain.chat

/**
 * The markers Plan mode's final reply carries (`internal/plan/markers.go`). A marker only counts alone on its line
 * (optionally in inline-code backticks); the app never shows one ([strip]) and draws the plan between them as a card.
 */
public object PlanMarkers {
    public const val START: String = "<!-- CRUSH_PLAN_START -->"
    public const val READY: String = "<!-- CRUSH_PLAN_READY -->"

    /** The start marker is on its own line: the reply is a plan (it may still be streaming). */
    public fun startPresent(text: String?): Boolean = present(text, START)

    /** The ready marker is on its own line: the plan is complete. */
    public fun readyPresent(text: String?): Boolean = present(text, READY)

    private fun present(text: String?, marker: String): Boolean =
        text != null && text.contains(marker) && text.split("\n").any { markerLine(it, marker) }

    private fun markerLine(line: String, marker: String): Boolean = line.trim().trim('`').trim() == marker

    /** Removes both markers (`StripMarkers`); a mention inside prose stays, and a fence wrapping only a marker goes with it. */
    public fun strip(text: String): String = stripMarker(stripMarker(text, START), READY)

    private fun stripMarker(text: String, marker: String): String {
        if (!text.contains(marker)) return text
        val lines = text.split("\n")
        val kept = ArrayList<String>(lines.size)
        var inFence = false
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (markerLine(line, marker)) {
                // Drop a fence pair wrapping only the marker.
                if (inFence && kept.isNotEmpty() && isFence(kept.last()) && i + 1 < lines.size && isFence(lines[i + 1])) {
                    kept.removeAt(kept.lastIndex)
                    i++
                    inFence = false
                }
                i++
                continue
            }
            if (isFence(line)) inFence = !inFence
            kept += line
            i++
        }
        return kept.joinToString("\n")
    }

    private fun isFence(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.startsWith("```")) return false
        val info = trimmed.substring(3).trimStart('`')
        return info.none { it == '`' || it == ' ' }
    }
}
