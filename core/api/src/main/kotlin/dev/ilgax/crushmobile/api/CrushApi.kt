package dev.ilgax.crushmobile.api

import dev.ilgax.crushmobile.api.model.AgentInfo
import dev.ilgax.crushmobile.api.model.AgentMessage
import dev.ilgax.crushmobile.api.model.AgentSession
import dev.ilgax.crushmobile.api.model.FileTrackerReadRequest
import dev.ilgax.crushmobile.api.model.AgentSetSessionModelRequest
import dev.ilgax.crushmobile.api.model.LSPDiagnosticCounts
import dev.ilgax.crushmobile.api.model.Message
import dev.ilgax.crushmobile.api.model.PermissionGrant
import dev.ilgax.crushmobile.api.model.PermissionGrantResponse
import dev.ilgax.crushmobile.api.model.PermissionRequest
import dev.ilgax.crushmobile.api.model.QuestionAnswer
import dev.ilgax.crushmobile.api.model.QuestionAnswerResponse
import dev.ilgax.crushmobile.api.model.QuestionCancel
import dev.ilgax.crushmobile.api.model.SelectedModel
import dev.ilgax.crushmobile.api.model.Session
import dev.ilgax.crushmobile.api.model.VersionInfo
import dev.ilgax.crushmobile.api.model.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.serializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Every REST route [CrushApi] uses. The templates are the apigen routes in
 * `internal/server/endpoints.go` at the pinned tag; a test checks them against the
 * server's OpenAPI document.
 */
public enum class Route(public val method: String, public val template: String) {
    HEALTH("GET", "/v1/health"),
    VERSION("GET", "/v1/version"),
    DELETE_CLIENT("DELETE", "/v1/clients/{client_id}"),
    CREATE_WORKSPACE("POST", "/v1/workspaces"),
    GET_WORKSPACE("GET", "/v1/workspaces/{id}"),
    DELETE_WORKSPACE("DELETE", "/v1/workspaces/{id}"),
    GET_WORKSPACE_CONFIG("GET", "/v1/workspaces/{id}/config"),
    SET_CURRENT_SESSION("POST", "/v1/workspaces/{id}/current-session"),
    EVENTS("GET", "/v1/workspaces/{id}/events"),
    LIST_SESSIONS("GET", "/v1/workspaces/{id}/sessions"),
    CREATE_SESSION("POST", "/v1/workspaces/{id}/sessions"),
    GET_SESSION("GET", "/v1/workspaces/{id}/sessions/{sid}"),
    DELETE_SESSION("DELETE", "/v1/workspaces/{id}/sessions/{sid}"),
    UPDATE_SESSION("PUT", "/v1/workspaces/{id}/sessions/{sid}"),
    AUTO_APPROVE_SESSION("POST", "/v1/workspaces/{id}/sessions/{sid}/auto-approve"),
    SUMMARIZE_SESSION("POST", "/v1/workspaces/{id}/agent/sessions/{sid}/summarize"),
    UNDO_SUMMARIZE_SESSION("DELETE", "/v1/workspaces/{id}/agent/sessions/{sid}/summarize"),
    SUMMARIZE_PREVIEW("POST", "/v1/workspaces/{id}/agent/sessions/{sid}/summarize/preview"),
    SUMMARIZE_PREVIEW_ACCEPT("POST", "/v1/workspaces/{id}/agent/sessions/{sid}/summarize/preview/accept"),
    SUMMARIZE_PREVIEW_DISCARD("DELETE", "/v1/workspaces/{id}/agent/sessions/{sid}/summarize/preview/{cid}"),
    ADD_SESSION_NOTE("POST", "/v1/workspaces/{id}/agent/sessions/{sid}/notes"),
    LIST_MESSAGES("GET", "/v1/workspaces/{id}/sessions/{sid}/messages"),
    GET_AGENT("GET", "/v1/workspaces/{id}/agent"),
    SEND_PROMPT("POST", "/v1/workspaces/{id}/agent"),
    INIT_AGENT("POST", "/v1/workspaces/{id}/agent/init"),
    SET_PREFERRED_MODEL("POST", "/v1/workspaces/{id}/config/model"),
    SET_PROVIDER_KEY("POST", "/v1/workspaces/{id}/config/provider-key"),
    REFRESH_OAUTH("POST", "/v1/workspaces/{id}/config/refresh-oauth"),
    SET_CONFIG_FIELD("POST", "/v1/workspaces/{id}/config/set"),
    REMOVE_CONFIG_FIELD("POST", "/v1/workspaces/{id}/config/remove"),
    IMPORT_COPILOT("POST", "/v1/workspaces/{id}/config/import-copilot"),
    GET_PROVIDERS("GET", "/v1/workspaces/{id}/providers"),
    UPDATE_AGENT("POST", "/v1/workspaces/{id}/agent/update"),
    SET_PERMISSION_MODE("POST", "/v1/workspaces/{id}/permissions/mode"),
    LIST_LSPS("GET", "/v1/workspaces/{id}/lsps"),
    START_LSP("POST", "/v1/workspaces/{id}/lsps/start"),
    STOP_LSPS("POST", "/v1/workspaces/{id}/lsps/stop"),
    LIST_SKILLS("GET", "/v1/workspaces/{id}/skills"),
    SKILLS_CONFIG_DISABLED("POST", "/v1/workspaces/{id}/skills/config-disabled"),
    SKILLS_DISABLED("GET", "/v1/workspaces/{id}/skills/disabled"),
    SKILLS_SET_DISABLED("POST", "/v1/workspaces/{id}/skills/disabled"),
    SKILLS_ENABLED("GET", "/v1/workspaces/{id}/skills/enabled"),
    MCP_DISABLED("GET", "/v1/workspaces/{id}/mcp/disabled"),
    MCP_SET_DISABLED("POST", "/v1/workspaces/{id}/mcp/disabled"),
    MCP_ENABLED("GET", "/v1/workspaces/{id}/mcp/enabled"),
    MCP_CONFIG_DISABLED("POST", "/v1/workspaces/{id}/mcp/config-disabled"),
    MCP_STATES("GET", "/v1/workspaces/{id}/mcp/states"),
    MCP_PENDING_AUTH("GET", "/v1/workspaces/{id}/mcp/pending-auth"),
    MCP_AUTH_URL("GET", "/v1/workspaces/{id}/mcp/auth-url"),
    MCP_AUTH("POST", "/v1/workspaces/{id}/mcp/auth"),
    MCP_START("POST", "/v1/workspaces/{id}/mcp/start"),
    MCP_REFRESH_TOOLS("POST", "/v1/workspaces/{id}/mcp/refresh-tools"),
    MCP_REFRESH_PROMPTS("POST", "/v1/workspaces/{id}/mcp/refresh-prompts"),
    MCP_REFRESH_RESOURCES("POST", "/v1/workspaces/{id}/mcp/refresh-resources"),
    MCP_DOCKER_ENABLE("POST", "/v1/workspaces/{id}/mcp/docker/enable"),
    MCP_DOCKER_DISABLE("POST", "/v1/workspaces/{id}/mcp/docker/disable"),
    GET_AGENT_SESSION("GET", "/v1/workspaces/{id}/agent/sessions/{sid}"),
    CANCEL_RUN("POST", "/v1/workspaces/{id}/agent/sessions/{sid}/cancel"),
    RUNNING_JOBS("GET", "/v1/workspaces/{id}/agent/sessions/{sid}/jobs/running"),
    SET_SESSION_MODEL("POST", "/v1/workspaces/{id}/agent/sessions/{sid}/model"),
    LSP_DIAGNOSTIC_COUNTS("GET", "/v1/workspaces/{id}/lsps/{lsp}/diagnostic-counts"),
    GRANT_PERMISSION("POST", "/v1/workspaces/{id}/permissions/grant"),
    ANSWER_QUESTIONS("POST", "/v1/workspaces/{id}/questions/answer"),
    CANCEL_QUESTIONS("POST", "/v1/workspaces/{id}/questions/cancel"),
    PROMPTS_LIST("GET", "/v1/workspaces/{id}/agent/sessions/{sid}/prompts/list"),
    PROMPTS_QUEUED("GET", "/v1/workspaces/{id}/agent/sessions/{sid}/prompts/queued"),
    PROMPTS_CLEAR("POST", "/v1/workspaces/{id}/agent/sessions/{sid}/prompts/clear"),
    SESSION_USER_MESSAGES("GET", "/v1/workspaces/{id}/sessions/{sid}/messages/user"),
    ALL_USER_MESSAGES("GET", "/v1/workspaces/{id}/messages/user"),
    SESSION_HISTORY("GET", "/v1/workspaces/{id}/sessions/{sid}/history"),
    PINENTRY_ANSWER("POST", "/v1/workspaces/{id}/pinentry/answer"),
    PINENTRY_CANCEL("POST", "/v1/workspaces/{id}/pinentry/cancel"),
    TERMINAL_RESULT("POST", "/v1/workspaces/{id}/terminal/result"),
    SSH_ANSWER("POST", "/v1/workspaces/{id}/ssh/answer"),
    SSH_CANCEL("POST", "/v1/workspaces/{id}/ssh/cancel"),
    SET_MAIN_AGENT("POST", "/v1/workspaces/{id}/agent/main"),
    PROJECT_NEEDS_INIT("GET", "/v1/workspaces/{id}/project/needs-init"),
    PROJECT_INIT("POST", "/v1/workspaces/{id}/project/init"),
    PROJECT_INIT_PROMPT("GET", "/v1/workspaces/{id}/project/init-prompt"),
    READ_SKILL("POST", "/v1/workspaces/{id}/skills/read"),
    MCP_PROMPTS("GET", "/v1/workspaces/{id}/mcp/prompts"),
    MCP_GET_PROMPT("POST", "/v1/workspaces/{id}/mcp/get-prompt"),
    GIT_BRANCH("GET", "/v1/workspaces/{id}/git/branch"),
    FILETRACKER_FILES("GET", "/v1/workspaces/{id}/sessions/{sid}/filetracker/files"),
    FILETRACKER_READ("POST", "/v1/workspaces/{id}/filetracker/read"),
    FILETRACKER_LASTREAD("GET", "/v1/workspaces/{id}/filetracker/lastread");

