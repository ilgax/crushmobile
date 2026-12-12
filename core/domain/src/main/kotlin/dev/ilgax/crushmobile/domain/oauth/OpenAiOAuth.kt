package dev.ilgax.crushmobile.domain.oauth

import dev.ilgax.crushmobile.domain.hyper.OAuthToken

/** What a browser flow needs to turn the redirect's code into a token. */
internal interface CodeExchange {
    suspend fun exchangeCode(code: String, redirectUri: String, pkce: Pkce): OAuthToken
}

/**
 * ChatGPT sign-in, ported from Crush v1.0.0 `internal/oauth/openai` (`oauth.go`, `flow.go`): the Codex
 * CLI's PKCE browser flow. The redirect is a loopback URI on a port OpenAI allow-lists (1455, then 1457).
 */
internal class OpenAiOAuth(private val http: OAuthHttp, private val tokenEndpoint: String = "$ISSUER/oauth/token") : CodeExchange {
    override suspend fun exchangeCode(code: String, redirectUri: String, pkce: Pkce): OAuthToken = try {
        requestToken(
            mapOf(
                "grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirectUri,
                "client_id" to CLIENT_ID, "code_verifier" to pkce.verifier,
            ),
        )
    } catch (e: OAuthException) {
        throw OAuthException("exchange authorization code: ${e.message}", e)
    }

    private suspend fun requestToken(form: Map<String, String>): OAuthToken {
        val (status, body) = http.postForm(tokenEndpoint, form)
        if (status != 200) throw TokenExchangeException(status, body)
        val token = parseTokenResponse(body, http.now())
        // The account id travels in the ID token (the access token when the ID token is unusable); the ChatGPT backend needs it on every request.
        val claims = jwtPayload(token.idToken) ?: jwtPayload(token.accessToken)
        return token.copy(accountId = chatGptAccountId(claims))
    }

    companion object {
        const val CLIENT_ID: String = "app_EMoamEEZ73f0CkXaXp7hrann"
        const val ISSUER: String = "https://auth.openai.com"
        const val SCOPE: String = "openid profile email offline_access"

        /** Codex registers 1455 with 1457 as the fallback. */
        val CALLBACK_PORTS: List<Int> = listOf(1455, 1457)
        const val CALLBACK_PATH: String = "/auth/callback"

        /** `AuthorizeURL`. */
        fun authorizeUrl(redirectUri: String, pkce: Pkce, state: String): String =
            "$ISSUER/oauth/authorize?" + formEncode(
                mapOf(
                    "response_type" to "code", "client_id" to CLIENT_ID, "redirect_uri" to redirectUri, "scope" to SCOPE,
                    "code_challenge" to pkce.challenge, "code_challenge_method" to "S256",
                    "id_token_add_organizations" to "true", "codex_cli_simplified_flow" to "true",
                    "state" to state, "originator" to "crush",
                ),
            )
    }
}
