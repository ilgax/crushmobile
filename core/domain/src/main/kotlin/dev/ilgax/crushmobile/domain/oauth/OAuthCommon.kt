package dev.ilgax.crushmobile.domain.oauth

import dev.ilgax.crushmobile.domain.hyper.OAuthToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/** The PKCE proof key (S256) of the browser flows (`openai.NewPKCE`, `grok.NewPKCE`). */
public data class Pkce(val verifier: String, val challenge: String) {
    public companion object {
        /** A 64-byte random verifier, base64url without padding, as in Crush. */
        public fun generate(random: SecureRandom = SecureRandom()): Pkce = of(randomToken(64, random))

        public fun of(verifier: String): Pkce =
            Pkce(verifier, b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.UTF_8))))
    }
}

internal fun b64url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

/** `randomToken`: [n] random bytes as unpadded base64url (state is 32, the PKCE verifier 64). */
public fun randomToken(n: Int, random: SecureRandom = SecureRandom()): String =
    b64url(ByteArray(n).also(random::nextBytes))

/**
 * Go's `url.Values.Encode`: keys sorted, `QueryEscape` for both sides (space is `+`; `-_.~` stay).
 * Crush builds its authorization URLs with it, so the app does too.
 */
public fun formEncode(values: Map<String, String>): String =
    values.toSortedMap().entries.joinToString("&") { (k, v) -> queryEscape(k) + "=" + queryEscape(v) }

internal fun queryEscape(s: String): String = buildString {
    for (b in s.toByteArray(Charsets.UTF_8)) {
        val c = b.toInt() and 0xff
        when {
            c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code -> append(c.toChar())
            c == ' '.code -> append('+')
            else -> append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
    }
}

/** The sign-in failed or was refused. [message] is shown to the user. */
public open class OAuthException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** `oauth.TokenExchangeError`: the token endpoint answered with a non-success status. The body is kept but never shown. */
public class TokenExchangeException(public val statusCode: Int, internal val body: String) : OAuthException(describe(statusCode, body)) {
    /** The standard OAuth error code of the body (RFC 6749 section 5.2, RFC 8628 section 3.5), or "". */
    public val errorCode: String get() = oauthErrorCode(body).takeIf { it in KNOWN_CODES }.orEmpty()

    public companion object {
        private val KNOWN_CODES = setOf(
            "invalid_request", "invalid_client", "invalid_grant", "unauthorized_client", "unsupported_grant_type", "invalid_scope",
            "access_denied", "server_error", "temporarily_unavailable", "authorization_pending", "slow_down", "expired_token",
        )

        private fun describe(status: Int, body: String): String {
            val code = oauthErrorCode(body).takeIf { it in KNOWN_CODES }
            return if (code != null) "token exchange failed: status $status ($code)" else "token exchange failed: status $status"
        }
    }
}

/** The `error` member of a token endpoint's JSON body, or "". */
public fun oauthErrorCode(body: String): String =
    runCatching { (Json.parseToJsonElement(body) as? JsonObject)?.get("error")?.let { (it as? JsonPrimitive)?.contentOrNull } }.getOrNull().orEmpty()

@Serializable
internal data class TokenResponse(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("id_token") val idToken: String = "",
    @SerialName("expires_in") val expiresIn: Int = 0,
)

private val lenient = Json { ignoreUnknownKeys = true }

/**
 * `requestToken`'s decoding (OpenAI and Grok share it): fails without an access token, and
 * `expires_at = now + expires_in` (`SetExpiresAt`; 0 when the response has no lifetime, which makes
 * Crush refresh at once).
 */
internal fun parseTokenResponse(body: String, nowMillis: Long): OAuthToken {
    val tr = try {
        lenient.decodeFromString(TokenResponse.serializer(), body)
    } catch (e: kotlinx.serialization.SerializationException) {
        throw OAuthException("decode token response: ${e.message}", e)
    }
    if (tr.accessToken.isEmpty()) throw OAuthException("token response contained no access token")
    return OAuthToken(
        accessToken = tr.accessToken, refreshToken = tr.refreshToken, idToken = tr.idToken, expiresIn = tr.expiresIn,
        expiresAt = if (tr.expiresIn > 0) nowMillis / 1000 + tr.expiresIn else 0,
    )
}

/** The three-part JWT's payload as an object, or null (`ParseJWTClaims` accepts nothing else). */
internal fun jwtPayload(token: String): JsonObject? {
    val parts = token.split('.')
    if (parts.size != 3 || parts[1].isEmpty()) return null
    val bytes = runCatching { Base64.getUrlDecoder().decode(parts[1]) }.getOrNull() ?: return null
    return runCatching { lenient.parseToJsonElement(bytes.decodeToString()).jsonObject }.getOrNull()
}

/** `ExtractAccountID`: `chatgpt_account_id`, else the one under the `https://api.openai.com/auth` claim. */
internal fun chatGptAccountId(claims: JsonObject?): String {
    if (claims == null) return ""
    (claims["chatgpt_account_id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { return it }
    return ((claims["https://api.openai.com/auth"] as? JsonObject)?.get("chatgpt_account_id") as? JsonPrimitive)?.contentOrNull.orEmpty()
}

/** The phone's own HTTP calls of the sign-ins; a thin seam so tests can talk to a local server. */
internal class OAuthHttp(client: OkHttpClient, private val now: () -> Long = System::currentTimeMillis) {
    private val http = client.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()

    fun now(): Long = now.invoke()

    /** POST [form] urlencoded; returns the status and the body. */
    suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val body = FormBody.Builder().also { b -> form.forEach { (k, v) -> b.add(k, v) } }.build()
        return send(Request.Builder().url(url).post(body).also { r -> headers.forEach { (k, v) -> r.header(k, v) } }.build())
    }

    suspend fun get(url: String, headers: Map<String, String>): Pair<Int, String> =
        send(Request.Builder().url(url).get().also { r -> headers.forEach { (k, v) -> r.header(k, v) } }.build())

    private suspend fun send(req: Request): Pair<Int, String> = withContext(Dispatchers.IO) {
        try {
            http.newCall(req).execute().use { r -> r.code to r.body.string() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw OAuthException(e.message ?: e.javaClass.simpleName, e)
        }
    }
}
