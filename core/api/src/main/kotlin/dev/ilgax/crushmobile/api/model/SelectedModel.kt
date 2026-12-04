package dev.ilgax.crushmobile.api.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Hand-written counterpart of Go's `config.SelectedModel`. protogen maps types
 * from other packages to `JsonElement` (so `AgentInfo.modelCfg` and the
 * generated `AgentSetSessionModelRequest.model` stay untyped); this class types
 * the one request that needs it. Decode `modelCfg` with
 * `CrushJson.decodeFromJsonElement(SelectedModel.serializer(), element)`.
 */
@Serializable
public data class SelectedModel(
    /** The model id as used by the provider API. */
    @SerialName("model") val model: String,
    /** Provider id, a key of the providers config. */
    @SerialName("provider") val provider: String,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
    @SerialName("think") val think: Boolean = false,
    @SerialName("max_tokens") val maxTokens: Long = 0L,
    @SerialName("temperature") val temperature: Double? = null,
    @SerialName("top_p") val topP: Double? = null,
    @SerialName("top_k") val topK: Long? = null,
    @SerialName("frequency_penalty") val frequencyPenalty: Double? = null,
    @SerialName("presence_penalty") val presencePenalty: Double? = null,
    @SerialName("provider_options") val providerOptions: JsonElement? = null,
)
