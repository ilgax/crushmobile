package dev.ilgax.crushmobile.domain.hyper

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import java.io.IOException
import java.util.concurrent.TimeUnit

/** `hyper.DeviceAuthResponse` (Crush v0.105.0 `internal/oauth/hyper/device.go`). */
@Serializable
public data class DeviceAuth(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_url") val verificationUrl: String,
    @SerialName("expires_in") val expiresIn: Int,
)

/** `oauth.Token` (`internal/oauth/token.go`); serialised as the server's `kind: oauth` credential. */
@Serializable
public data class OAuthToken(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("id_token") val idToken: String = "",
    @SerialName("account_id") val accountId: String = "",
    @SerialName("expires_in") val expiresIn: Int = 0,
    @SerialName("expires_at") val expiresAt: Long = 0,
    @SerialName("no_expiry") val noExpiry: Boolean = false,
)

@Serializable
internal data class PollResponse(
    @SerialName("refresh_token") val refreshToken: String = "",
    val error: String = "",
    @SerialName("error_description") val errorDescription: String = "",
)

@Serializable
internal data class Introspection(val active: Boolean = false)

/** The sign-in failed or was refused (`error_description` from Hyper, or an HTTP failure). */
public open class HyperAuthException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The network failed (no DNS, timeout, reset), as opposed to Hyper answering. Worth retrying. */
public class HyperNetworkException(message: String, cause: Throwable? = null) : HyperAuthException(message, cause)

/**
 * Hyper's OAuth device flow, mirroring Crush v0.105.0 `internal/oauth/hyper/device.go` call for
 * call (`InitiateDeviceAuth`, `PollForToken`/`pollOnce`, `ExchangeToken`, `IntrospectToken`).
 * These requests go from the phone to Hyper directly; only the resulting credential is handed to
 * the Crush server.
 *
 * [baseUrl] is Hyper's `BaseURL()`: `$HYPER_URL` or `https://hyper.charm.land`. [deviceName]
 * is `"Crush (<hostname>)"` in the TUI; [clientId] is the anonymous `x-crush-id` of the install.
 */
