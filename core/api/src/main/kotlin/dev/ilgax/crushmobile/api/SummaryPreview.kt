package dev.ilgax.crushmobile.api

import dev.ilgax.crushmobile.api.model.SummarizePreview
import kotlinx.serialization.json.JsonObject

/**
 * A staged compaction checkpoint (`proto.SummarizePreview`). The server wants the preview back unchanged to accept it,
 * so the raw JSON is kept and sent as is: a field this client does not know about survives the round trip.
 */
public class SummaryPreview(public val raw: JsonObject) {
    public val fields: SummarizePreview by lazy { CrushJson.decodeFromJsonElement(SummarizePreview.serializer(), raw) }

    public val checkpointId: String get() = fields.checkpointId
    public val text: String get() = fields.text
    public val replaced: Long get() = fields.replaced
    public val kept: Long get() = fields.kept
    public val promptTokens: Long get() = fields.promptTokens

    /** The server had nothing to summarize: no checkpoint was written, so there is nothing to accept or discard. */
    public val isEmpty: Boolean get() = checkpointId.isBlank()
}
