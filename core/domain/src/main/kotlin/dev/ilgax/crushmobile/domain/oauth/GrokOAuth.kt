package dev.ilgax.crushmobile.domain.oauth

import dev.ilgax.crushmobile.domain.hyper.OAuthToken
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** RFC 8628 device authorization (`grok.DeviceCode`, `copilot.DeviceCode`). */
@Serializable
public data class DeviceCode(
    @SerialName("device_code") val deviceCode: String = "",
    @SerialName("user_code") val userCode: String = "",
    @SerialName("verification_uri") val verificationUri: String = "",
    @SerialName("expires_in") val expiresIn: Int = 0,
    @SerialName("interval") val interval: Int = 0,
)

/**
 * Grok sign-in, ported from Crush v1.0.0 `internal/oauth/grok` (`oauth.go`, `device.go`, `flow.go`):
 * the Grok CLI's PKCE browser flow with an OS-assigned loopback port and the fixed `/callback` path
 * (xAI registers the redirect by path, `http://127.0.0.1:{any port}/callback`), and the device flow as the fallback.
 */
internal class GrokOAuth(
    private val http: OAuthHttp,
    private val tokenEndpoint: String = "$ISSUER/oauth2/token",
    private val deviceCodeEndpoint: String = "$ISSUER/oauth2/device/code",
    private val pollIntervalMs: Long = POLL_INTERVAL_MS,
) : CodeExchange {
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
        return parseTokenResponse(body, http.now())
    }

    /** `RequestDeviceCode`. */
    suspend fun requestDeviceCode(): DeviceCode {
        val (status, body) = http.postForm(deviceCodeEndpoint, mapOf("client_id" to CLIENT_ID, "scope" to SCOPE, "referrer" to "crush"))
        if (status != 200) throw OAuthException("request device code: status $status body \"$body\"")
        val dc = try {
            Json { ignoreUnknownKeys = true }.decodeFromString(DeviceCode.serializer(), body)
        } catch (e: kotlinx.serialization.SerializationException) {
            throw OAuthException("decode device code response: ${e.message}", e)
        }
        if (dc.deviceCode.isEmpty() || dc.userCode.isEmpty()) throw OAuthException("device code response contained no device or user code")
        return dc
    }

    /**
     * `PollForToken`: polls at once, then every 5 s (the server's `interval` is not used, as in Crush;
     * `slow_down` adds 5 s) until the code is approved, expires (15 minutes when [expiresIn] is not positive) or is denied.
     */
    suspend fun pollForToken(deviceCode: String, expiresIn: Int): OAuthToken {
        var interval = pollIntervalMs
        val deadline = http.now() + (if (expiresIn <= 0) 15 * 60 else expiresIn) * 1000L
        while (true) {
            try {
                return requestToken(
                    mapOf("grant_type" to "urn:ietf:params:oauth:grant-type:device_code", "device_code" to deviceCode, "client_id" to CLIENT_ID),
                )
            } catch (e: TokenExchangeException) {
                when (oauthErrorCode(e.body)) {
                    "authorization_pending" -> Unit
                    "slow_down" -> interval += pollIntervalMs
                    "expired_token" -> throw OAuthException("device code expired, please try again")
                    "access_denied" -> throw OAuthException("authorization was denied")
                    else -> throw e
                }
            }
            if (http.now() >= deadline) throw OAuthException("device code expired, please try again")
            delay(interval)
        }
    }

    companion object {
        const val CLIENT_ID: String = "b1a00492-073a-47ea-816f-4c329264a828"
        const val ISSUER: String = "https://auth.x.ai"
        const val SCOPE: String = "openid profile email offline_access grok-cli:access " +
            "api:access conversations:read conversations:write workspaces:read workspaces:write"
        const val CALLBACK_PATH: String = "/callback"
        const val ACCOUNTS_ORIGIN: String = "https://accounts.x.ai"
        const val POLL_INTERVAL_MS: Long = 5_000

        /** `AuthorizeURL`. */
        fun authorizeUrl(redirectUri: String, pkce: Pkce, state: String, nonce: String): String =
            "$ISSUER/oauth2/authorize?" + formEncode(
                mapOf(
                    "response_type" to "code", "client_id" to CLIENT_ID, "redirect_uri" to redirectUri, "scope" to SCOPE,
                    "code_challenge" to pkce.challenge, "code_challenge_method" to "S256",
                    "state" to state, "nonce" to nonce, "referrer" to "crush",
                ),
            )
    }
}
