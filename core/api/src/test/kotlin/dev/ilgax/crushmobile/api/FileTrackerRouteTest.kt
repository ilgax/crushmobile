package dev.ilgax.crushmobile.api

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Instant

/** The file tracker routes (`internal/server/proto.go`): files, read, lastread (Go's zero time when never read). */
class FileTrackerRouteTest {
    private val seen = mutableListOf<String>()
    private val bodies = mutableListOf<String>()
    private var response = "null"
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { ex ->
            seen += ex.requestMethod + " " + ex.requestURI.path + (ex.requestURI.rawQuery?.let { "?$it" } ?: "")
            bodies += ex.requestBody.readBytes().decodeToString()
            val bytes = response.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            if (ex.requestMethod == "POST") ex.sendResponseHeaders(200, -1) else {
                ex.sendResponseHeaders(200, bytes.size.toLong()); ex.responseBody.write(bytes)
            }
            ex.close()
        }
        start()
    }
    private val api = CrushApi(OkHttpClient(), "http://127.0.0.1:${server.address.port}".toHttpUrl())

    @AfterEach fun stop() = server.stop(0)

    @Test fun `files lists the paths the session read`() = runBlocking {
        response = """["/w/a.kt","/w/b.kt"]"""
        assertEquals(listOf("/w/a.kt", "/w/b.kt"), api.fileTrackerFiles("w1", "s1"))
        assertEquals(listOf("GET /v1/workspaces/w1/sessions/s1/filetracker/files"), seen)
    }

    @Test fun `read posts the session and the path`() = runBlocking {
        api.recordFileRead("w1", "s1", "/w/a b.kt")
        assertEquals(listOf("POST /v1/workspaces/w1/filetracker/read"), seen)
        assertEquals(listOf("""{"session_id":"s1","path":"/w/a b.kt"}"""), bodies)
    }

    @Test fun `lastread is null for Go's zero time and an instant otherwise`() = runBlocking {
        response = "\"0001-01-01T00:00:00Z\""
        assertNull(api.fileLastRead("w1", "s1", "/w/a b.kt"))
        response = "\"2026-12-12T10:11:12.123456789+02:00\""
        assertEquals(Instant.parse("2026-12-12T08:11:12.123456789Z"), api.fileLastRead("w1", "s1", "/w/a b.kt"))
        assertEquals("GET /v1/workspaces/w1/filetracker/lastread", seen[0].substringBefore("?"))
        assertTrue("session_id=s1" in seen[0] && "path=" in seen[0], seen[0])
    }
}
