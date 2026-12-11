package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.model.SelectedModel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The reasoning line of the TUI sidebar (`internal/ui/model/sidebar.go` modelInfo): nothing for a model that cannot
 * reason; "Thinking On" / "Thinking Off" for one without effort levels (from the `think` setting); otherwise
 * "Reasoning <Effort>" with the selected effort, or the model's default.
 */
public object ReasoningLabel {
    /** [model] is the catalog entry of the session's model, [cfg] the selection. */
    public fun of(model: JsonElement?, cfg: SelectedModel?): String? {
        val reasoning = (model as? JsonObject)?.get("reasoning") as? JsonObject ?: return null
        val thinking = (reasoning["thinking"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        // catwalk Model.CanReason: any thinking kind but "never".
        if (thinking.isEmpty() || thinking == "never") return null
        val levels = (reasoning["effort_levels"] as? JsonArray).orEmpty()
        if (levels.isEmpty()) return if (cfg?.think == true) "Thinking On" else "Thinking Off"
        val effort = cfg?.reasoningEffort?.takeIf { it.isNotBlank() }
            ?: (reasoning["default_effort_level"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return null
        return "Reasoning " + formatEffort(effort)
    }

    /** `common.FormatReasoningEffort`: "xhigh" is "X-High", anything else title-cased. */
    public fun formatEffort(effort: String): String =
        if (effort == "xhigh") "X-High" else effort.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
}
