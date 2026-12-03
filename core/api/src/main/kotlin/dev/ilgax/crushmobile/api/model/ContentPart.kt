package dev.ilgax.crushmobile.api.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Hand-written counterpart of Go's `proto.ContentPart` interface.
 *
 * Wire form (internal/proto/message.go, `MarshalParts` / `UnmarshalParts`):
 * `{"type": "<tag>", "data": {...}}` with tags `reasoning`, `text`,
 * `image_url`, `binary`, `tool_call`, `tool_result`, `finish`,
 * `shell_command`, `sub_agent_report`. The payload classes are generated in
 * Proto.kt; this file only provides the union. Tags this client does not know
 * decode to [Unknown] instead of failing the whole message.
 */
@Serializable(with = ContentPartSerializer::class)
public sealed interface ContentPart {
    public data class Reasoning(val value: ReasoningContent) : ContentPart
    public data class Text(val value: TextContent) : ContentPart
    public data class ImageUrl(val value: ImageURLContent) : ContentPart
    public data class Binary(val value: BinaryContent) : ContentPart
    public data class ToolCallPart(val value: ToolCall) : ContentPart
    public data class ToolResultPart(val value: ToolResult) : ContentPart
    public data class FinishPart(val value: Finish) : ContentPart
    public data class Shell(val value: ShellCommand) : ContentPart
    public data class SubAgent(val value: SubAgentReport) : ContentPart
    public data class Unknown(val type: String, val data: JsonElement?) : ContentPart
}

public object ContentPartSerializer : KSerializer<ContentPart> {
    override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

    override fun deserialize(decoder: Decoder): ContentPart {
        val jd = decoder as? JsonDecoder ?: throw SerializationException("ContentPart is JSON only")
        val obj = jd.decodeJsonElement().jsonObject
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: ""
        val data = obj["data"]
        val json = jd.json
        fun <T> dec(s: KSerializer<T>): T = json.decodeFromJsonElement(s, data ?: JsonObject(emptyMap()))
        return try {
            when (type) {
                "reasoning" -> ContentPart.Reasoning(dec(ReasoningContent.serializer()))
                "text" -> ContentPart.Text(dec(TextContent.serializer()))
                "image_url" -> ContentPart.ImageUrl(dec(ImageURLContent.serializer()))
                "binary" -> ContentPart.Binary(dec(BinaryContent.serializer()))
                "tool_call" -> ContentPart.ToolCallPart(dec(ToolCall.serializer()))
                "tool_result" -> ContentPart.ToolResultPart(dec(ToolResult.serializer()))
                "finish" -> ContentPart.FinishPart(dec(Finish.serializer()))
                "shell_command" -> ContentPart.Shell(dec(ShellCommand.serializer()))
                "sub_agent_report" -> ContentPart.SubAgent(dec(SubAgentReport.serializer()))
                else -> ContentPart.Unknown(type, data)
            }
        } catch (e: SerializationException) {
            ContentPart.Unknown(type, data)
        }
    }

    override fun serialize(encoder: Encoder, value: ContentPart) {
        val je = encoder as? JsonEncoder ?: throw SerializationException("ContentPart is JSON only")
        val json = je.json
        fun <T> wrap(type: String, s: KSerializer<T>, v: T): JsonObject = buildJsonObject {
            put("type", type)
            put("data", json.encodeToJsonElement(s, v))
        }
        val out: JsonElement = when (value) {
            is ContentPart.Reasoning -> wrap("reasoning", ReasoningContent.serializer(), value.value)
            is ContentPart.Text -> wrap("text", TextContent.serializer(), value.value)
            is ContentPart.ImageUrl -> wrap("image_url", ImageURLContent.serializer(), value.value)
            is ContentPart.Binary -> wrap("binary", BinaryContent.serializer(), value.value)
            is ContentPart.ToolCallPart -> wrap("tool_call", ToolCall.serializer(), value.value)
            is ContentPart.ToolResultPart -> wrap("tool_result", ToolResult.serializer(), value.value)
            is ContentPart.FinishPart -> wrap("finish", Finish.serializer(), value.value)
            is ContentPart.Shell -> wrap("shell_command", ShellCommand.serializer(), value.value)
            is ContentPart.SubAgent -> wrap("sub_agent_report", SubAgentReport.serializer(), value.value)
            is ContentPart.Unknown -> buildJsonObject {
                put("type", JsonPrimitive(value.type))
                value.data?.let { put("data", it) }
            }
        }
        je.encodeJsonElement(out)
    }
}

/** Convenience accessors mirroring the Go helpers on `proto.Message`. */
public val Message.text: String
    get() = parts.firstNotNullOfOrNull { (it as? ContentPart.Text)?.value?.text } ?: ""

public val Message.toolCalls: List<ToolCall>
    get() = parts.mapNotNull { (it as? ContentPart.ToolCallPart)?.value }

public val Message.toolResults: List<ToolResult>
    get() = parts.mapNotNull { (it as? ContentPart.ToolResultPart)?.value }

public val Message.finish: Finish?
    get() = parts.firstNotNullOfOrNull { (it as? ContentPart.FinishPart)?.value }
