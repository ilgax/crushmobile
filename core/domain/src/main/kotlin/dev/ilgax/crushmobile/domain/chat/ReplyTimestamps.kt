package dev.ilgax.crushmobile.domain.chat

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The completion timestamp under a finished reply ("in 12s • 14:05", `AssistantInfoItem` and `config.TimestampFormat`).
 * Crush's `options.tui.timestamps` is `12h`, `24h` or `off` (default `24h`); the app takes the 12 or 24 hour clock from the
 * device and only honours `off`.
 */
public object ReplyTimestamps {
    /** False when the workspace config sets `options.tui.timestamps` to `off`; unset or any other value shows them. */
    public fun enabled(config: JsonElement?): Boolean {
        val tui = ((config as? JsonObject)?.get("options") as? JsonObject)?.get("tui") as? JsonObject
        return (tui?.get("timestamps") as? JsonPrimitive)?.contentOrNull != "off"
    }

    /**
     * [epochSec] as `TimestampFormat.Format`: the time alone, with "Jan 2 " ahead of it on another day and "Jan 2, 2006 "
     * in another year.
     */
    public fun format(epochSec: Long, now: Instant, zone: ZoneId, is24Hour: Boolean): String {
        val t = Instant.ofEpochSecond(epochSec).atZone(zone)
        val n = now.atZone(zone)
        val time = if (is24Hour) "HH:mm" else "h:mm a"
        val layout = when {
            t.year != n.year -> "MMM d, yyyy $time"
            t.monthValue != n.monthValue || t.dayOfMonth != n.dayOfMonth -> "MMM d $time"
            else -> time
        }
        return DateTimeFormatter.ofPattern(layout, Locale.ENGLISH).format(t)
    }
}
