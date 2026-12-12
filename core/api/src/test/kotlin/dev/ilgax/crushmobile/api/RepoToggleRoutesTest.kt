package dev.ilgax.crushmobile.api

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** The repository-scoped MCP and skill toggles (`internal/server/config.go`): paths, bodies and the `null` list the server sends for none. */
class RepoToggleRoutesTest {
    private val calls = mutableListOf<String>()
    private var response = "[]"
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { ex ->
            calls += ex.requestMethod + " " + ex.requestURI.path + " " + ex.requestBody.readBytes().decodeToString()
            val bytes = response.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.write(bytes)
            ex.close()
        }
        start()
    }
    private val api = CrushApi(OkHttpClient(), "http://127.0.0.1:${server.address.port}".toHttpUrl())

    @AfterEach fun stop() = server.stop(0)

    @Test
    fun `local toggles post name and disabled to the disabled routes`() = runBlocking {
        api.setMcpDisabled("w1", "demo", true)
        api.setSkillDisabled("w1", "my-skill", false)
        assertEquals(
            listOf(
                """POST /v1/workspaces/w1/mcp/disabled {"name":"demo","disabled":true}""",
                """POST /v1/workspaces/w1/skills/disabled {"name":"my-skill","disabled":false}""",
            ),
            calls,
        )
    }

    @Test
    fun `global toggles post to the config-disabled routes`() = runBlocking {
        api.setMcpConfigDisabled("w1", "demo", true)
        api.setSkillConfigDisabled("w1", "my-skill", true)
        assertEquals(
            listOf(
                """POST /v1/workspaces/w1/mcp/config-disabled {"name":"demo","disabled":true}""",
                """POST /v1/workspaces/w1/skills/config-disabled {"name":"my-skill","disabled":true}""",
            ),
            calls,
        )
    }

    @Test
    fun `the override lists are read from four GET routes, null meaning none`() = runBlocking {
        response = """["a","b"]"""
        assertEquals(listOf("a", "b"), api.mcpDisabled("w1"))
        assertEquals(listOf("a", "b"), api.mcpEnabled("w1"))
        assertEquals(listOf("a", "b"), api.skillsDisabled("w1"))
        assertEquals(listOf("a", "b"), api.skillsEnabled("w1"))
        response = "null"
        assertEquals(emptyList<String>(), api.mcpDisabled("w1"))
        assertEquals(
            listOf("mcp/disabled", "mcp/enabled", "skills/disabled", "skills/enabled").map { "GET /v1/workspaces/w1/$it " },
            calls.take(4),
        )
    }
}
