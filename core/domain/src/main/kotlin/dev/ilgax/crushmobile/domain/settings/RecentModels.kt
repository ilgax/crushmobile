package dev.ilgax.crushmobile.domain.settings

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Crush's own list of recently used models (D59): `recent_models` in the merged config, a map from `large` or `small` to
 * at most five `{provider, model}` entries, most recent first. Crush writes it when a model is set through
 * `config/model`; this client stores nothing.
 */
public object RecentModels {
    /** The (provider, model) pairs for [type] that satisfy [available], in Crush's order; entries without both parts are skipped. */
    public fun of(config: JsonElement?, type: String, available: (provider: String, model: String) -> Boolean = { _, _ -> true }): List<Pair<String, String>> {
        val list = ((config as? JsonObject)?.get("recent_models") as? JsonObject)?.get(type) as? JsonArray ?: return emptyList()
        return list.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val p = (o["provider"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val m = (o["model"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (p.isEmpty() || m.isEmpty() || !available(p, m)) null else p to m
        }.distinct()
    }
}
