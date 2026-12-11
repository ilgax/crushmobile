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

/** `GET /v1/workspaces/{id}/git/branch` (`internal/server/git.go`): `{"branch": "..."}`, empty outside a repository or on a detached HEAD. */
class GitBranchRouteTest {
    private val paths = mutableListOf<String>()
    private var response = ""
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { ex ->
            paths += ex.requestMethod + " " + ex.requestURI.path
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
    fun `the branch is read from git-branch`() = runBlocking {
        response = """{"branch":"feature/git-branch-endpoint"}"""
        assertEquals("feature/git-branch-endpoint", api.gitBranch("w1"))
        assertEquals(listOf("GET /v1/workspaces/w1/git/branch"), paths)
    }

    @Test
    fun `no repository or a detached head is an empty branch`() = runBlocking {
        response = """{"branch":""}"""
        assertEquals("", api.gitBranch("w1"))
        response = "{}"
        assertEquals("", api.gitBranch("w1"))
    }
}
