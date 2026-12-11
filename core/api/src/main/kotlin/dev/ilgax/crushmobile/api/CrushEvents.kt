package dev.ilgax.crushmobile.api

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException

/**
 * Server-Sent-Events stream of one workspace
 * (`GET /v1/workspaces/{id}/events?client_id=`).
 *
 * The flow is cold: collecting it opens the connection, cancelling closes it.
 * It completes normally when the server ends the stream and fails with an
 * [IOException] / [CrushApiException] when the connection breaks or the server
 * refuses (404 = workspace gone, 409 = workspace closing / client retired).
 * There is no replay and no keepalive: use [WorkspaceConnection] for
 * reconnection.
 */
public class CrushEvents(
    client: OkHttpClient,
    private val baseUrl: HttpUrl = "http://$API_HOST".toHttpUrl(),
    private val json: Json = CrushJson,
) {
    private val api = CrushApi(client, baseUrl, json)

    // Streams are long-lived and idle for long periods: no read/call timeout.
    private val http: OkHttpClient = client.newBuilder()
        .readTimeout(java.time.Duration.ZERO)
        .callTimeout(java.time.Duration.ZERO)
        .build()

    /**
     * @param onConnected invoked when the HTTP response headers arrive, i.e. the
     *   server has attached this client to the workspace.
     * @param hostTerminals opens the stream with `terminal_host=1`: the server may then route the agent's
     *   terminal calls to this client, which must answer them (D66).
     */
    public fun stream(workspaceId: String, clientId: String, hostTerminals: Boolean = false, onConnected: () -> Unit = {}): Flow<CrushEvent> = callbackFlow {
        val query = buildMap { put("client_id", clientId); if (hostTerminals) put("terminal_host", "1") }
        val url = api.url(Route.EVENTS, mapOf("id" to workspaceId), query)
        val request = Request.Builder().url(url).header("Accept", "text/event-stream").build()
        val source = EventSources.createFactory(http).newEventSource(request, object : EventSourceListener() {
            override fun onOpen(eventSource: EventSource, response: Response) {
                onConnected()
            }

            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                val event = try {
                    CrushEventDecoder.decode(data, json)
                } catch (e: Exception) {
                    return // not a Crush event envelope; ignore
                }
                // Blocks the okhttp reader thread when the collector is slow (back-pressure).
                trySendBlocking(event)
            }

            override fun onClosed(eventSource: EventSource) {
                close()
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                if (response != null && !response.isSuccessful) {
                    val body = runCatching { response.body.string() }.getOrDefault("")
                    close(api.mapError(Route.EVENTS, response.code, body))
                } else {
                    close(t ?: IOException("event stream failed"))
                }
            }
        })
        awaitClose { source.cancel() }
    }
}