    /** True for `/v1/workspaces/{id}...` (everything except creating a workspace). */
    public val isWorkspaceScoped: Boolean get() = template.startsWith("/v1/workspaces/{id}")
}

/** Allowed values for [CrushApi.grantPermission]. */
public object PermissionAction {
    public const val ALLOW: String = "allow"
    public const val ALLOW_SESSION: String = "allow_session"
    public const val DENY: String = "deny"
}

/**
 * Host in every request URL. Requests travel as HTTP inside an SSH channel to a unix socket and
 * the host is never resolved; the app's network security config permits cleartext for exactly
 * this name, so it must equal `TRANSPORT_HOST` (`:core:transport`).
 */
public const val API_HOST: String = "crush"

/** `config.ScopeGlobal` on the wire (an int): the data config, where the TUI saves sign-ins. */
private const val CONFIG_SCOPE_GLOBAL: Int = 0

/**
 * Suspending REST client for the Crush server API (`/v1`). [client] decides how
 * bytes reach the server (see the `:core:transport` module); the host in
 * [baseUrl] is arbitrary.
 */
public class CrushApi(
    client: OkHttpClient,
    public val baseUrl: HttpUrl = "http://$API_HOST".toHttpUrl(),
    private val json: Json = CrushJson,
) {
    // Responses are small and bounded; per-call timeouts keep a wedged tunnel from hanging forever.
    private val http: OkHttpClient = client.newBuilder()
        .callTimeout(java.time.Duration.ofSeconds(60))
        .build()

    // A compaction answers only when the model has written the checkpoint, which takes minutes on a long session.
    private val slowHttp: OkHttpClient = client.newBuilder()
        .readTimeout(java.time.Duration.ofMinutes(10))
        .callTimeout(java.time.Duration.ofMinutes(10))
        .build()

    // ---- server ---------------------------------------------------------

    public suspend fun version(): VersionInfo = call(Route.VERSION, serializer = VersionInfo.serializer())

    /** Throws [ServerShuttingDownException] (503) once the server committed to shutting down. */
    public suspend fun health() { call(Route.HEALTH) }

    /** Retires a client and releases everything it holds. Safe to repeat. */
    public suspend fun deleteClient(clientId: String) {
        call(Route.DELETE_CLIENT, pathParams = mapOf("client_id" to clientId))
    }

    // ---- workspaces -----------------------------------------------------

    /**
     * Opens (or joins) the workspace for [path]. `client_id` and `path` are
     * required; the other fields only take effect when the workspace is new.
     */
    public suspend fun createWorkspace(
        path: String,
        clientId: String,
        permissionMode: String? = null,
        dataDir: String? = null,
        env: List<String>? = null,
        version: String? = null,
    ): Workspace {
        val body = buildJsonObject {
            put("path", path)
            put("client_id", clientId)
            permissionMode?.let { put("permission_mode", it) }
            dataDir?.let { put("data_dir", it) }
            version?.let { put("version", it) }
            env?.let { e -> put("env", kotlinx.serialization.json.JsonArray(e.map(::JsonPrimitive))) }
        }
        return call(Route.CREATE_WORKSPACE, body = body.toString(), serializer = Workspace.serializer())
    }

    public suspend fun getWorkspace(id: String): Workspace =
        call(Route.GET_WORKSPACE, mapOf("id" to id), serializer = Workspace.serializer())

    /**
     * The resolved workspace configuration (Go `config.Config`) as raw JSON; the app reads
     * `options.tui.active_theme` and the provider/model selection from it.
     */
    public suspend fun getWorkspaceConfig(id: String): kotlinx.serialization.json.JsonElement =
        call(Route.GET_WORKSPACE_CONFIG, mapOf("id" to id), serializer = kotlinx.serialization.json.JsonElement.serializer())

    /** Releases this client's claim on one workspace (the event stream should be closed first). */
    public suspend fun deleteWorkspace(id: String, clientId: String) {
        call(Route.DELETE_WORKSPACE, mapOf("id" to id), query = mapOf("client_id" to clientId))
    }

    /**
     * Tells the server which session this client views, so permission prompts and
     * questions are routed here. Needs an open event stream (else 409). Empty clears it.
     */
    public suspend fun setCurrentSession(workspaceId: String, clientId: String, sessionId: String) {
        call(
            Route.SET_CURRENT_SESSION, mapOf("id" to workspaceId),
            query = mapOf("client_id" to clientId),
            body = buildJsonObject { put("session_id", sessionId) }.toString(),
        )
    }

    // ---- sessions -------------------------------------------------------

    public suspend fun listSessions(workspaceId: String): List<Session> =
        call(Route.LIST_SESSIONS, mapOf("id" to workspaceId), serializer = listSer())

    public suspend fun createSession(workspaceId: String, title: String = ""): Session =
        call(
            Route.CREATE_SESSION, mapOf("id" to workspaceId),
            body = buildJsonObject { put("title", title) }.toString(),
            serializer = Session.serializer(),
        )

    public suspend fun getSession(workspaceId: String, sessionId: String): Session =
        call(Route.GET_SESSION, mapOf("id" to workspaceId, "sid" to sessionId), serializer = Session.serializer())

    public suspend fun deleteSession(workspaceId: String, sessionId: String) {
        call(Route.DELETE_SESSION, mapOf("id" to workspaceId, "sid" to sessionId))
    }

    /** Renames the session: the server takes the whole session back, so the current one is fetched and sent with the new [title]. */
    public suspend fun renameSession(workspaceId: String, sessionId: String, title: String): Session =
        call(
            Route.UPDATE_SESSION, mapOf("id" to workspaceId, "sid" to sessionId),
            body = json.encodeToString(Session.serializer(), getSession(workspaceId, sessionId).copy(title = title)),
            serializer = Session.serializer(),
        )

    /** Turns on auto-approve for the session's permission prompts (there is no way back through the API). */
    public suspend fun autoApproveSession(workspaceId: String, sessionId: String) {
        call(Route.AUTO_APPROVE_SESSION, mapOf("id" to workspaceId, "sid" to sessionId))
    }

    /**
     * Summarizes the session (compacts its context) and adopts the result. [instructions] is optional emphasis
     * ("focus on the failing tests"); blank sends no body, which keeps the default summarization. A busy session
     * answers 500 "session is currently processing another request" ([SESSION_BUSY]).
     */
    public suspend fun summarizeSession(workspaceId: String, sessionId: String, instructions: String? = null) {
        call(Route.SUMMARIZE_SESSION, mapOf("id" to workspaceId, "sid" to sessionId), body = summarizeBody(instructions))
    }

    /**
     * Writes a checkpoint without adopting it: the session keeps its full history until [acceptSummarizePreview].
     * An empty [SummaryPreview] (`checkpointId` blank) means there was nothing to summarize.
     */
    public suspend fun previewSummarize(workspaceId: String, sessionId: String, instructions: String? = null): SummaryPreview =
        SummaryPreview(
            call(
                Route.SUMMARIZE_PREVIEW, mapOf("id" to workspaceId, "sid" to sessionId),
                body = summarizeBody(instructions), serializer = JsonObject.serializer(),
            ),
        )

    /** Adopts a previewed checkpoint; the preview goes back exactly as the server returned it (unknown fields included). */
    public suspend fun acceptSummarizePreview(workspaceId: String, sessionId: String, preview: SummaryPreview) {
        call(Route.SUMMARIZE_PREVIEW_ACCEPT, mapOf("id" to workspaceId, "sid" to sessionId), body = preview.raw.toString())
    }

    /** Throws away a previewed checkpoint and leaves the session unchanged. Refused for a checkpoint the session already uses. */
    public suspend fun discardSummarizePreview(workspaceId: String, sessionId: String, checkpointId: String) {
        call(Route.SUMMARIZE_PREVIEW_DISCARD, mapOf("id" to workspaceId, "sid" to sessionId, "cid" to checkpointId))
    }

    /**
     * Undoes the session's latest compaction: the checkpoint is deleted, the messages it replaced are sent again
     * (or the previous checkpoint is back in force). A session without a checkpoint (`summary_message_id` empty)
     * answers 500 "this session has no compaction to undo", a busy one [SESSION_BUSY].
     */
    public suspend fun undoSummarize(workspaceId: String, sessionId: String) {
        call(Route.UNDO_SUMMARIZE_SESSION, mapOf("id" to workspaceId, "sid" to sessionId))
    }

    private fun summarizeBody(instructions: String?): String? =
        instructions?.trim()?.takeIf { it.isNotEmpty() }?.let { buildJsonObject { put("instructions", it) }.toString() }

    /** Leaves a note the agent reads with the session's next prompt; it starts no run. */
    public suspend fun addSessionNote(workspaceId: String, sessionId: String, text: String) {
        call(
            Route.ADD_SESSION_NOTE, mapOf("id" to workspaceId, "sid" to sessionId),
            body = buildJsonObject { put("text", text) }.toString(),
        )
    }

    public suspend fun listMessages(workspaceId: String, sessionId: String): List<Message> =
        call(Route.LIST_MESSAGES, mapOf("id" to workspaceId, "sid" to sessionId), serializer = listSer())

    // ---- agent ----------------------------------------------------------

    public suspend fun getAgent(workspaceId: String): AgentInfo =
        call(Route.GET_AGENT, mapOf("id" to workspaceId), serializer = AgentInfo.serializer())

    /**
     * Sets the agent up. The server (at the pinned tag) no longer builds it when the
     * workspace opens (`is_ready` stays false), so call this once per workspace,
     * and again after configuring a provider through the API. [interactive]
     * only matters for the call that creates the agent; later calls keep it.
     */
    public suspend fun initAgent(workspaceId: String, interactive: Boolean = false) {
        call(
            Route.INIT_AGENT, mapOf("id" to workspaceId),
            body = buildJsonObject { put("interactive", interactive) }.toString(),
        )
    }

    /**
     * Stores an OAuth credential for [providerId] the way the TUI does
     * (`Workspace.SetProviderAPIKey(config.ScopeGlobal, id, *oauth.Token)`): the request kind is
     * `oauth` and [token] is the `oauth.Token` JSON. The server writes `providers.<id>.oauth` and
     * `providers.<id>.api_key` into the global config on the machine running Crush.
     */
    public suspend fun setProviderOAuthToken(workspaceId: String, providerId: String, token: JsonElement) {
        call(
            Route.SET_PROVIDER_KEY, mapOf("id" to workspaceId),
            body = buildJsonObject {
                put("scope", CONFIG_SCOPE_GLOBAL)
                put("provider_id", providerId)
                put("kind", "oauth")
                put("api_key", token)
            }.toString(),
        )
    }

    /** Selects the preferred [modelType] (`large` or `small`) model in the global config (`UpdatePreferredModel`). */
    public suspend fun setPreferredModel(workspaceId: String, modelType: String, provider: String, model: String) {
        call(
            Route.SET_PREFERRED_MODEL, mapOf("id" to workspaceId),
            body = buildJsonObject {
                put("scope", CONFIG_SCOPE_GLOBAL)
                put("model_type", modelType)
                putJsonObject("model") {
                    put("model", model)
                    put("provider", provider)
                }
            }.toString(),
        )
    }

    /**
     * Selects the preferred [modelType] model with a full `config.SelectedModel` ([model], e.g. with
     * reasoning effort and sampling options kept) in [scope], as the TUI's model dialog does.
     */
    public suspend fun setPreferredModel(workspaceId: String, scope: Int, modelType: String, model: JsonElement) {
        call(
            Route.SET_PREFERRED_MODEL, mapOf("id" to workspaceId),
            body = buildJsonObject { put("scope", scope); put("model_type", modelType); put("model", model) }.toString(),
        )
    }

    /** Stores a plain API key for [providerId] in [scope] (`SetProviderAPIKey` with a string, kind `string`). */
    public suspend fun setProviderApiKey(workspaceId: String, scope: Int, providerId: String, apiKey: String) {
        call(
            Route.SET_PROVIDER_KEY, mapOf("id" to workspaceId),
            body = buildJsonObject {
                put("scope", scope); put("provider_id", providerId); put("kind", "string"); put("api_key", JsonPrimitive(apiKey))
            }.toString(),
        )
    }

    /** Asks the server to refresh the stored OAuth token of [providerId] (`RefreshOAuthToken`). */
    public suspend fun refreshOAuthToken(workspaceId: String, providerId: String) {
        call(
            Route.REFRESH_OAUTH, mapOf("id" to workspaceId),
            body = buildJsonObject {
                put("scope", CONFIG_SCOPE_GLOBAL)
                put("provider_id", providerId)
            }.toString(),
        )
    }

    // ---- configuration (D39-D41) -----------------------------------------

    /** The providers available to the workspace (catwalk providers incl. their models), as the server sends them. */
    public suspend fun getProviders(workspaceId: String): JsonElement =
        call(Route.GET_PROVIDERS, mapOf("id" to workspaceId), serializer = JsonElement.serializer())

    /**
     * Writes [value] at the dotted config path [key] of the config file for [scope]
     * (`ConfigSetRequest`; the server uses sjson, so [key] must already be escaped, see `ConfigPath`).
     * The server reloads its config afterwards.
     */
    public suspend fun setConfigField(workspaceId: String, scope: Int, key: String, value: JsonElement) {
        call(
            Route.SET_CONFIG_FIELD, mapOf("id" to workspaceId),
            body = buildJsonObject { put("scope", scope); put("key", key); put("value", value) }.toString(),
        )
    }

    /** Deletes the dotted config path [key] from the config file for [scope] (`ConfigRemoveRequest`). */
    public suspend fun removeConfigField(workspaceId: String, scope: Int, key: String) {
        call(
            Route.REMOVE_CONFIG_FIELD, mapOf("id" to workspaceId),
            body = buildJsonObject { put("scope", scope); put("key", key) }.toString(),
        )
    }

    /** `ImportCopilot`: imports GitHub Copilot credentials found on the Crush machine; false when none. */
    public suspend fun importCopilot(workspaceId: String): Boolean =
        call(Route.IMPORT_COPILOT, mapOf("id" to workspaceId), serializer = dev.ilgax.crushmobile.api.model.ImportCopilotResponse.serializer()).success

    /** Rebuilds the agent with the current config (`UpdateAgentModel`), e.g. after a model or provider change. */
    public suspend fun updateAgent(workspaceId: String) { call(Route.UPDATE_AGENT, mapOf("id" to workspaceId)) }

    /** Switches the workspace's main agent: `coder` or `plan` (the TUI's Shift+Tab). The server refuses while a run is active (409). */
    public suspend fun setMainAgent(workspaceId: String, agentId: String) {
        call(Route.SET_MAIN_AGENT, mapOf("id" to workspaceId), body = buildJsonObject { put("agent_id", agentId) }.toString())
    }

    /** True when the project has not been initialized yet (no Crush context file and not marked). */
    public suspend fun projectNeedsInit(workspaceId: String): Boolean =
        call(Route.PROJECT_NEEDS_INIT, mapOf("id" to workspaceId), serializer = dev.ilgax.crushmobile.api.model.ProjectNeedsInitResponse.serializer()).needsInit

    /** Marks the project initialized, so the prompt is not offered again. */
    public suspend fun markProjectInitialized(workspaceId: String) { call(Route.PROJECT_INIT, mapOf("id" to workspaceId)) }

    /** The prompt that asks the agent to write the project's context file. */
    public suspend fun projectInitPrompt(workspaceId: String): String =
        call(Route.PROJECT_INIT_PROMPT, mapOf("id" to workspaceId), serializer = dev.ilgax.crushmobile.api.model.ProjectInitPromptResponse.serializer()).prompt

    /** The body of a skill (`skills/read`) with its description, as the TUI's "attach skill" reads it. */
    public suspend fun readSkill(workspaceId: String, skillId: String): dev.ilgax.crushmobile.api.model.ReadSkillResponse =
        call(
            Route.READ_SKILL, mapOf("id" to workspaceId),
            body = buildJsonObject { put("skill_id", skillId) }.toString(),
            serializer = dev.ilgax.crushmobile.api.model.ReadSkillResponse.serializer(),
        )

    /** The prompts the connected MCP servers offer. */
    public suspend fun mcpPrompts(workspaceId: String): List<dev.ilgax.crushmobile.api.model.MCPPrompt> =
        call(Route.MCP_PROMPTS, mapOf("id" to workspaceId), serializer = listSer<dev.ilgax.crushmobile.api.model.MCPPrompt>().nullable).orEmpty()

    /** Renders an MCP prompt with [args] (argument id to value) into the text to send. */
    public suspend fun mcpGetPrompt(workspaceId: String, clientId: String, promptId: String, args: Map<String, String>): String =
        call(
            Route.MCP_GET_PROMPT, mapOf("id" to workspaceId),
            body = json.encodeToString(dev.ilgax.crushmobile.api.model.MCPGetPromptRequest.serializer(), dev.ilgax.crushmobile.api.model.MCPGetPromptRequest(clientId, promptId, args)),
            serializer = dev.ilgax.crushmobile.api.model.MCPGetPromptResponse.serializer(),
        ).prompt

    /** Sets the runtime permission mode: `normal`, `yolo` or `sysadmin`. */
    public suspend fun setPermissionMode(workspaceId: String, mode: String) {
        call(Route.SET_PERMISSION_MODE, mapOf("id" to workspaceId), body = buildJsonObject { put("mode", mode) }.toString())
    }

    public suspend fun listLsps(workspaceId: String): Map<String, dev.ilgax.crushmobile.api.model.LSPClientInfo> =
        call(Route.LIST_LSPS, mapOf("id" to workspaceId), serializer = mapSer())

    /** Starts the language server that handles [path] (a file; Crush picks the server by file type). */
    public suspend fun startLsp(workspaceId: String, path: String) {
        call(Route.START_LSP, mapOf("id" to workspaceId), body = buildJsonObject { put("path", path) }.toString())
    }

    /** Stops every language server of the workspace (there is no per-server stop). */
    public suspend fun stopLsps(workspaceId: String) { call(Route.STOP_LSPS, mapOf("id" to workspaceId)) }

    public suspend fun listSkills(workspaceId: String): List<dev.ilgax.crushmobile.api.model.SkillInfo> =
        call(Route.LIST_SKILLS, mapOf("id" to workspaceId), serializer = listSer())

    /** Enables or disables a skill in the config (`options.disabled_skills`). */
    public suspend fun setSkillConfigDisabled(workspaceId: String, name: String, disabled: Boolean) {
        call(
            Route.SKILLS_CONFIG_DISABLED, mapOf("id" to workspaceId),
            body = buildJsonObject { put("name", name); put("disabled", disabled) }.toString(),
        )
    }

    // Repository-scoped toggles (the TUI's Toggle MCPs / Toggle Skills, Local scope) and the config flag (Global scope).

    private fun toggleBody(name: String, disabled: Boolean) =
        buildJsonObject { put("name", name); put("disabled", disabled) }.toString()

    /** The skills disabled for this repository (a repo override; the server answers `null` for none). */
    public suspend fun skillsDisabled(workspaceId: String): List<String> =
        call(Route.SKILLS_DISABLED, mapOf("id" to workspaceId), serializer = listSer<String>().nullable).orEmpty()

    /** The config-disabled skills enabled for this repository. */
    public suspend fun skillsEnabled(workspaceId: String): List<String> =
        call(Route.SKILLS_ENABLED, mapOf("id" to workspaceId), serializer = listSer<String>().nullable).orEmpty()

    /** Disables or enables a skill for this repository only; takes effect from the next message. */
    public suspend fun setSkillDisabled(workspaceId: String, name: String, disabled: Boolean) {
        call(Route.SKILLS_SET_DISABLED, mapOf("id" to workspaceId), body = toggleBody(name, disabled))
    }

    /** The MCP servers disabled for this repository. */
    public suspend fun mcpDisabled(workspaceId: String): List<String> =
        call(Route.MCP_DISABLED, mapOf("id" to workspaceId), serializer = listSer<String>().nullable).orEmpty()

    /** The config-disabled MCP servers enabled for this repository. */
    public suspend fun mcpEnabled(workspaceId: String): List<String> =
        call(Route.MCP_ENABLED, mapOf("id" to workspaceId), serializer = listSer<String>().nullable).orEmpty()

    /** Disables or enables an MCP server for this repository only; the running client stops or starts at once. */
    public suspend fun setMcpDisabled(workspaceId: String, name: String, disabled: Boolean) {
        call(Route.MCP_SET_DISABLED, mapOf("id" to workspaceId), body = toggleBody(name, disabled))
    }

    /** Sets an MCP server's `disabled` flag in the global config (a repo override still wins). */
    public suspend fun setMcpConfigDisabled(workspaceId: String, name: String, disabled: Boolean) {
        call(Route.MCP_CONFIG_DISABLED, mapOf("id" to workspaceId), body = toggleBody(name, disabled))
    }

    public suspend fun mcpStates(workspaceId: String): Map<String, dev.ilgax.crushmobile.api.model.MCPClientInfo> =
        call(Route.MCP_STATES, mapOf("id" to workspaceId), serializer = mapSer())

    public suspend fun mcpPendingAuth(workspaceId: String): List<dev.ilgax.crushmobile.api.model.MCPPendingAuthServer> =
        call(Route.MCP_PENDING_AUTH, mapOf("id" to workspaceId), serializer = listSer())

    /** The OAuth URL of a flow in progress for [name]; null when none. */
    public suspend fun mcpAuthUrl(workspaceId: String, name: String): String? =
        call(
            Route.MCP_AUTH_URL, mapOf("id" to workspaceId), query = mapOf("name" to name),
            serializer = dev.ilgax.crushmobile.api.model.MCPAuthResponse.serializer(),
        ).authUrl?.takeIf { it.isNotEmpty() }

    /** Runs the OAuth flow of [name]; blocks until it completes, so call it in a coroutine and poll [mcpAuthUrl]. */
    public suspend fun mcpAuth(workspaceId: String, name: String) {
        call(Route.MCP_AUTH, mapOf("id" to workspaceId), body = nameBody(name))
    }

    public suspend fun mcpStart(workspaceId: String, name: String) { call(Route.MCP_START, mapOf("id" to workspaceId), body = nameBody(name)) }
    public suspend fun mcpRefreshTools(workspaceId: String, name: String) { call(Route.MCP_REFRESH_TOOLS, mapOf("id" to workspaceId), body = nameBody(name)) }
    public suspend fun mcpRefreshPrompts(workspaceId: String, name: String) { call(Route.MCP_REFRESH_PROMPTS, mapOf("id" to workspaceId), body = nameBody(name)) }
    public suspend fun mcpRefreshResources(workspaceId: String, name: String) { call(Route.MCP_REFRESH_RESOURCES, mapOf("id" to workspaceId), body = nameBody(name)) }
    public suspend fun mcpDockerEnable(workspaceId: String) { call(Route.MCP_DOCKER_ENABLE, mapOf("id" to workspaceId)) }
    public suspend fun mcpDockerDisable(workspaceId: String) { call(Route.MCP_DOCKER_DISABLE, mapOf("id" to workspaceId)) }

    private fun nameBody(name: String) = buildJsonObject { put("name", name) }.toString()

    private inline fun <reified K, reified V> mapSer(): KSerializer<Map<K, V>> = serializer()

    /**
     * Sends a prompt (server answers 202). With a [runId] it runs as its own turn (queued behind a busy one): follow
     * it on the event stream and match `run_complete.run_id`; make [runId] unique per prompt. With a null [runId] a
     * prompt sent to a busy session is folded into the running turn at its next step (steering, as the TUI does) and
     * has no `run_complete` of its own; the server only accepts it (D67).
     */
    public suspend fun sendPrompt(
        workspaceId: String,
        sessionId: String,
        runId: String?,
        prompt: String,
        attachments: List<dev.ilgax.crushmobile.api.model.Attachment> = emptyList(),
        hidden: Boolean = false,
    ) {
        val msg = AgentMessage(hiddenUserMessage = hidden.takeIf { it }, sessionId = sessionId, runId = runId, prompt = prompt, attachments = attachments)
        call(Route.SEND_PROMPT, mapOf("id" to workspaceId), body = json.encodeToString(AgentMessage.serializer(), msg))
    }

    public suspend fun cancelRun(workspaceId: String, sessionId: String) {
        call(Route.CANCEL_RUN, mapOf("id" to workspaceId, "sid" to sessionId))
    }

    /** The session with its busy flag and the model it runs on (`model` / `modelCfg`). */
    public suspend fun getAgentSession(workspaceId: String, sessionId: String): AgentSession =
        call(Route.GET_AGENT_SESSION, mapOf("id" to workspaceId, "sid" to sessionId), serializer = AgentSession.serializer())

    /**
     * Number of background shells running for the session's tree (the server
     * answers a bare JSON number, 0 on a fresh session).
     */
    public suspend fun runningJobs(workspaceId: String, sessionId: String): Int =
        call(Route.RUNNING_JOBS, mapOf("id" to workspaceId, "sid" to sessionId), serializer = Int.serializer())

    /**
     * Pins the session to [model] from its next turn on; the workspace default is untouched.
     * The server builds the selection first, so an unknown provider/model fails (500).
     */
    public suspend fun setSessionModel(workspaceId: String, sessionId: String, model: SelectedModel) {
        val req = AgentSetSessionModelRequest(model = json.encodeToJsonElement(SelectedModel.serializer(), model))
        call(
            Route.SET_SESSION_MODEL, mapOf("id" to workspaceId, "sid" to sessionId),
            body = json.encodeToString(AgentSetSessionModelRequest.serializer(), req),
        )
    }

    // ---- prompt queue and history ----------------------------------------

    /** The prompts waiting behind the running turn, oldest first. */
    public suspend fun queuedPrompts(workspaceId: String, sessionId: String): List<String> =
        call(Route.PROMPTS_LIST, mapOf("id" to workspaceId, "sid" to sessionId), serializer = listSer<String>().nullable).orEmpty()

    /** How many prompts are queued (`prompts/queued`). */
    public suspend fun queuedPromptCount(workspaceId: String, sessionId: String): Int =
        call(Route.PROMPTS_QUEUED, mapOf("id" to workspaceId, "sid" to sessionId), serializer = Int.serializer())

    public suspend fun clearPromptQueue(workspaceId: String, sessionId: String) {
        call(Route.PROMPTS_CLEAR, mapOf("id" to workspaceId, "sid" to sessionId))
    }

    /** The user's prompts of one session, for the composer's history (the TUI loads the newest 200). */
    public suspend fun sessionUserMessages(workspaceId: String, sessionId: String): List<Message> =
        call(Route.SESSION_USER_MESSAGES, mapOf("id" to workspaceId, "sid" to sessionId), serializer = listSer<Message>().nullable).orEmpty()

    /** The user's prompts across all sessions of the workspace. */
    public suspend fun allUserMessages(workspaceId: String): List<Message> =
        call(Route.ALL_USER_MESSAGES, mapOf("id" to workspaceId), serializer = listSer<Message>().nullable).orEmpty()

    /** Every tracked version of the files the session touched (`sessions/{sid}/history`), the base of the modified-files list. */
    public suspend fun sessionHistory(workspaceId: String, sessionId: String): List<dev.ilgax.crushmobile.api.model.File> =
        call(Route.SESSION_HISTORY, mapOf("id" to workspaceId, "sid" to sessionId), serializer = listSer<dev.ilgax.crushmobile.api.model.File>().nullable).orEmpty()

    // ---- credential prompts (pinentry, SSH askpass) ------------------------

    /** Answers a pinentry prompt. The secret is sent and not kept anywhere. @return false when already resolved. */
    public suspend fun answerPinentry(workspaceId: String, requestId: String, secret: String): Boolean =
        call(
            Route.PINENTRY_ANSWER, mapOf("id" to workspaceId),
            body = json.encodeToString(dev.ilgax.crushmobile.api.model.PinentryAnswer.serializer(), dev.ilgax.crushmobile.api.model.PinentryAnswer(requestId, secret)),
            serializer = dev.ilgax.crushmobile.api.model.PinentryResponse.serializer(),
        ).resolved

    public suspend fun cancelPinentry(workspaceId: String, requestId: String): Boolean =
        call(
            Route.PINENTRY_CANCEL, mapOf("id" to workspaceId),
            body = json.encodeToString(dev.ilgax.crushmobile.api.model.PinentryCancel.serializer(), dev.ilgax.crushmobile.api.model.PinentryCancel(requestId)),
            serializer = dev.ilgax.crushmobile.api.model.PinentryResponse.serializer(),
        ).resolved

    /** Answers an SSH askpass prompt (a password, a passphrase, or "yes" for a confirmation). @return false when already resolved. */
    public suspend fun answerSsh(workspaceId: String, requestId: String, secret: String): Boolean =
        call(
            Route.SSH_ANSWER, mapOf("id" to workspaceId),
            body = json.encodeToString(dev.ilgax.crushmobile.api.model.SSHAnswer.serializer(), dev.ilgax.crushmobile.api.model.SSHAnswer(requestId, secret)),
            serializer = dev.ilgax.crushmobile.api.model.SSHResponse.serializer(),
        ).resolved

    public suspend fun cancelSsh(workspaceId: String, requestId: String): Boolean =
        call(
            Route.SSH_CANCEL, mapOf("id" to workspaceId),
            body = json.encodeToString(dev.ilgax.crushmobile.api.model.SSHCancel.serializer(), dev.ilgax.crushmobile.api.model.SSHCancel(requestId)),
            serializer = dev.ilgax.crushmobile.api.model.SSHResponse.serializer(),
        ).resolved

    // ---- terminal host (D66) ---------------------------------------------

    /**
     * Answers a `terminal_call` event with the result of running it on this client's machine. [clientId] must be the
     * client the call was sent to. @return false when the call is no longer waiting (withdrawn, timed out, client dropped).
     */
    public suspend fun answerTerminal(workspaceId: String, clientId: String, result: dev.ilgax.crushmobile.api.model.TerminalResult): Boolean =
        call(
            Route.TERMINAL_RESULT, mapOf("id" to workspaceId), query = mapOf("client_id" to clientId),
            body = json.encodeToString(dev.ilgax.crushmobile.api.model.TerminalResult.serializer(), result),
            serializer = dev.ilgax.crushmobile.api.model.TerminalResponse.serializer(),
        ).resolved

    // ---- LSP ------------------------------------------------------------

    /**
     * Diagnostic counts by severity for the LSP client named [lsp]. An unknown
     * name answers 404 "LSP client not found", which surfaces as [NotFoundException]
     * (not [WorkspaceNotFoundException]: the workspace is fine).
     */
    public suspend fun lspDiagnosticCounts(workspaceId: String, lsp: String): LSPDiagnosticCounts =
        call(Route.LSP_DIAGNOSTIC_COUNTS, mapOf("id" to workspaceId, "lsp" to lsp), serializer = LSPDiagnosticCounts.serializer())

    // ---- git ------------------------------------------------------------

    /**
     * The branch checked out in the workspace's directory (`git/branch`); empty when it is not a Git repository or HEAD is
     * detached. The TUI polls this (`ui.go` fetchGitBranch) as there is no event for it.
     */
    public suspend fun gitBranch(workspaceId: String): String =
        call(Route.GIT_BRANCH, mapOf("id" to workspaceId), serializer = dev.ilgax.crushmobile.api.model.GitBranchResponse.serializer()).branch

    // ---- file tracker ---------------------------------------------------

    /** The files [sessionId] has read, as the server's file tracker lists them (`filetracker/files`). */
    public suspend fun fileTrackerFiles(workspaceId: String, sessionId: String): List<String> =
        call(Route.FILETRACKER_FILES, mapOf("id" to workspaceId, "sid" to sessionId), serializer = listSer())

    /** Records that [sessionId] read the file at the absolute [path] now (`filetracker/read`); the server refuses an edit of a file read before it changed. */
    public suspend fun recordFileRead(workspaceId: String, sessionId: String, path: String) {
        call(Route.FILETRACKER_READ, mapOf("id" to workspaceId), body = json.encodeToString(FileTrackerReadRequest.serializer(), FileTrackerReadRequest(sessionId, path)))
    }

    /**
     * When [sessionId] last read the file at the absolute [path] (`filetracker/lastread`), or null when it never did: the
     * server answers Go's zero time `0001-01-01T00:00:00Z` then, which the TUI tests with `IsZero`.
     */
    public suspend fun fileLastRead(workspaceId: String, sessionId: String, path: String): java.time.Instant? =
        parseGoTime(call(Route.FILETRACKER_LASTREAD, mapOf("id" to workspaceId), query = mapOf("session_id" to sessionId, "path" to path), serializer = String.serializer().nullable))

    // ---- permissions & questions ---------------------------------------

    /**
     * Answers a `permission_request`. Pass the **whole** request object received
     * on the event stream (the server rejects one without its `params`).
     * @return false when another client resolved it first (not an error).
     */
    public suspend fun grantPermission(workspaceId: String, request: PermissionRequest, action: String): Boolean {
        require(action == PermissionAction.ALLOW || action == PermissionAction.ALLOW_SESSION || action == PermissionAction.DENY) {
            "unknown permission action: $action"
        }
        val body = json.encodeToString(PermissionGrant.serializer(), PermissionGrant(permission = request, action = action))
        return call(Route.GRANT_PERMISSION, mapOf("id" to workspaceId), body = body, serializer = PermissionGrantResponse.serializer()).resolved
    }

    /** Answers the pending question batch. @return false when it was already resolved. */
    public suspend fun answerQuestions(workspaceId: String, answer: QuestionAnswer): Boolean =
        call(
            Route.ANSWER_QUESTIONS, mapOf("id" to workspaceId),
            body = json.encodeToString(QuestionAnswer.serializer(), answer),
            serializer = QuestionAnswerResponse.serializer(),
        ).resolved

    /** Dismisses the pending question batch. @return false when it was already resolved. */
    public suspend fun cancelQuestions(workspaceId: String, batchRequestId: String = ""): Boolean =
        call(
            Route.CANCEL_QUESTIONS, mapOf("id" to workspaceId),
            body = json.encodeToString(QuestionCancel.serializer(), QuestionCancel(batchRequestId)),
            serializer = QuestionAnswerResponse.serializer(),
        ).resolved

    // ---- plumbing -------------------------------------------------------

    private inline fun <reified T> listSer(): KSerializer<List<T>> = serializer()

    /** Builds the request URL for [route]; path params become individually encoded segments. */
    internal fun url(route: Route, pathParams: Map<String, String> = emptyMap(), query: Map<String, String> = emptyMap()): HttpUrl {
        val b = baseUrl.newBuilder()
        route.template.trim('/').split('/').forEach { seg ->
            if (seg.startsWith("{") && seg.endsWith("}")) {
                val name = seg.substring(1, seg.length - 1)
                b.addPathSegment(requireNotNull(pathParams[name]) { "missing path param $name for ${route.template}" })
            } else {
                b.addPathSegment(seg)
            }
        }
        query.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return b.build()
    }

    private suspend fun call(
        route: Route,
        pathParams: Map<String, String> = emptyMap(),
        query: Map<String, String> = emptyMap(),
        body: String? = null,
    ) {
        execute(route, pathParams, query, body)
    }

    private suspend fun <T> call(
        route: Route,
        pathParams: Map<String, String> = emptyMap(),
        query: Map<String, String> = emptyMap(),
        body: String? = null,
        serializer: KSerializer<T>,
    ): T {
        val text = execute(route, pathParams, query, body)
        return try {
            json.decodeFromString(serializer, text)
        } catch (e: kotlinx.serialization.SerializationException) {
            throw IOException("Cannot decode ${route.method} ${route.template} response: ${e.message}", e)
        }
    }

    private suspend fun execute(
        route: Route,
        pathParams: Map<String, String>,
        query: Map<String, String>,
        body: String?,
    ): String {
        val requestBody: RequestBody? = when {
            body != null -> body.toRequestBody(JSON)
            route.method == "GET" || route.method == "HEAD" -> null
            else -> ByteArray(0).toRequestBody(null)
        }
        val req = Request.Builder().url(url(route, pathParams, query)).method(route.method, requestBody).build()
        val response = (if (route == Route.SUMMARIZE_SESSION || route == Route.SUMMARIZE_PREVIEW) slowHttp else http).newCall(req).await()
        return withContext(Dispatchers.IO) {
            response.use { r ->
                val text = r.body.string()
                if (r.isSuccessful) text else throw mapError(route, r.code, text)
            }
        }
    }

    internal fun mapError(route: Route?, status: Int, body: String): CrushApiException {
        val msg = parseErrorMessage(body)
        return when (status) {
            404 ->
                // Route AND message: the same 404 status is also used for "LSP client not found" and
                // plain-text unknown paths. backend.ErrWorkspaceNotFound is exactly
                // "workspace not found", which is stable for the pinned tag (re-check on a bump).
                if (route != null && route.isWorkspaceScoped && msg.contains(WORKSPACE_NOT_FOUND, ignoreCase = true)) {
                    WorkspaceNotFoundException(msg, body)
                } else {
                    NotFoundException(route, msg, body)
                }
            409 -> ConflictException(msg, body)
            503 -> ServerShuttingDownException(msg, body)
            else -> CrushApiException(status, msg, body)
        }
    }

    private fun parseErrorMessage(body: String): String {
        val trimmed = body.trim()
        if (trimmed.startsWith("{")) {
            try {
                val obj = json.parseToJsonElement(trimmed).jsonObject
                (obj["message"] ?: obj["error"])?.jsonPrimitive?.contentOrNull?.let { return it }
            } catch (_: Exception) { /* fall through to raw text */ }
        }
        return trimmed.ifEmpty { "(empty body)" }
    }

    public companion object {
        /** Go's `time.Time` JSON (RFC 3339 with nanoseconds); the zero time, or null, is "never". */
        internal fun parseGoTime(s: String?): java.time.Instant? {
            if (s.isNullOrBlank() || s.startsWith("0001-01-01T00:00:00")) return null
            return try { java.time.OffsetDateTime.parse(s).toInstant() } catch (e: java.time.format.DateTimeParseException) {
                throw IOException("Cannot read the time \"$s\"", e)
            }
        }

        /** `agent.ErrSessionBusy`, the text of the 500 a summarize or undo gets while the session works. */
        public const val SESSION_BUSY: String = "session is currently processing another request"
        internal const val WORKSPACE_NOT_FOUND = "workspace not found"
        internal val JSON = "application/json".toMediaType()
    }
}

internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
}

/** Extracts the error message from a Crush JSON error body (also used for SSE failures). */
internal fun errorFromResponse(api: CrushApi, status: Int, body: String): CrushApiException = api.mapError(null, status, body)

