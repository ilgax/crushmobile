package dev.ilgax.crushmobile.api

import java.io.IOException

/**
 * Non-2xx answer from the Crush server. [message] is the `message` field of the
 * JSON error body (`proto.Error`, see internal/proto/proto.go); the OpenAPI spec
 * of v0.104.0 calls it `error`, so both are accepted. Unknown routes answer
 * plain text, which is passed through.
 */
public open class CrushApiException(
    public val status: Int,
    message: String,
    public val body: String? = null,
) : IOException("HTTP $status: $message")

/** 404. For workspace routes this means the workspace is gone: POST /v1/workspaces again. */
public class WorkspaceNotFoundException(message: String, body: String? = null) : CrushApiException(404, message, body)

/** 409: agent busy, workspace closing, no event stream attached yet, or client ID retired. */
public class ConflictException(message: String, body: String? = null) : CrushApiException(409, message, body)

/** 503: the server is shutting down; start a new one and retry. */
public class ServerShuttingDownException(message: String, body: String? = null) : CrushApiException(503, message, body)
