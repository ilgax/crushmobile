package dev.ilgax.crushmobile.api

import dev.ilgax.crushmobile.api.model.AgentEvent
import dev.ilgax.crushmobile.api.model.ClientSession
import dev.ilgax.crushmobile.api.model.ConfigChanged
import dev.ilgax.crushmobile.api.model.File
import dev.ilgax.crushmobile.api.model.HostThemeState
import dev.ilgax.crushmobile.api.model.LSPEvent
import dev.ilgax.crushmobile.api.model.MCPEvent
import dev.ilgax.crushmobile.api.model.Message
import dev.ilgax.crushmobile.api.model.PermissionModeEvent
import dev.ilgax.crushmobile.api.model.PermissionNotification
import dev.ilgax.crushmobile.api.model.PermissionRequest
import dev.ilgax.crushmobile.api.model.PinentryNotification
import dev.ilgax.crushmobile.api.model.PinentryPromptRequest
import dev.ilgax.crushmobile.api.model.QuestionNotification
import dev.ilgax.crushmobile.api.model.QuestionRequest
import dev.ilgax.crushmobile.api.model.RunComplete
import dev.ilgax.crushmobile.api.model.SSHNotification
import dev.ilgax.crushmobile.api.model.SSHPromptRequest
import dev.ilgax.crushmobile.api.model.Session
import dev.ilgax.crushmobile.api.model.SkillsEvent
import dev.ilgax.crushmobile.api.model.TerminalCall
import dev.ilgax.crushmobile.api.model.ToolProgress
import dev.ilgax.crushmobile.api.model.UpdateAvailable
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The inner `type` of an event: what happened to the thing in the payload. */
public enum class EventAction {
    Created, Updated, Deleted;

    internal companion object {
        fun parse(s: String?): EventAction = when (s) {
            "created" -> Created
            "deleted" -> Deleted
            else -> Updated // "updated" and anything unexpected
        }
    }
}

/**
 * One event from `GET /v1/workspaces/{id}/events`.
 *
 * Wire form (internal/server/events.go `wrapEvent`, internal/pubsub/events.go):
 * `{"type": "<outer>", "payload": {"type": "created|updated|deleted", "payload": {...}}}`.
 * Every outer type uses that inner envelope. Types this client does not know
 * (or whose payload no longer decodes) become [Unknown].
 *
 * [Reconnected] is synthetic: it is never sent by the server, only emitted by
 * [WorkspaceConnection] after the stream was re-established. The server has no
 * replay, so the UI must refetch what it shows.
 */
public sealed interface CrushEvent {
    public data class SessionChanged(val action: EventAction, val session: Session) : CrushEvent

    /** Always the whole message; replace by ID, never append. */
    public data class MessageChanged(val action: EventAction, val message: Message) : CrushEvent

    public data class RunCompleted(val run: RunComplete) : CrushEvent
    public data class AgentNotice(val action: EventAction, val event: AgentEvent) : CrushEvent
    public data class PermissionRequested(val action: EventAction, val request: PermissionRequest) : CrushEvent
    public data class PermissionNotified(val action: EventAction, val notification: PermissionNotification) : CrushEvent
    public data class PermissionModeChanged(val action: EventAction, val event: PermissionModeEvent) : CrushEvent
    public data class QuestionBatchRequested(val action: EventAction, val request: QuestionRequest) : CrushEvent
    public data class QuestionBatchNotified(val action: EventAction, val notification: QuestionNotification) : CrushEvent
    public data class PinentryPromptRequested(val action: EventAction, val request: PinentryPromptRequest) : CrushEvent
    public data class PinentryPromptNotified(val action: EventAction, val notification: PinentryNotification) : CrushEvent
    public data class SshPromptRequested(val action: EventAction, val request: SSHPromptRequest) : CrushEvent
    public data class SshPromptNotified(val action: EventAction, val notification: SSHNotification) : CrushEvent
    public data class FileChanged(val action: EventAction, val file: File) : CrushEvent
    public data class ToolProgressed(val action: EventAction, val progress: ToolProgress) : CrushEvent
    public data class LspChanged(val action: EventAction, val event: LSPEvent) : CrushEvent
    public data class McpChanged(val action: EventAction, val event: MCPEvent) : CrushEvent
    public data class SkillsChanged(val action: EventAction, val event: SkillsEvent) : CrushEvent
    public data class ConfigChangedEvent(val action: EventAction, val event: ConfigChanged) : CrushEvent
    public data class ClientSessionChanged(val action: EventAction, val clientSession: ClientSession) : CrushEvent

