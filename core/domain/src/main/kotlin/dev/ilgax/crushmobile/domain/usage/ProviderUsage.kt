package dev.ilgax.crushmobile.domain.usage

import dev.ilgax.crushmobile.api.CrushJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import java.io.IOException
import java.util.concurrent.TimeUnit

/** What the last fetches reported: Hyper's credit balance and the quota meters of [meterProvider] (unfiltered). */
public data class UsageState(
    val credits: Int? = null,
    val meters: List<UsageMeter> = emptyList(),
    val meterProvider: String? = null,
)

/** What the TUI header shows for the model in use (`header.go`): credits when it is Hyper, and the meters it draws from. */
public data class UsageDisplay(val credits: Int?, val meters: List<UsageMeter>) {
    public val isEmpty: Boolean get() = credits == null && meters.isEmpty()

    /** The header's tail: "◆ 1,234 · ◆ 5h 42% · weekly 12%". Empty when there is nothing to show. */
    public fun headerParts(): List<String> = buildList {
        credits?.let { add("◆ " + UsageFormat.credits(it)) }
        if (meters.isNotEmpty()) add("◆ " + meters.joinToString(" · ") { it.headerSegment() })
    }

    public companion object {
        /** `IsHyper() && hyperCredits != nil` and `usageForCurrentModel()`, from the config's large model. */
        public fun of(state: UsageState, config: JsonElement?): UsageDisplay {
            val sel = ProviderUsage.largeModel(config)
            val credits = if (sel?.first == ProviderUsage.HYPER) state.credits else null
            val spec = sel?.let { ProviderUsage.provider(config, it.first)?.get("usage") }?.let(UsageSpec::fromJson)
            val meters = if (sel != null && spec != null && state.meterProvider == sel.first) UsageParser.forModel(state.meters, spec, sel.second) else emptyList()
            return UsageDisplay(credits, meters)
        }
    }
}

/**
 * Hyper credits and provider quota meters (D74), fetched from the phone as the TUI does from its process (`ui.go`
 * `fetchHyperCredits`, `usage.go` `fetchUsage`): a direct call to Hyper's `/v1/credits` and to the provider's declared
 * usage endpoint with the token stored in the Crush config, refreshing an expired OAuth token through the server first.
 * Both are read when the workspace opens, whenever the large model changes and every minute; failures are silent and
 * keep the last figure.
 */
