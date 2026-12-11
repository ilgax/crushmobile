package dev.ilgax.crushmobile.api

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetAddress
import java.net.InetSocketAddress

/** Request shapes of the summarize routes (`internal/server/proto.go` at the pinned tag): preview, accept, discard, undo. */
class SummarizeRoutesTest {
    private data class Seen(val method: String, val path: String, val body: String)

    private val seen = mutableListOf<Seen>()
    private var status = 200
    private var response = ""
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { ex ->
            seen += Seen(ex.requestMethod, ex.requestURI.path, ex.requestBody.readBytes().decodeToString())
            val bytes = response.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.write(bytes)
            ex.close()
        }
        start()
    }
    private val api = CrushApi(OkHttpClient(), "http://127.0.0.1:${server.address.port}".toHttpUrl())

    @AfterEach fun stop() = server.stop(0)

    private val base = "/v1/workspaces/w1/agent/sessions/s1/summarize"

    @Test
    fun `summarize sends no body without instructions and the instructions when given`() = runBlocking {
        api.summarizeSession("w1", "s1")
        api.summarizeSession("w1", "s1", "   ")
        api.summarizeSession("w1", "s1", " focus on the failing tests ")
        assertEquals(listOf("POST", "POST", "POST"), seen.map { it.method })
        assertEquals(listOf(base, base, base), seen.map { it.path })
        assertEquals("", seen[0].body)
        assertEquals("", seen[1].body)
        assertEquals("focus on the failing tests", CrushJson.parseToJsonElement(seen[2].body).jsonObject["instructions"]!!.jsonPrimitive.content)
    }

    @Test
    fun `preview posts the instructions and keeps the raw answer`() = runBlocking {
        response = """{"checkpoint_id":"c1","cut_id":"m9","text":"The summary","replaced":6,"kept":2,"prompt_tokens":1234,"decay_budget":50,"future_field":{"a":[1,2]}}"""
        val p = api.previewSummarize("w1", "s1", "keep names")
        assertEquals(Seen("POST", "$base/preview", """{"instructions":"keep names"}"""), seen.single())
        assertEquals("c1", p.checkpointId)
        assertEquals("The summary", p.text)
        assertEquals(6, p.replaced); assertEquals(2, p.kept); assertEquals(1234, p.promptTokens)
        assertEquals("m9", p.fields.cutId); assertEquals(50L, p.fields.decayBudget)
        assertFalse(p.isEmpty)
    }

    @Test
    fun `accept sends the preview back unchanged, unknown fields included`() = runBlocking {
        val raw = """{"checkpoint_id":"c1","cut_id":"m9","text":"The summary","replaced":6,"kept":2,"prompt_tokens":1234,"decay_budget":50,"future_field":{"a":[1,2]},"flag":true}"""
        response = raw
        val p = api.previewSummarize("w1", "s1")
        seen.clear(); response = ""
        api.acceptSummarizePreview("w1", "s1", p)
        val call = seen.single()
        assertEquals("POST", call.method); assertEquals("$base/preview/accept", call.path)
        // the same JSON value: nothing dropped, nothing added, nothing re-typed
        assertEquals(CrushJson.parseToJsonElement(raw), CrushJson.parseToJsonElement(call.body))
        assertTrue(call.body.contains("future_field"))
    }

    @Test
    fun `an empty preview means nothing to summarize`() = runBlocking {
        response = """{"checkpoint_id":"","text":"","replaced":0,"kept":0,"prompt_tokens":0}"""
        assertTrue(api.previewSummarize("w1", "s1").isEmpty)
    }

    @Test
    fun `discard and undo are DELETEs`() = runBlocking {
        api.discardSummarizePreview("w1", "s1", "c 1")
        api.undoSummarize("w1", "s1")
        assertEquals(Seen("DELETE", "$base/preview/c 1", ""), seen[0])
        assertEquals(Seen("DELETE", base, ""), seen[1])
    }

    @Test
    fun `undo with nothing to undo and a busy session surface the server's message`() = runBlocking {
        status = 500; response = """{"message":"this session has no compaction to undo"}"""
        val e = assertThrows<CrushApiException> { runBlocking { api.undoSummarize("w1", "s1") } }
        assertEquals(500, e.status)
        assertTrue(e.message!!.contains("no compaction to undo"))
        response = """{"message":"${CrushApi.SESSION_BUSY}"}"""
        assertTrue(assertThrows<CrushApiException> { runBlocking { api.summarizeSession("w1", "s1") } }.message!!.contains(CrushApi.SESSION_BUSY))
    }
}
