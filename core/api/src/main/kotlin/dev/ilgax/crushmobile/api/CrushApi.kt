package dev.ilgax.crushmobile.api

import dev.ilgax.crushmobile.api.model.AgentInfo
import dev.ilgax.crushmobile.api.model.AgentMessage
import dev.ilgax.crushmobile.api.model.AgentSession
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
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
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
 * `internal/server/endpoints.go` (v0.105.0); a test checks them against the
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
    LIST_MESSAGES("GET", "/v1/workspaces/{id}/sessions/{sid}/messages"),
    GET_AGENT("GET", "/v1/workspaces/{id}/agent"),
    SEND_PROMPT("POST", "/v1/workspaces/{id}/agent"),
    INIT_AGENT("POST", "/v1/workspaces/{id}/agent/init"),
    SET_PREFERRED_MODEL("POST", "/v1/workspaces/{id}/config/model"),
    SET_PROVIDER_KEY("POST", "/v1/workspaces/{id}/config/provider-key"),
    REFRESH_OAUTH("POST", "/v1/workspaces/{id}/config/refresh-oauth"),
    GET_AGENT_SESSION("GET", "/v1/workspaces/{id}/agent/sessions/{sid}"),
    CANCEL_RUN("POST", "/v1/workspaces/{id}/agent/sessions/{sid}/cancel"),
    RUNNING_JOBS("GET", "/v1/workspaces/{id}/agent/sessions/{sid}/jobs/running"),
    SET_SESSION_MODEL("POST", "/v1/workspaces/{id}/agent/sessions/{sid}/model"),
    LSP_DIAGNOSTIC_COUNTS("GET", "/v1/workspaces/{id}/lsps/{lsp}/diagnostic-counts"),
    GRANT_PERMISSION("POST", "/v1/workspaces/{id}/permissions/grant"),
    ANSWER_QUESTIONS("POST", "/v1/workspaces/{id}/questions/answer"),
    CANCEL_QUESTIONS("POST", "/v1/workspaces/{id}/questions/cancel");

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

/** `config.ScopeGlobal` on the wire (an int in v0.105.0): the data config, where the TUI saves sign-ins. */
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

    public suspend fun listMessages(workspaceId: String, sessionId: String): List<Message> =
        call(Route.LIST_MESSAGES, mapOf("id" to workspaceId, "sid" to sessionId), serializer = listSer())

    // ---- agent ----------------------------------------------------------

    public suspend fun getAgent(workspaceId: String): AgentInfo =
        call(Route.GET_AGENT, mapOf("id" to workspaceId), serializer = AgentInfo.serializer())

    /**
     * Sets the agent up. Since v0.105.0 the server no longer builds it when the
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

    /**
     * Queues a prompt (server answers 202). Follow the run on the event stream and
     * match `run_complete.run_id` against [runId]; make [runId] unique per prompt.
     */
    public suspend fun sendPrompt(
        workspaceId: String,
        sessionId: String,
        runId: String,
        prompt: String,
        attachments: List<dev.ilgax.crushmobile.api.model.Attachment> = emptyList(),
    ) {
        val msg = AgentMessage(sessionId = sessionId, runId = runId, prompt = prompt, attachments = attachments)
        call(Route.SEND_PROMPT, mapOf("id" to workspaceId), body = json.encodeToString(AgentMessage.serializer(), msg))
    }

    public suspend fun cancelRun(workspaceId: String, sessionId: String) {
        call(Route.CANCEL_RUN, mapOf("id" to workspaceId, "sid" to sessionId))
    }

    /** The session with its busy flag and the model it runs on (`model` / `modelCfg`, v0.105.0+). */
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

    // ---- LSP ------------------------------------------------------------

    /**
     * Diagnostic counts by severity for the LSP client named [lsp]. An unknown
     * name answers 404 "LSP client not found", which surfaces as [NotFoundException]
     * (not [WorkspaceNotFoundException]: the workspace is fine).
     */
    public suspend fun lspDiagnosticCounts(workspaceId: String, lsp: String): LSPDiagnosticCounts =
        call(Route.LSP_DIAGNOSTIC_COUNTS, mapOf("id" to workspaceId, "lsp" to lsp), serializer = LSPDiagnosticCounts.serializer())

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
        val response = http.newCall(req).await()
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
                // plain-text unknown paths. v0.105.0 backend.ErrWorkspaceNotFound is exactly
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

    internal companion object {
        const val WORKSPACE_NOT_FOUND = "workspace not found"
        val JSON = "application/json".toMediaType()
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

