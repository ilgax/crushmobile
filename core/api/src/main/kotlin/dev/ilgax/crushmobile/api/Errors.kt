package dev.ilgax.crushmobile.api

import java.io.IOException

/**
 * Non-2xx answer from the Crush server. [message] is the `message` field of the
 * JSON error body (`proto.Error`, see internal/proto/proto.go); the OpenAPI spec
 * of the pinned tag calls it `error`, so both are accepted. Unknown routes answer
 * plain text, which is passed through.
 */
public open class CrushApiException(
    public val status: Int,
    message: String,
    public val body: String? = null,
) : IOException("HTTP $status: $message")

/**
 * 404 on a workspace-scoped route (`/v1/workspaces/{id}...`) whose message says the
 * workspace is missing (`{"message":"workspace not found"}`): it is gone, POST
 * /v1/workspaces again. Any other 404 is a [NotFoundException].
 */
public class WorkspaceNotFoundException(message: String, body: String? = null) : CrushApiException(404, message, body)

/**
 * Any other 404: an unknown LSP client ("LSP client not found"), an unknown path
 * (plain text "404 page not found"), or a 404 on a route that is not workspace-scoped.
 * [route] is null when the request did not come from a [Route] (never for [CrushApi]).
 */
public class NotFoundException(public val route: Route?, message: String, body: String? = null) :
    CrushApiException(404, message, body)

/** 409: agent busy, workspace closing, no event stream attached yet, or client ID retired. */
public class ConflictException(message: String, body: String? = null) : CrushApiException(409, message, body)

/** 503: the server is shutting down; start a new one and retry. */
public class ServerShuttingDownException(message: String, body: String? = null) : CrushApiException(503, message, body)
