package dev.ilgax.crushmobile.domain.oauth

import dev.ilgax.crushmobile.domain.hyper.OAuthToken
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * GitHub Copilot sign-in, ported from Crush v1.0.0 `internal/oauth/copilot` (`oauth.go`, `http.go`):
 * GitHub's device flow, then the Copilot token exchanged for the GitHub token. The Copilot token is the
 * credential's access token; the GitHub token is kept as its refresh token.
 */
internal class CopilotOAuth(
    private val http: OAuthHttp,
    private val deviceCodeUrl: String = "https://github.com/login/device/code",
    private val accessTokenUrl: String = "https://github.com/login/oauth/access_token",
    private val copilotTokenUrl: String = "https://api.github.com/copilot_internal/v2/token",
    private val minIntervalSeconds: Int = 5,
    private val sleepMs: (Int) -> Long = { it * 1000L },
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** `RequestDeviceCode`. */
    suspend fun requestDeviceCode(): DeviceCode {
        val (status, body) = http.postForm(deviceCodeUrl, mapOf("client_id" to CLIENT_ID, "scope" to "read:user"), formHeaders)
        if (status != 200) throw OAuthException("device code request failed: $status - $body")
        return try {
            json.decodeFromString(DeviceCode.serializer(), body)
        } catch (e: kotlinx.serialization.SerializationException) {
            throw OAuthException("decode device code response: ${e.message}", e)
        }
    }

    /**
     * `PollForToken`: waits [DeviceCode.interval] (at least 5 s) before each attempt; `slow_down` adds 5 s;
     * gives up when the code expires.
     */
    suspend fun pollForToken(dc: DeviceCode): OAuthToken {
        var interval = maxOf(dc.interval, minIntervalSeconds)
        val deadline = http.now() + dc.expiresIn * 1000L
        while (http.now() < deadline) {
            delay(sleepMs(interval))
            when (val r = tryGetToken(dc.deviceCode)) {
                is Attempt.Done -> return r.token
                Attempt.Pending -> Unit
                Attempt.SlowDown -> interval += 5
            }
        }
        throw OAuthException("authorization timed out")
    }

    private sealed interface Attempt {
        data class Done(val token: OAuthToken) : Attempt
        data object Pending : Attempt
        data object SlowDown : Attempt
    }

    @Serializable
    private data class AccessTokenResponse(@SerialName("access_token") val accessToken: String = "", val error: String = "")

    private suspend fun tryGetToken(deviceCode: String): Attempt {
        val form = mapOf("client_id" to CLIENT_ID, "device_code" to deviceCode, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code")
        val (_, body) = http.postForm(accessTokenUrl, form, formHeaders)
        val r = try {
            json.decodeFromString(AccessTokenResponse.serializer(), body)
        } catch (e: kotlinx.serialization.SerializationException) {
            throw OAuthException("decode access token response: ${e.message}", e)
        }
        return when (r.error) {
            "" -> if (r.accessToken.isEmpty()) Attempt.Pending else Attempt.Done(copilotToken(r.accessToken))
            "authorization_pending" -> Attempt.Pending
            "slow_down" -> Attempt.SlowDown
            else -> throw OAuthException("authorization failed: ${r.error}")
        }
    }

    @Serializable
    private data class CopilotTokenResponse(val token: String = "", @SerialName("expires_at") val expiresAt: Long = 0)

    /** `getCopilotToken`: 403 means the account has no Copilot. `expires_in` is the time left (`SetExpiresIn`). */
    suspend fun copilotToken(githubToken: String): OAuthToken {
        val (status, body) = http.get(copilotTokenUrl, mapOf("Accept" to "application/json", "Authorization" to "Bearer $githubToken") + HEADERS)
        if (status == 403) throw OAuthException("github copilot not available")
        if (status != 200) throw OAuthException("copilot token request failed: ${TokenExchangeException(status, body).message}")
        val r = try {
            json.decodeFromString(CopilotTokenResponse.serializer(), body)
        } catch (e: kotlinx.serialization.SerializationException) {
            throw OAuthException("decode copilot token response: ${e.message}", e)
        }
        return OAuthToken(
            accessToken = r.token, refreshToken = githubToken, expiresAt = r.expiresAt,
            expiresIn = (r.expiresAt - http.now() / 1000).toInt(),
        )
    }

    companion object {
        const val CLIENT_ID: String = "Iv1.b507a08c87ecfe98"
        private const val USER_AGENT = "GitHubCopilotChat/0.32.4"

        /** `copilot.Headers()`. */
        val HEADERS: Map<String, String> = mapOf(
            "User-Agent" to USER_AGENT,
            "Editor-Version" to "vscode/1.105.1",
            "Editor-Plugin-Version" to "copilot-chat/0.32.4",
            "Copilot-Integration-Id" to "vscode-chat",
        )
        private val formHeaders = mapOf("Accept" to "application/json", "User-Agent" to USER_AGENT)
    }
}