    /** `deleted` action means the host theme was cleared (theme == null). */
    public data class HostThemeChanged(val action: EventAction, val state: HostThemeState) : CrushEvent
    public data class UpdateAvailableEvent(val action: EventAction, val update: UpdateAvailable) : CrushEvent

    /** An action the agent asks this client to run in a terminal (only sent to a client that opened its stream with `terminal_host=1`). */
    public data class TerminalCallRequested(val action: EventAction, val call: TerminalCall) : CrushEvent

    /** An outer type this client does not know, or a payload that failed to decode. */
    public data class Unknown(val type: String, val raw: JsonElement) : CrushEvent

    /** Synthetic: the event stream was re-established; refetch sessions and open messages. */
    public data object Reconnected : CrushEvent
}

/** Decodes SSE `data:` lines into [CrushEvent]s. */
public object CrushEventDecoder {
    /** @throws kotlinx.serialization.SerializationException if [data] is not a JSON object with a string `type`. */
    public fun decode(data: String, json: Json = CrushJson): CrushEvent {
        val root = json.parseToJsonElement(data).jsonObject
        val type = root["type"]?.jsonPrimitive?.contentOrNull
            ?: throw kotlinx.serialization.SerializationException("event without type: ${data.take(200)}")
        val payload = root["payload"] ?: return CrushEvent.Unknown(type, root)
        val inner = runCatching { payload.jsonObject }.getOrNull() ?: return CrushEvent.Unknown(type, root)
        val action = EventAction.parse(inner["type"]?.jsonPrimitive?.contentOrNull)
        val body = inner["payload"] ?: return CrushEvent.Unknown(type, root)

        fun <T> p(s: KSerializer<T>): T = json.decodeFromJsonElement(s, body)

        return try {
            when (type) {
                "session" -> CrushEvent.SessionChanged(action, p(Session.serializer()))
                "message" -> CrushEvent.MessageChanged(action, p(Message.serializer()))
                "run_complete" -> CrushEvent.RunCompleted(p(RunComplete.serializer()))
                "agent_event" -> CrushEvent.AgentNotice(action, p(AgentEvent.serializer()))
                "permission_request" -> CrushEvent.PermissionRequested(action, p(PermissionRequest.serializer()))
                "permission_notification" -> CrushEvent.PermissionNotified(action, p(PermissionNotification.serializer()))
                "permission_mode_changed" -> CrushEvent.PermissionModeChanged(action, p(PermissionModeEvent.serializer()))
                "question_batch_request" -> CrushEvent.QuestionBatchRequested(action, p(QuestionRequest.serializer()))
                "question_batch_notification" -> CrushEvent.QuestionBatchNotified(action, p(QuestionNotification.serializer()))
                "pinentry_prompt_request" -> CrushEvent.PinentryPromptRequested(action, p(PinentryPromptRequest.serializer()))
                "pinentry_prompt_notification" -> CrushEvent.PinentryPromptNotified(action, p(PinentryNotification.serializer()))
                "ssh_prompt_request" -> CrushEvent.SshPromptRequested(action, p(SSHPromptRequest.serializer()))
                "ssh_prompt_notification" -> CrushEvent.SshPromptNotified(action, p(SSHNotification.serializer()))
                "file" -> CrushEvent.FileChanged(action, p(File.serializer()))
                "tool_progress" -> CrushEvent.ToolProgressed(action, p(ToolProgress.serializer()))
                "lsp_event" -> CrushEvent.LspChanged(action, p(LSPEvent.serializer()))
                "mcp_event" -> CrushEvent.McpChanged(action, p(MCPEvent.serializer()))
                "skills_event" -> CrushEvent.SkillsChanged(action, p(SkillsEvent.serializer()))
                "config_changed" -> CrushEvent.ConfigChangedEvent(action, p(ConfigChanged.serializer()))
                "client_session" -> CrushEvent.ClientSessionChanged(action, p(ClientSession.serializer()))
                "host_theme" -> CrushEvent.HostThemeChanged(action, p(HostThemeState.serializer()))
                "update_available" -> CrushEvent.UpdateAvailableEvent(action, p(UpdateAvailable.serializer()))
                "terminal_call" -> CrushEvent.TerminalCallRequested(action, p(TerminalCall.serializer()))
                else -> CrushEvent.Unknown(type, root)
            }
        } catch (e: kotlinx.serialization.SerializationException) {
            CrushEvent.Unknown(type, root)
        } catch (e: IllegalArgumentException) {
            CrushEvent.Unknown(type, root)
        }
    }
}