internal class ProviderUsage(
    private val scope: CoroutineScope,
    private val config: StateFlow<JsonElement?>,
    private val refreshToken: suspend (providerId: String) -> Unit,
    private val connected: () -> Boolean,
    private val busy: () -> Boolean = { false },
    private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build(),
    private val hyperUrl: String = HYPER_URL,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val _state = MutableStateFlow(UsageState())
    val state: StateFlow<UsageState> = _state.asStateFlow()

    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            config.map { largeModel(it) }.distinctUntilChanged().collect { sel ->
                // The plan's limits belong to the model in use: drop the old provider's figures and read the new ones.
                if (_state.value.meterProvider != sel?.first) _state.value = _state.value.copy(meters = emptyList(), meterProvider = null)
                if (connected()) refreshAll()
            }
        }
        scope.launch {
            while (true) {
                delay(POLL_MS)
                // As the TUI: while a run is busy every response refreshes the balance, so the poll covers idle time
                // only (the turn end refreshes it, `turnFinished`). The quota meters are polled regardless.
                if (connected()) { if (!busy()) fetchCredits(); fetchUsage() }
            }
        }
    }

    /** After an agent turn ends: the balance moved. */
    fun turnFinished() { scope.launch { if (connected()) fetchCredits() } }

    private suspend fun refreshAll() { fetchCredits(); fetchUsage() }

    private suspend fun fetchCredits() {
        val sel = largeModel(config.value)
        if (sel?.first != HYPER) return
        try {
            val key = bearer(HYPER) ?: return
            val body = call(Request.Builder().url("${hyperUrl.trimEnd('/')}/v1/credits").header("Authorization", "Bearer $key").build())
            _state.value = _state.value.copy(credits = parseCredits(body))
        } catch (e: CancellationException) { throw e } catch (_: Exception) { /* a flaky endpoint never nags; the last figure stays */ }
    }

    private suspend fun fetchUsage() {
        val sel = largeModel(config.value) ?: return
        val id = sel.first
        val spec = provider(config.value, id)?.takeIf { !isDisabled(it) }?.get("usage")?.let(UsageSpec::fromJson) ?: return
        try {
            val key = bearer(id) ?: return
            val method = spec.method.trim().ifEmpty { "GET" }.uppercase()
            val rb = Request.Builder().url(spec.url).header("Accept", "application/json")
            if (key.isNotEmpty()) rb.header("Authorization", "Bearer $key")
            if (method == "GET") rb.get() else rb.header("Content-Type", "application/json").method(method, spec.body.ifEmpty { "{}" }.toRequestBody(JSON))
            (provider(config.value, id)?.get("extra_headers") as? JsonObject)?.forEach { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { rb.header(k, it) } }
            val meters = UsageParser.parse(call(rb.build()), spec)
            // A switch away from this provider while the request ran leaves nothing to show.
            if (largeModel(config.value)?.first == id) _state.value = _state.value.copy(meters = meters, meterProvider = id)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /**
     * The credential the provider is called with: the OAuth access token (renewed through the server when it is within its
     * refresh buffer), else a literal api_key. A key that is a `$VAR` or `$(cmd)` reference only resolves on the machine
     * running Crush, so it has no figures here; null.
     */
    private suspend fun bearer(id: String): String? {
        var p = provider(config.value, id) ?: return null
        var oauth = p["oauth"] as? JsonObject
        if (oauth != null && expired(oauth)) {
            try { withContext(Dispatchers.IO) { refreshToken(id) } } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            p = provider(config.value, id) ?: return null
            oauth = p["oauth"] as? JsonObject
        }
        (oauth?.get("access_token") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { return it }
        val key = (p["api_key"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return key.takeIf { it.isNotEmpty() && !it.contains('$') }
    }

    /** `oauth.Token.IsExpired`: now within max(expires_in/10, 60s) of `expires_at`. */
    private fun expired(t: JsonObject): Boolean {
        fun n(k: String) = (t[k] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong() ?: 0L
        if ((t["no_expiry"] as? JsonPrimitive)?.contentOrNull == "true") return false
        return nowSeconds() >= n("expires_at") - maxOf(n("expires_in") / 10, MIN_REFRESH_BUFFER)
    }

    private suspend fun call(req: Request): String = withContext(Dispatchers.IO) {
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            text
        }
    }

    companion object {
        const val HYPER = "hyper"
        const val HYPER_URL = "https://hyper.charm.land"
        const val POLL_MS = 60_000L
        private const val MIN_REFRESH_BUFFER = 60L // internal/oauth/token.go minRefreshBuffer
        private val JSON = "application/json".toMediaType()

        /** `(provider id, model id)` of `models.large`, or null. */
        fun largeModel(config: JsonElement?): Pair<String, String>? {
            val m = ((config as? JsonObject)?.get("models") as? JsonObject)?.get("large") as? JsonObject ?: return null
            val p = (m["provider"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() } ?: return null
            return p to (m["model"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        }

        fun provider(config: JsonElement?, id: String): JsonObject? =
            ((config as? JsonObject)?.get("providers") as? JsonObject)?.get(id) as? JsonObject

        private fun isDisabled(p: JsonObject) = (p["disable"] as? JsonPrimitive)?.contentOrNull == "true"

        /** `hyper.FetchCredits`: `balance` as an integer; absent or null (a team showing dollars) means no figure. */
        fun parseCredits(body: String): Int? {
            val o = CrushJson.parseToJsonElement(body) as? JsonObject ?: throw IOException("unexpected credits response")
            val b = o["balance"] as? JsonPrimitive ?: return null
            if (b.contentOrNull == null) return null
            return b.content.toIntOrNull() ?: throw IOException("unexpected credits balance")
        }
    }
}
