package dev.ilgax.crushmobile.domain.oauth

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** The three account sign-ins against a local server that answers with the shapes of Crush v1.0.0's `internal/oauth`. */
class OAuthFlowsTest {
    private class Seen(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private val seen = CopyOnWriteArrayList<Seen>()
    private val replies = HashMap<String, (Seen) -> Pair<Int, String>>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { ex -> handle(ex) }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}"
    private val http = OAuthHttp(OkHttpClient(), now = { 1_000_000_000_000L })

    @AfterEach fun stop() = server.stop(0)

    private fun handle(ex: HttpExchange) {
        val s = Seen(ex.requestMethod, ex.requestURI.path, ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() }, ex.requestBody.readBytes().decodeToString())
        seen += s
        val (code, body) = replies["${s.method} ${s.path}"]?.invoke(s) ?: (404 to "")
        val bytes = body.toByteArray()
        ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) ex.responseBody.write(bytes)
        ex.close()
    }

    private fun form(body: String) = LoopbackServer.parseQuery(body)

    private fun jwt(payload: String) = "e30." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray()) + ".sig"

    // ---- PKCE and URLs ----

    @Test
    fun `pkce S256 matches the RFC 7636 example and generated pairs are consistent`() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.of("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk").challenge)
        val p = Pkce.generate()
        assertEquals(86, p.verifier.length) // 64 bytes, unpadded base64url
        assertEquals(Pkce.of(p.verifier).challenge, p.challenge)
        assertEquals(43, p.challenge.length)
        assertEquals(43, randomToken(32).length)
    }

    @Test
    fun `form encoding is Go's url Values Encode`() {
        assertEquals("a=1&b=x+y%26z&c=%2A~-_.", formEncode(mapOf("b" to "x y&z", "c" to "*~-_.", "a" to "1")))
    }

    @Test
    fun `openai authorization url`() {
        val u = OpenAiOAuth.authorizeUrl("http://localhost:1455/auth/callback", Pkce("v", "CH"), "ST")
        assertEquals(
            "https://auth.openai.com/oauth/authorize?client_id=app_EMoamEEZ73f0CkXaXp7hrann&code_challenge=CH&code_challenge_method=S256" +
                "&codex_cli_simplified_flow=true&id_token_add_organizations=true&originator=crush" +
                "&redirect_uri=http%3A%2F%2Flocalhost%3A1455%2Fauth%2Fcallback&response_type=code" +
                "&scope=openid+profile+email+offline_access&state=ST",
            u,
        )
    }

    @Test
    fun `grok authorization url`() {
        val q = form(GrokOAuth.authorizeUrl("http://127.0.0.1:5555/callback", Pkce("v", "CH"), "ST", "NO").substringAfter('?'))
        assertEquals("b1a00492-073a-47ea-816f-4c329264a828", q["client_id"])
        assertEquals("http://127.0.0.1:5555/callback", q["redirect_uri"])
        assertEquals("openid profile email offline_access grok-cli:access api:access conversations:read conversations:write workspaces:read workspaces:write", q["scope"])
        assertEquals("NO", q["nonce"]); assertEquals("ST", q["state"]); assertEquals("crush", q["referrer"]); assertEquals("S256", q["code_challenge_method"])
        assertTrue(GrokOAuth.authorizeUrl("r", Pkce("v", "c"), "s", "n").startsWith("https://auth.x.ai/oauth2/authorize?"))
    }

    // ---- token parsing ----

    @Test
    fun `openai code exchange posts the verifier and reads the account id from the id token`() = runBlocking {
        val idToken = jwt("""{"https://api.openai.com/auth":{"chatgpt_account_id":"acct-1"}}""")
        replies["POST /oauth/token"] = { 200 to """{"access_token":"at","refresh_token":"rt","id_token":"$idToken","expires_in":3600,"extra":1}""" }
        val t = OpenAiOAuth(http, "$url/oauth/token").exchangeCode("CODE", "http://localhost:1455/auth/callback", Pkce("VER", "CH"))
        assertEquals("at", t.accessToken); assertEquals("rt", t.refreshToken); assertEquals(idToken, t.idToken)
        assertEquals("acct-1", t.accountId); assertEquals(3600, t.expiresIn); assertEquals(1_000_000_000L + 3600, t.expiresAt)
        val r = seen.single()
        assertTrue(r.headers["content-type"]!!.startsWith("application/x-www-form-urlencoded"))
        assertEquals(
            mapOf(
                "grant_type" to "authorization_code", "code" to "CODE", "redirect_uri" to "http://localhost:1455/auth/callback",
                "client_id" to "app_EMoamEEZ73f0CkXaXp7hrann", "code_verifier" to "VER",
            ),
            form(r.body),
        )
    }

    @Test
    fun `account id falls back to the access token and to the top-level claim`() = runBlocking {
        replies["POST /oauth/token"] = { 200 to """{"access_token":"${jwt("""{"chatgpt_account_id":"acct-2"}""")}","id_token":"not-a-jwt","expires_in":60}""" }
        assertEquals("acct-2", OpenAiOAuth(http, "$url/oauth/token").exchangeCode("c", "r", Pkce("v", "c")).accountId)
    }

    @Test
    fun `token errors name the oauth error code but never the body`() = runBlocking {
        replies["POST /oauth/token"] = { 400 to """{"error":"invalid_grant","error_description":"secret-ish detail"}""" }
        val e = assertThrows<OAuthException> { OpenAiOAuth(http, "$url/oauth/token").exchangeCode("c", "r", Pkce("v", "c")) }
        assertEquals("exchange authorization code: token exchange failed: status 400 (invalid_grant)", e.message)
        replies["POST /oauth/token"] = { 200 to """{"refresh_token":"x"}""" }
        assertEquals(
            "exchange authorization code: token response contained no access token",
            assertThrows<OAuthException> { OpenAiOAuth(http, "$url/oauth/token").exchangeCode("c", "r", Pkce("v", "c")) }.message,
        )
        Unit
    }

    @Test
    fun `a token without a lifetime is marked expired`() {
        assertEquals(0, parseTokenResponse("""{"access_token":"a"}""", 5_000_000).expiresAt)
    }

    // ---- Grok device flow ----

    @Test
    fun `grok device code request and polling`() = runBlocking {
        replies["POST /oauth2/device/code"] = { 200 to """{"device_code":"dc","user_code":"AB-12","verification_uri":"https://accounts.x.ai/device","expires_in":600,"interval":5}""" }
        var n = 0
        replies["POST /oauth2/token"] = {
            when (++n) {
                1 -> 400 to """{"error":"authorization_pending"}"""
                2 -> 400 to """{"error":"slow_down"}"""
                else -> 200 to """{"access_token":"at","refresh_token":"rt","expires_in":100}"""
            }
        }
        val grok = GrokOAuth(http, "$url/oauth2/token", "$url/oauth2/device/code", pollIntervalMs = 1)
        val dc = grok.requestDeviceCode()
        assertEquals(DeviceCode("dc", "AB-12", "https://accounts.x.ai/device", 600, 5), dc)
        assertEquals(
            mapOf("client_id" to "b1a00492-073a-47ea-816f-4c329264a828", "scope" to GrokOAuth.SCOPE, "referrer" to "crush"),
            form(seen.first().body),
        )
        val t = grok.pollForToken(dc.deviceCode, dc.expiresIn)
        assertEquals("at", t.accessToken); assertEquals(3, n)
        assertEquals("urn:ietf:params:oauth:grant-type:device_code", form(seen.last().body)["grant_type"])
        assertEquals("dc", form(seen.last().body)["device_code"])
    }

    @Test
    fun `grok polling reports denied and expired codes`() = runBlocking {
        val grok = GrokOAuth(http, "$url/oauth2/token", "$url/oauth2/device/code", pollIntervalMs = 1)
        replies["POST /oauth2/token"] = { 400 to """{"error":"access_denied"}""" }
        assertEquals("authorization was denied", assertThrows<OAuthException> { grok.pollForToken("dc", 60) }.message)
        replies["POST /oauth2/token"] = { 400 to """{"error":"expired_token"}""" }
        assertEquals("device code expired, please try again", assertThrows<OAuthException> { grok.pollForToken("dc", 60) }.message)
        replies["POST /oauth2/token"] = { 500 to "boom" }
        assertTrue(assertThrows<OAuthException> { grok.pollForToken("dc", 60) } is TokenExchangeException)
        replies["POST /oauth2/device/code"] = { 200 to """{"device_code":"","user_code":""}""" }
        assertTrue(assertThrows<OAuthException> { grok.requestDeviceCode() }.message!!.contains("no device or user code"))
        Unit
    }

    // ---- Copilot ----

    private fun copilot() = CopilotOAuth(
        http, "$url/login/device/code", "$url/login/oauth/access_token", "$url/copilot_internal/v2/token", minIntervalSeconds = 0, sleepMs = { 1L },
    )

    @Test
    fun `copilot device flow ends with the copilot token and keeps the github token as refresh token`() = runBlocking {
        replies["POST /login/device/code"] = { 200 to """{"device_code":"dc","user_code":"WDJB-MJHT","verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}""" }
        var n = 0
        replies["POST /login/oauth/access_token"] = {
            when (++n) {
                1 -> 200 to """{"error":"authorization_pending"}"""
                2 -> 200 to """{"error":"slow_down"}"""
                else -> 200 to """{"access_token":"gho_x","token_type":"bearer"}"""
            }
        }
        replies["GET /copilot_internal/v2/token"] = { 200 to """{"token":"tid=1;exp=2","expires_at":1000001800,"refresh_in":1500}""" }
        val c = copilot()
        val dc = c.requestDeviceCode()
        assertEquals(DeviceCode("dc", "WDJB-MJHT", "https://github.com/login/device", 900, 5), dc)
        assertEquals(mapOf("client_id" to "Iv1.b507a08c87ecfe98", "scope" to "read:user"), form(seen.first().body))
        assertEquals("application/json", seen.first().headers["accept"])
        val t = c.pollForToken(dc)
        assertEquals("tid=1;exp=2", t.accessToken); assertEquals("gho_x", t.refreshToken); assertEquals(1_000_001_800L, t.expiresAt)
        assertEquals(1800, t.expiresIn)
        val req = seen.last()
        assertEquals("Bearer gho_x", req.headers["authorization"])
        assertEquals("vscode/1.105.1", req.headers["editor-version"])
        assertEquals("copilot-chat/0.32.4", req.headers["editor-plugin-version"])
        assertEquals("vscode-chat", req.headers["copilot-integration-id"])
        assertEquals("GitHubCopilotChat/0.32.4", req.headers["user-agent"])
    }

    @Test
    fun `copilot failures`() = runBlocking {
        val c = copilot()
        replies["POST /login/oauth/access_token"] = { 200 to """{"error":"access_denied"}""" }
        val dc = DeviceCode("dc", "u", "v", 60, 0)
        assertEquals("authorization failed: access_denied", assertThrows<OAuthException> { c.pollForToken(dc) }.message)
        replies["GET /copilot_internal/v2/token"] = { 403 to "{}" }
        assertEquals("github copilot not available", assertThrows<OAuthException> { c.copilotToken("gho") }.message)
        replies["GET /copilot_internal/v2/token"] = { 401 to """{"error":"bad"}""" }
        assertTrue(assertThrows<OAuthException> { c.copilotToken("gho") }.message!!.startsWith("copilot token request failed: token exchange failed: status 401"))
        replies["POST /login/device/code"] = { 500 to "nope" }
        assertEquals("device code request failed: 500 - nope", assertThrows<OAuthException> { c.requestDeviceCode() }.message)
        Unit
    }

    // ---- Browser flow on the loopback listener ----

    private fun get(u: String, method: String = "GET", headers: Map<String, String> = emptyMap()): Pair<Int, HttpURLConnection> {
        val c = URI(u).toURL().openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        c.requestMethod = method
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        return c.responseCode to c
    }

    private fun grokFlow(): BrowserFlow {
        replies["POST /oauth2/token"] = { 200 to """{"access_token":"at","refresh_token":"rt","expires_in":100}""" }
        return BrowserFlow.grok(GrokOAuth(http, "$url/oauth2/token", "$url/oauth2/device/code"))
    }

    @Test
    fun `grok browser flow receives the redirect on the loopback listener and exchanges the code`() = runBlocking {
        val f = grokFlow()
        f.use {
            assertTrue(Regex("http://127\\.0\\.0\\.1:\\d+/callback").matches(f.redirectUri), f.redirectUri)
            val q = form(f.url.substringAfter('?'))
            assertEquals(f.redirectUri, q["redirect_uri"])
            val pending = async { f.await() }
            val (status, c) = get(f.redirectUri + "?code=AUTHCODE&state=" + q["state"])
            assertEquals(200, status)
            assertEquals("https://accounts.x.ai", c.getHeaderField("Access-Control-Allow-Origin"))
            assertEquals("true", c.getHeaderField("Access-Control-Allow-Private-Network"))
            assertTrue(c.inputStream.readBytes().decodeToString().contains("Signed in"))
            assertEquals("at", pending.await().accessToken)
            val ex = form(seen.single().body)
            assertEquals("AUTHCODE", ex["code"]); assertEquals(f.redirectUri, ex["redirect_uri"]); assertNotNull(ex["code_verifier"])
            assertEquals(Pkce.of(ex["code_verifier"]!!).challenge, q["code_challenge"])
        }
    }

    @Test
    fun `callback preflight and other paths`() = runBlocking {
        grokFlow().use { f ->
            val (s, c) = get(f.redirectUri, "OPTIONS", mapOf("Origin" to "https://accounts.x.ai"))
            assertEquals(204, s)
            assertEquals("GET, OPTIONS", c.getHeaderField("Access-Control-Allow-Methods"))
            assertEquals(404, get(f.redirectUri.replace("/callback", "/other")).first)
        }
    }

    @Test
    fun `a redirect with a wrong state or an error fails the flow`() = runBlocking {
        grokFlow().use { f ->
            val a = async { runCatching { f.await() }.exceptionOrNull() }
            get(f.redirectUri + "?code=c&state=wrong")
            assertEquals("authorization state mismatch", a.await()?.message)
        }
        grokFlow().use { f ->
            val a = async { runCatching { f.await() }.exceptionOrNull() }
            val (_, c) = get(f.redirectUri + "?error=access_denied&error_description=No+thanks")
            assertTrue(c.inputStream.readBytes().decodeToString().contains("access_denied"))
            assertEquals("authorization failed: access_denied: No thanks", a.await()?.message)
        }
        grokFlow().use { f ->
            val a = async { runCatching { f.await() }.exceptionOrNull() }
            get(f.redirectUri + "?state=" + form(f.url.substringAfter('?'))["state"])
            assertEquals("authorization response contained no code", a.await()?.message)
        }
        Unit
    }

    @Test
    fun `a pasted callback url or bare code finishes the flow`() = runBlocking {
        grokFlow().use { f ->
            val state = form(f.url.substringAfter('?'))["state"]!!
            assertEquals("at", f.completeWithCode("  http://127.0.0.1:1/callback?code=PASTED&state=$state ").accessToken)
            assertEquals("PASTED", form(seen.last().body)["code"])
            assertEquals("at", f.completeWithCode("BARE").accessToken)
            assertEquals("BARE", form(seen.last().body)["code"])
            assertEquals("authorization state mismatch", assertThrows<OAuthException> { f.completeWithCode("http://h/callback?code=c&state=nope") }.message)
            assertEquals("pasted URL contained no code", assertThrows<OAuthException> { f.completeWithCode("http://h/callback?state=$state") }.message)
            assertEquals("authorization failed: access_denied: ", assertThrows<OAuthException> { f.completeWithCode("http://h/callback?error=access_denied") }.message)
            assertEquals("no code entered", assertThrows<OAuthException> { f.completeWithCode("  ") }.message)
        }
    }

    @Test
    fun `openai browser flow binds a registered port and redirects to localhost`() {
        val f = try { BrowserFlow.openAi(OpenAiOAuth(http, "$url/oauth/token")) } catch (e: OAuthException) { return } // 1455 and 1457 both taken on this machine
        f.use {
            assertTrue(Regex("http://localhost:(1455|1457)/auth/callback").matches(f.redirectUri), f.redirectUri)
            assertTrue(f.url.startsWith("https://auth.openai.com/oauth/authorize?"))
            assertEquals(f.redirectUri, form(f.url.substringAfter('?'))["redirect_uri"])
            assertFalse(f.url.contains("verifier"))
        }
    }

    @Test
    fun `closing the flow frees the port`() {
        val f = grokFlow()
        val port = f.redirectUri.substringAfter("127.0.0.1:").substringBefore('/').toInt()
        f.close()
        java.net.ServerSocket(port, 0, InetAddress.getLoopbackAddress()).close()
    }
}