public class HyperAuthClient(
    client: OkHttpClient,
    private val deviceName: String,
    private val clientId: String,
    baseUrl: String = DEFAULT_BASE_URL,
    private val pollIntervalMs: Long = POLL_INTERVAL_MS,
    private val now: () -> Long = System::currentTimeMillis,
    private val retryDelayMs: Long = RETRY_DELAY_MS,
    private val maxBackoffMs: Long = MAX_BACKOFF_MS,
) {
    private val base = baseUrl.trimEnd('/')
    private val http = client.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }
    private val wire = Json { encodeDefaults = true }

    /** `InitiateDeviceAuth`: `POST /device/auth {"device_name": ...}`. */
    public suspend fun initiate(): DeviceAuth {
        val body = buildJsonObject { put("device_name", deviceName) }.toString()
        val (code, text) = send(request("/device/auth").post(body.toRequestBody(JSON)).build(), "device auth")
        if (code != 200) throw HyperAuthException("device auth failed: status $code, body \"$text\"")
        return decode(text)
    }

    /**
     * `PollForToken`: `GET /device/auth/{device_code}` every [pollIntervalMs] (5 s) until the
     * refresh token appears or [expiresIn] seconds pass. `authorization_pending` keeps polling;
     * any other Hyper error ends with its `error_description` (Crush has no `slow_down` case, so
     * that is fatal too). Unlike Crush, a failed network (the phone blocks background traffic
     * while the browser is in front) is not fatal: polling continues with backoff and
     * [onNetwork] is told whether the last attempt reached Hyper. Anything sent to [wake] (the
     * app coming back to the foreground) polls at once instead of waiting for the next tick.
     */
    public suspend fun pollForRefreshToken(
        deviceCode: String,
        expiresIn: Int,
        wake: ReceiveChannel<Unit>? = null,
        onNetwork: (reachable: Boolean) -> Unit = {},
    ): String {
        try {
            return withTimeout(expiresIn * 1000L) { pollUntilToken(deviceCode, wake, onNetwork) }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw HyperAuthException("The sign-in code expired. Start again.", e)
        }
    }

    private suspend fun pollUntilToken(deviceCode: String, wake: ReceiveChannel<Unit>?, onNetwork: (Boolean) -> Unit): String {
        var failures = 0
        while (true) {
            val wait = (pollIntervalMs shl failures.coerceAtMost(6)).coerceAtMost(maxOf(maxBackoffMs, pollIntervalMs))
            if (wake == null) delay(wait) else withTimeoutOrNull(wait) { wake.receive() }
            val r = try {
                pollOnce(deviceCode)
            } catch (e: HyperNetworkException) {
                failures++
                onNetwork(false)
                continue
            }
            failures = 0
            onNetwork(true)
            if (r.refreshToken.isNotEmpty()) return r.refreshToken
            if (r.error != "authorization_pending") throw HyperAuthException(r.errorDescription.ifEmpty { r.error })
        }
    }

    internal suspend fun pollOnce(deviceCode: String): PollResponse {
        val req = request("/device/auth/$deviceCode").header("x-crush-id", clientId).get().build()
        val (code, text) = send(req, "token request")
        val result = try {
            json.decodeFromString(PollResponse.serializer(), text)
        } catch (e: kotlinx.serialization.SerializationException) {
            throw HyperAuthException("unmarshal response: ${e.message}: $text", e)
        }
        // As in Crush, a non-200 reply is an error even when its body decoded.
        if (code != 200) throw HyperAuthException("token request failed: status $code body \"$text\"")
        return result
    }

    /** `ExchangeToken`: `POST /token/exchange {"refresh_token"}`; keeps the old refresh token if none comes back. */
    public suspend fun exchange(refreshToken: String): OAuthToken {
        val body = buildJsonObject { put("refresh_token", refreshToken) }.toString()
        val (code, text) = send(request("/token/exchange").post(body.toRequestBody(JSON)).build(), "token exchange")
        if (code != 200) throw HyperAuthException("token exchange failed: status $code body \"$text\"")
        var token = decode<OAuthToken>(text)
        // SetExpiresAt: expires_at = now + expires_in.
        token = token.copy(expiresAt = now() / 1000 + token.expiresIn)
        if (token.refreshToken.isEmpty()) token = token.copy(refreshToken = refreshToken)
        return token
    }

    /** `IntrospectToken` (RFC 7662): `POST /token/introspect {"token"}`; true when `active`. */
    public suspend fun isActive(accessToken: String): Boolean {
        val body = buildJsonObject { put("token", accessToken) }.toString()
        val (code, text) = send(request("/token/introspect").post(body.toRequestBody(JSON)).build(), "token introspection")
        if (code != 200) throw HyperAuthException("token introspection failed: status $code body \"$text\"")
        return decode<Introspection>(text).active
    }

    /**
     * Runs the whole flow after [initiate]: poll, exchange, introspect. Returns the credential
     * the TUI hands to `SetProviderAPIKey`.
     */
    public suspend fun complete(
        auth: DeviceAuth,
        wake: ReceiveChannel<Unit>? = null,
        onNetwork: (reachable: Boolean) -> Unit = {},
    ): OAuthToken = finish(pollForRefreshToken(auth.deviceCode, auth.expiresIn, wake, onNetwork))

    /** Exchange and introspect for [refreshToken], retrying a few times when the network fails. */
    public suspend fun finish(refreshToken: String): OAuthToken {
        val token = retrying { exchange(refreshToken) }
        if (!retrying { isActive(token.accessToken) }) throw HyperAuthException("Hyper reports the new token as inactive")
        return token
    }

    private suspend fun <T> retrying(block: suspend () -> T): T {
        var attempt = 1
        while (true) {
            try {
                return block()
            } catch (e: HyperNetworkException) {
                if (attempt++ >= RETRIES) throw e
                delay(retryDelayMs * attempt)
            }
        }
    }

    private fun request(path: String): Request.Builder =
        Request.Builder().url("$base$path".toHttpUrl())
            .header("Content-Type", "application/json").header("User-Agent", "crush")

    private suspend fun send(req: Request, what: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        try {
            http.newCall(req).execute().use { r -> r.code to r.body.string() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw HyperNetworkException("$what: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    private inline fun <reified T> decode(text: String): T = try {
        json.decodeFromString(text)
    } catch (e: kotlinx.serialization.SerializationException) {
        throw HyperAuthException("unmarshal response: ${e.message}", e)
    }

    /** The credential as the server's `config/provider-key` expects it. */
    public fun tokenJson(token: OAuthToken): JsonElement = wire.encodeToJsonElement(OAuthToken.serializer(), token)

    public companion object {
        public const val DEFAULT_BASE_URL: String = "https://hyper.charm.land"
        public const val POLL_INTERVAL_MS: Long = 5_000
        private const val RETRY_DELAY_MS: Long = 1_000
        private const val MAX_BACKOFF_MS: Long = 15_000
        private const val RETRIES: Int = 4
        private val JSON = "application/json".toMediaType()
    }
}
