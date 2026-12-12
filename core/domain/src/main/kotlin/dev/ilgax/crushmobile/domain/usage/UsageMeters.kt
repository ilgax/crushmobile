package dev.ilgax.crushmobile.domain.usage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.math.BigDecimal
import java.time.OffsetDateTime
import kotlin.math.max
import kotlin.math.min

/**
 * One allowance a provider reports (D74; Crush `internal/usage/usage.go` `Meter`): what it covers, how much is left,
 * and when it refills. [left] up to 1 is a fraction of the limit; larger values are a raw amount, such as a credit balance.
 */
public data class UsageMeter(
    val group: String = "",
    val label: String = "",
    val short: String = "",
    val left: Double = 0.0,
    /** Epoch millis of the refill, or null when the provider does not say. */
    val resetAtMillis: Long? = null,
) {
    public val isFraction: Boolean get() = left <= 1
    public val spent: Double get() = min(max(1 - left, 0.0), 1.0)
    public val percentUsed: Int get() = Math.round(spent * 100).toInt()
    public val name: String get() = if (group.isEmpty()) label else "$group · $label"

    /** The provider's compact tag, otherwise its label. */
    public val tag: String get() = short.ifEmpty { label }

    /** The TUI header's segment: "5h 42%" for a share, "Credits 12.5" for an amount (Go `%g`). */
    public fun headerSegment(): String = if (isFraction) "$tag $percentUsed%" else "$tag ${UsageFormat.g(left)}"

    /** The TUI sidebar's line (`Meter.Summary`), with the refill time relative to [nowMillis]. */
    public fun summary(nowMillis: Long): String = buildString {
        append(name).append(": ")
        if (isFraction) append("$percentUsed% used") else append(UsageFormat.g(left)).append(" left")
        resetAtMillis?.let { append(" · resets ").append(UsageFormat.until(it - nowMillis)) }
    }
}

