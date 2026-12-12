package dev.ilgax.crushmobile.domain.oauth

import dev.ilgax.crushmobile.domain.hyper.OAuthToken
import kotlinx.coroutines.CompletableDeferred
import java.io.Closeable
import java.net.URI
import java.security.SecureRandom

/**
 * The interactive PKCE authorization shared by ChatGPT and Grok (`BrowserFlow` in `openai/flow.go` and
 * `grok/flow.go`): a loopback listener receives the redirect while the user authorizes in the phone's
 * browser, then the code is exchanged for tokens.
 *
 * Differences kept from Crush: ChatGPT binds 1455 (then 1457) and redirects to `http://localhost:PORT/auth/callback`;
 * Grok binds any port and redirects to `http://127.0.0.1:PORT/callback`, whose callback answers CORS for
 * `https://accounts.x.ai` and a private-network preflight. Deviation: [url] (the authorization URL) is opened
 * directly; Crush opens its own `/auth/start` handoff page first, which only exists to let the desktop tab close itself.
 */
internal class BrowserFlow private constructor(
    val subject: String,
    private val exchange: CodeExchange,
    private val pkce: Pkce,
    private val state: String,
    private val redirectHost: String,
    private val callbackPath: String,
    private val cors: Boolean,
    ports: List<Int>,
    authorizeUrl: (redirectUri: String, pkce: Pkce, state: String) -> String,
) : Closeable {
    private val result = CompletableDeferred<Map<String, String>>()
    private val server: LoopbackServer = LoopbackServer.bind(ports, ::handle)
    val redirectUri: String = "http://$redirectHost:${server.port}$callbackPath"

    /** The authorization URL to open in the browser. */
    val url: String = authorizeUrl(redirectUri, pkce, state)

    private fun handle(r: LoopbackRequest): LoopbackResponse {
        if (r.path != callbackPath) return LoopbackResponse(404, body = "not found")
        val headers = buildMap {
            put("Content-Type", "text/html; charset=utf-8")
            if (cors) {
                put("Access-Control-Allow-Origin", GrokOAuth.ACCOUNTS_ORIGIN)
                put("Access-Control-Allow-Private-Network", "true")
            }
        }
        if (cors && r.method == "OPTIONS") return LoopbackResponse(204, headers + ("Access-Control-Allow-Methods" to "GET, OPTIONS"))
        result.complete(r.query) // the first redirect wins; a second is dropped (Go: `select ... default`)
        return LoopbackResponse(200, headers, landingPage(subject, r.query["error"].orEmpty(), r.query["error_description"].orEmpty()))
    }

    /**
     * `Wait`: suspends until the browser redirects back, then exchanges the code. Fails when the callback reports
     * an error, the state does not match or the code is missing.
     */
    suspend fun await(): OAuthToken {
        val q = result.await()
        q["error"]?.takeIf { it.isNotEmpty() }?.let { throw OAuthException("authorization failed: $it: ${q["error_description"].orEmpty()}") }
        if (q["state"].orEmpty() != state) throw OAuthException("authorization state mismatch")
        val code = q["code"].orEmpty()
        if (code.isEmpty()) throw OAuthException("authorization response contained no code")
        return exchange.exchangeCode(code, redirectUri, pkce)
    }

    /**
     * `CompleteWithCode` (Grok): finishes with the callback URL or the bare code pasted back from the authorization page.
     * The state is checked when the paste carries one; a bare code has none.
     */
    suspend fun completeWithCode(input: String): OAuthToken {
        val text = input.trim()
        if (text.isEmpty()) throw OAuthException("no code entered")
        val code: String
        var pastedState = ""
        val uri = runCatching { URI(text) }.getOrNull()
        if (uri != null && !uri.scheme.isNullOrEmpty() && !uri.host.isNullOrEmpty()) {
            val q = LoopbackServer.parseQuery(uri.rawQuery.orEmpty())
            q["error"]?.takeIf { it.isNotEmpty() }?.let { throw OAuthException("authorization failed: $it: ${q["error_description"].orEmpty()}") }
            code = q["code"].orEmpty()
            if (code.isEmpty()) throw OAuthException("pasted URL contained no code")
            pastedState = q["state"].orEmpty()
        } else {
            code = text
        }
        if (pastedState.isNotEmpty() && pastedState != state) throw OAuthException("authorization state mismatch")
        return exchange.exchangeCode(code, redirectUri, pkce)
    }

    override fun close() = server.close()

    companion object {
        fun openAi(oauth: OpenAiOAuth, random: SecureRandom = SecureRandom()): BrowserFlow = BrowserFlow(
            "OpenAI", oauth, Pkce.generate(random), randomToken(32, random), "localhost", OpenAiOAuth.CALLBACK_PATH, cors = false,
            OpenAiOAuth.CALLBACK_PORTS, OpenAiOAuth::authorizeUrl,
        )

        fun grok(oauth: GrokOAuth, random: SecureRandom = SecureRandom()): BrowserFlow {
            val nonce = randomToken(32, random)
            return BrowserFlow(
                "Grok", oauth, Pkce.generate(random), randomToken(32, random), "127.0.0.1", GrokOAuth.CALLBACK_PATH, cors = true,
                listOf(0),
            ) { redirect, pkce, state -> GrokOAuth.authorizeUrl(redirect, pkce, state, nonce) }
        }

        internal fun landingPage(subject: String, error: String, description: String): String {
            fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
            val (title, text) =
                if (error.isEmpty()) "Signed in" to "You can return to Crush now."
                else "Authorization failed" to esc(error) + (if (description.isNotEmpty()) ": " + esc(description) else "")
            return "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
                "<title>${esc(subject)}</title></head><body style=\"font-family:sans-serif;text-align:center;margin-top:20vh\">" +
                "<h2>$title</h2><p>$text</p></body></html>"
        }
    }
}
