package dev.ilgax.crushmobile.domain.hyper

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** The device flow against a local server that answers like Hyper (shapes from Crush v0.105.0 `device.go`). */
class HyperAuthClientTest {
    private class Seen(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private val seen = CopyOnWriteArrayList<Seen>()
    private val replies = HashMap<String, (Seen) -> Pair<Int, String>>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { ex -> handle(ex) }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}"
    private fun client(interval: Long = 5) =
        HyperAuthClient(OkHttpClient(), "Crush (Pixel)", "install-1", url, pollIntervalMs = interval, now = { 1_000_000_000L }, retryDelayMs = 5, maxBackoffMs = 40)

    @AfterEach fun stop() = server.stop(0)

    private fun handle(ex: HttpExchange) {
        val s = Seen(
            ex.requestMethod, ex.requestURI.path,
            ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() },
            ex.requestBody.readBytes().decodeToString(),
        )
        seen += s
        val (code, body) = replies["${s.method} ${s.path}"]?.invoke(s) ?: (404 to "")
        if (code == -1) { ex.close(); return }
        val bytes = body.toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) ex.responseBody.write(bytes)
        ex.close()
    }

    @Test
    fun `initiate posts the device name and parses the response`() = runBlocking {
        replies["POST /device/auth"] = { 200 to """{"device_code":"dc","user_code":"ABCD-EFGH","verification_url":"https://hyper.charm.land/device","expires_in":900}""" }
        val a = client().initiate()
        assertEquals(DeviceAuth("dc", "ABCD-EFGH", "https://hyper.charm.land/device", 900), a)
        val r = seen.single()
        assertEquals("""{"device_name":"Crush (Pixel)"}""", r.body)
        assertEquals("application/json", r.headers["content-type"]!!.substringBefore(';'))
        assertEquals("crush", r.headers["user-agent"])
    }

    @Test
    fun `initiate reports a non-200 with status and body`() = runBlocking {
        replies["POST /device/auth"] = { 500 to "boom" }
        val e = assertThrows<HyperAuthException> { client().initiate() }
        assertTrue(e.message!!.contains("status 500") && e.message!!.contains("boom"), e.message)
    }

    @Test
    fun `polling continues while authorization is pending and sends x-crush-id`() = runBlocking {
        var n = 0
        replies["GET /device/auth/dc"] = {
            if (++n < 3) 200 to """{"error":"authorization_pending"}"""
            else 200 to """{"refresh_token":"rt1","user_id":"u","organization_id":"o","organization_name":"n"}"""
        }
        assertEquals("rt1", client().pollForRefreshToken("dc", 30))
        assertEquals(3, seen.size)
        seen.forEach {
            assertEquals("install-1", it.headers["x-crush-id"])
            assertEquals("crush", it.headers["user-agent"])
            assertEquals("", it.body)
        }
    }

    @Test
    fun `polling fails with the error description`() = runBlocking {
        replies["GET /device/auth/dc"] = { 200 to """{"error":"access_denied","error_description":"The user denied the request"}""" }
        val e = assertThrows<HyperAuthException> { client().pollForRefreshToken("dc", 30) }
        assertEquals("The user denied the request", e.message)
    }

    @Test
    fun `polling treats a non-200 as an error`() = runBlocking {
        replies["GET /device/auth/dc"] = { 500 to """{"error":"authorization_pending"}""" }
        assertThrows<HyperAuthException> { client().pollForRefreshToken("dc", 30) }
        Unit
    }

    @Test
    fun `polling gives up when the code expires`() = runBlocking {
        replies["GET /device/auth/dc"] = { 200 to """{"error":"authorization_pending"}""" }
        val e = assertThrows<HyperAuthException> { client(interval = 50).pollForRefreshToken("dc", 1) }
        assertTrue(e.message!!.contains("expired"), e.message)
    }

    @Test
    fun `cancelling stops the polling`() = runBlocking {
        replies["GET /device/auth/dc"] = { 200 to """{"error":"authorization_pending"}""" }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { client(interval = 20).pollForRefreshToken("dc", 60) }
        while (seen.size < 2) kotlinx.coroutines.delay(10)
        job.cancelAndJoin()
        val after = seen.size
        kotlinx.coroutines.delay(150)
        assertEquals(after, seen.size)
    }

    @Test
    fun `exchange posts the refresh token and keeps it when none is returned`() = runBlocking {
        replies["POST /token/exchange"] = { 200 to """{"access_token":"at","expires_in":3600}""" }
        val t = client().exchange("rt1")
        assertEquals("""{"refresh_token":"rt1"}""", seen.single().body)
        assertEquals("at", t.accessToken)
        assertEquals("rt1", t.refreshToken)
        assertEquals(1_000_000L + 3600, t.expiresAt)
    }

    @Test
    fun `exchange keeps a rotated refresh token and surfaces a rejection`() = runBlocking {
        replies["POST /token/exchange"] = { 200 to """{"access_token":"at","refresh_token":"rt2","expires_in":60}""" }
        assertEquals("rt2", client().exchange("rt1").refreshToken)
        replies["POST /token/exchange"] = { 401 to """{"error":"invalid_grant"}""" }
        val e = assertThrows<HyperAuthException> { client().exchange("rt1") }
        assertTrue(e.message!!.contains("401"), e.message)
    }

    @Test
    fun `introspect posts the access token and reads active`() = runBlocking {
        replies["POST /token/introspect"] = { 200 to """{"active":true,"sub":"u"}""" }
        assertTrue(client().isActive("at"))
        assertEquals("""{"token":"at"}""", seen.single().body)
        replies["POST /token/introspect"] = { 200 to """{"active":false}""" }
        assertFalse(client().isActive("at"))
    }

    @Test
    fun `complete runs poll exchange and introspect and refuses an inactive token`() = runBlocking {
        replies["GET /device/auth/dc"] = { 200 to """{"refresh_token":"rt1"}""" }
        replies["POST /token/exchange"] = { 200 to """{"access_token":"at","expires_in":60}""" }
        replies["POST /token/introspect"] = { 200 to """{"active":true}""" }
        val auth = DeviceAuth("dc", "X", "u", 30)
        val t = client().complete(auth)
        assertEquals(listOf("/device/auth/dc", "/token/exchange", "/token/introspect"), seen.map { it.path })
        // The credential sent to the server carries Crush's oauth.Token field names.
        val o = client().tokenJson(t).jsonObject
        assertEquals("at", o["access_token"]!!.jsonPrimitive.content)
        assertEquals("rt1", o["refresh_token"]!!.jsonPrimitive.content)
        assertEquals("60", o["expires_in"]!!.jsonPrimitive.content)
        assertTrue(o.containsKey("expires_at"))

        replies["POST /token/introspect"] = { 200 to """{"active":false}""" }
        assertThrows<HyperAuthException> { client().complete(auth) }
        Unit
    }

    /** Closes the connection without a response: what a blocked or dropped network looks like to OkHttp. */
    private fun dropped(): Pair<Int, String> = -1 to ""

    @Test
    fun `polling survives network failures and then succeeds`() = runBlocking {
        var n = 0
        replies["GET /device/auth/dc"] = { if (++n <= 3) dropped() else 200 to """{"refresh_token":"rt1"}""" }
        val reach = CopyOnWriteArrayList<Boolean>()
        assertEquals("rt1", client().pollForRefreshToken("dc", 30, onNetwork = { reach += it }))
        assertTrue(reach.first() == false && reach.last() && reach.size >= 2, reach.toString())
    }

    @Test
    fun `resume wakes the poll before the next tick`() = runBlocking {
        replies["GET /device/auth/dc"] = { 200 to """{"refresh_token":"rt1"}""" }
        val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        val c = client(interval = 60_000)
        val job = async { c.pollForRefreshToken("dc", 120, wake) }
        kotlinx.coroutines.delay(200)
        assertEquals(0, seen.size)
        wake.trySend(Unit)
        assertEquals("rt1", kotlinx.coroutines.withTimeout(5_000) { job.await() })
    }

    @Test
    fun `exchange and introspect are retried on network failure but a rejection is not`() = runBlocking {
        var ex = 0
        var ix = 0
        replies["POST /token/exchange"] = { if (++ex < 3) dropped() else 200 to """{"access_token":"at","expires_in":60}""" }
        replies["POST /token/introspect"] = { if (++ix < 2) dropped() else 200 to """{"active":true}""" }
        assertEquals("at", client().finish("rt1").accessToken)
        assertTrue(ex >= 3 && ix >= 2, "$ex $ix")

        var rej = 0
        replies["POST /token/exchange"] = { rej++; 401 to """{"error":"invalid_grant"}""" }
        assertThrows<HyperAuthException> { client().finish("rt1") }
        assertEquals(1, rej)
        Unit
    }
}