/** `oauth.UsageSpec` (`internal/oauth/spec.go`): where a provider reports its plan quota and how to read it. */
public data class UsageSpec(
    val url: String,
    val method: String = "",
    val body: String = "",
    val groups: String = "",
    val groupLabel: String = "",
    val meters: String = "",
    val title: String = "",
    val window: String = "",
    val modelGroups: Map<String, String> = emptyMap(),
    val label: String = "",
    val remaining: String = "",
    val reset: String = "",
    val spentPercent: String = "",
) {
    internal val groupLabelPath get() = groupLabel.ifEmpty { "displayName" }
    internal val metersPath get() = meters.ifEmpty { "buckets" }
    internal val labelPath get() = label.ifEmpty { "displayName" }
    internal val titleOr get() = title.ifEmpty { "Remaining" }
    internal val windowPath get() = window.ifEmpty { "window" }
    internal val remainingPath get() = remaining.ifEmpty { "remainingFraction" }
    internal val resetPath get() = reset.ifEmpty { "resetTime" }

    public companion object {
        /** The provider's `usage` object of the workspace config; null when absent or without a url. */
        public fun fromJson(e: JsonElement?): UsageSpec? {
            val o = e as? JsonObject ?: return null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val url = s("url").ifEmpty { return null }
            val groups = (o["model_groups"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty()
            return UsageSpec(
                url, s("method"), s("body"), s("groups"), s("group_label"), s("meters"), s("title"), s("window"),
                groups, s("label"), s("remaining"), s("reset"), s("spent_percent"),
            )
        }
    }
}

/** Number and time formatting the TUI uses for credits and meters. */
public object UsageFormat {
    /** `common.FormatCredits`: an integer with comma thousands separators. */
    public fun credits(n: Int): String {
        val s = n.toString()
        if (n < 1000) return s
        val sb = StringBuilder()
        var first = s.length % 3
        if (first == 0) first = 3
        for (i in s.indices) {
            if (i > 0 && i == first) { sb.append(','); first += 3 }
            sb.append(s[i])
        }
        return sb.toString()
    }

    /** Go's `%g` with the shortest representation: exponent form when the exponent is below -4 or at least 6 (`1e+06`). */
    public fun g(v: Double): String {
        if (v.isNaN()) return "NaN"
        if (v.isInfinite()) return if (v > 0) "+Inf" else "-Inf"
        if (v == 0.0) return if (1.0 / v < 0) "-0" else "0"
        val neg = v < 0
        val bd = BigDecimal(java.lang.Double.toString(Math.abs(v))).stripTrailingZeros()
        val digits = bd.unscaledValue().toString()
        val nd = digits.length
        val dp = nd - bd.scale() // decimal point position within digits
        val exp = dp - 1
        val body = if (exp < -4 || exp >= 6) {
            val mant = if (nd > 1) digits[0] + "." + digits.substring(1) else digits
            val ae = Math.abs(exp)
            mant + "e" + (if (exp < 0) "-" else "+") + (if (ae < 10) "0$ae" else "$ae")
        } else if (dp <= 0) {
            "0." + "0".repeat(-dp) + digits
        } else if (dp >= nd) {
            digits + "0".repeat(dp - nd)
        } else digits.substring(0, dp) + "." + digits.substring(dp)
        return if (neg) "-$body" else body
    }

    /** `usage.humanUntil`: "in 4h 17m", "in 6d 23h", "now". */
    public fun until(millis: Long): String {
        var d = millis / 1000 // whole seconds, as Go's time.Duration arithmetic on larger units
        if (millis <= 0) return "now"
        val day = 86_400L
        val parts = mutableListOf<String>()
        if (d >= day) { parts += "${d / day}d"; d -= (d / day) * day }
        if (d >= 3600) { parts += "${d / 3600}h"; d -= (d / 3600) * 3600 }
        if (parts.size < 2 && d >= 60) parts += "${d / 60}m"
        return "in " + parts.joinToString(" ")
    }
}

/** The pieces of Crush's usage report: parsing a response with a [UsageSpec], and choosing the meters a model draws from. */
public object UsageParser {
    /**
     * `usage.Fetch`'s parsing half. The spec's paths are gjson paths in Crush; this reads the subset plugins use: dotted keys
     * (`\.` escapes a dot), array indexes, `*` and `?` in keys, `#` (length, or `#.key` over every element) and `@this`.
     * Throws [IOException] when the response is not JSON or holds no meters.
     */
    public fun parse(payload: String, spec: UsageSpec): List<UsageMeter> {
        val doc = try { kotlinx.serialization.json.Json.parseToJsonElement(payload) } catch (e: Exception) { throw IOException("usage endpoint sent no JSON") }
        val meters = mutableListOf<UsageMeter>()
        if (spec.groups.isNotEmpty()) {
            for (group in iterate(doc, spec.groups)) {
                meters += collect(group, spec, string(get(group, spec.groupLabelPath)))
            }
        } else meters += collect(doc, spec, "")
        if (meters.isEmpty()) throw IOException("usage endpoint reported no meters")
        return meters
    }

    private fun collect(raw: JsonElement, spec: UsageSpec, group: String): List<UsageMeter> = iterate(raw, spec.metersPath).map { item ->
        var left = float(get(item, spec.remainingPath))
        if (spec.spentPercent.isNotEmpty()) left = max(0.0, 1 - float(get(item, spec.spentPercent)) / 100)
        val label = string(get(item, spec.labelPath)).ifEmpty { spec.titleOr }
        val reset = string(get(item, spec.resetPath))
        val at = if (reset.isEmpty()) null else runCatching { OffsetDateTime.parse(reset).toInstant().toEpochMilli() }.getOrNull()
        UsageMeter(group, label, string(get(item, spec.windowPath)), left, at)
    }

    /** The values a path names: an array yields its elements, an object itself, `.` or empty means the document. */
    private fun iterate(raw: JsonElement, path: String): List<JsonElement> {
        if (path.isEmpty() || path == ".") return if (raw is JsonArray) raw.toList() else listOf(raw)
        return when (val r = get(raw, path)) {
            is JsonArray -> r.toList()
            is JsonObject -> listOf(r)
            else -> emptyList()
        }
    }

    /** gjson `Result.String()`. */
    private fun string(e: JsonElement?): String = when (e) {
        null, JsonNull -> ""
        is JsonPrimitive -> e.content
        else -> e.toString()
    }

    /** gjson `Result.Float()`: a number, a numeric string, or true as 1; anything else 0. */
    private fun float(e: JsonElement?): Double = when {
        e !is JsonPrimitive || e is JsonNull -> 0.0
        e.isString -> e.content.trim().toDoubleOrNull() ?: 0.0
        e.content == "true" -> 1.0
        else -> e.content.toDoubleOrNull() ?: 0.0
    }

    internal fun get(root: JsonElement, path: String): JsonElement? = walk(root, split(path))

    private fun split(path: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < path.length) {
            val c = path[i]
            if (c == '\\' && i + 1 < path.length) { sb.append(path[i + 1]); i += 2; continue }
            if (c == '.') { out += sb.toString(); sb.clear() } else sb.append(c)
            i++
        }
        out += sb.toString()
        return out
    }

    private fun walk(e: JsonElement?, segs: List<String>): JsonElement? {
        if (e == null) return null
        if (segs.isEmpty()) return e
        val s = segs[0]
        val rest = segs.drop(1)
        if (s == "@this") return walk(e, rest)
        return when (e) {
            is JsonObject -> {
                val hit = e[s] ?: if (s.any { it == '*' || it == '?' }) {
                    val re = Regex(s.map { when (it) { '*' -> ".*"; '?' -> "."; else -> Regex.escape(it.toString()) } }.joinToString(""))
                    e.entries.firstOrNull { re.matches(it.key) }?.value
                } else null
                walk(hit, rest)
            }
            is JsonArray -> when {
                s == "#" -> if (rest.isEmpty()) JsonPrimitive(e.size) else JsonArray(e.mapNotNull { walk(it, rest) })
                else -> walk(s.toIntOrNull()?.let { e.getOrNull(it) }, rest)
            }
            else -> null
        }
    }

    /** `usage.GroupForModel`: the lowercase group label substring the spec maps [modelId] to (longest prefix wins), or "". */
    public fun groupForModel(spec: UsageSpec?, modelId: String): String {
        if (spec == null || spec.modelGroups.isEmpty() || modelId.isEmpty()) return ""
        val model = modelId.lowercase()
        val prefix = spec.modelGroups.keys.sortedWith(compareBy<String> { -it.length }.thenBy { it })
            .firstOrNull { model.startsWith(it.lowercase()) } ?: return ""
        return spec.modelGroups.getValue(prefix).lowercase()
    }

    /** `usage.ForModel`: the meters that apply to [modelId]; a spec with no mapping reports one plan-wide allowance. */
    public fun forModel(meters: List<UsageMeter>, spec: UsageSpec?, modelId: String): List<UsageMeter> {
        if (spec == null || spec.modelGroups.isEmpty()) return meters
        val group = groupForModel(spec, modelId)
        if (group.isEmpty()) return emptyList()
        val matched = meters.filter { it.group.lowercase().contains(group) }
        return matched.ifEmpty { meters }
    }
}
