package dev.ilgax.crushmobile.domain.oauth

import dev.ilgax.crushmobile.domain.hyper.OAuthToken
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import java.io.IOException

/** The providers Crush signs in with an account on the client (`oauth_openai.go`, `oauth_grok.go`, `oauth_copilot.go`). */
public enum class AccountProvider(val id: String, val displayName: String, val accountLabel: String) {
    ChatGpt("openai", "ChatGPT", "ChatGPT account with subscription"),
    Grok("xai", "Grok", "Grok account with subscription"),
    Copilot("copilot", "GitHub Copilot", "GitHub account with Copilot"),
    ;

    /** OpenAI and xAI also take an API key, so the TUI first asks which one (`auth_method.go`). */
    val offersApiKey: Boolean get() = this != Copilot

    public companion object {
        public fun byId(id: String): AccountProvider? = entries.firstOrNull { it.id == id }
    }
}

/** What the sign-in sheet shows (the TUI's `OAuthState*`). */
public sealed interface ProviderSignInState {
    public data object Starting : ProviderSignInState

    /**
     * Browser flow: open [url], authorize, and the redirect comes back to the phone by itself. When [codeEntry] is set
     * (Grok) a code or callback URL pasted back finishes it too.
     */
    public data class Browser(val url: String, val codeEntry: Boolean) : ProviderSignInState

    /** Device flow: enter [userCode] at [verificationUrl]; valid until [expiresAtMillis]. */
    public data class Device(val userCode: String, val verificationUrl: String, val expiresAtMillis: Long) : ProviderSignInState

    /** Signed in; storing the credential on the Crush machine. */
    public data object Saving : ProviderSignInState
    public data object Done : ProviderSignInState
    public data class Failed(val message: String) : ProviderSignInState
}

/**
 * Account sign-in for ChatGPT, Grok and GitHub Copilot. The TUI runs these flows in its own process, so the phone does:
 * the flow talks to the provider from here and only the resulting token goes to the Crush server, as
 * `SetProviderAPIKey(ScopeGlobal, id, *oauth.Token)` does after `ActionCompleteOAuth` ([WorkspaceSession.saveAccountToken]).
 */
public class ProviderSignIn internal constructor(
    public val provider: AccountProvider,
    private val http: OAuthHttp,
    private val session: WorkspaceSession,
    private val scope: CoroutineScope,
    private val grokOverride: GrokOAuth? = null,
) {
    public constructor(provider: AccountProvider, client: OkHttpClient, session: WorkspaceSession, scope: CoroutineScope) :
        this(provider, OAuthHttp(client), session, scope)

    private val _state = MutableStateFlow<ProviderSignInState>(ProviderSignInState.Starting)
    public val state: StateFlow<ProviderSignInState> = _state.asStateFlow()
    private var job: Job? = null
    private var flow: BrowserFlow? = null

    private val grok get() = grokOverride ?: GrokOAuth(http)

    public fun start() {
        cancel()
        _state.value = ProviderSignInState.Starting
        job = scope.launch { guarded { save(run()) } }
    }

    /** Grok only: finishes with the code (or callback URL) pasted back from the authorization page (`submitCode`). */
    public fun submitCode(input: String) {
        val f = flow ?: run { _state.value = ProviderSignInState.Failed("no browser flow in progress"); return }
        job?.cancel()
        job = scope.launch { guarded { save(f.completeWithCode(input)) } }
    }

    /** Stops polling and closes the loopback listener (`stopPolling`). */
    public fun cancel() {
        job?.cancel()
        flow?.close()
        flow = null
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            flow?.close(); flow = null
            _state.value = ProviderSignInState.Failed(e.message ?: "Sign-in failed")
        }
    }

    private suspend fun save(token: OAuthToken) {
        flow?.close(); flow = null
        _state.value = ProviderSignInState.Saving
        session.saveAccountToken(provider.id, Json.encodeToJsonElement(OAuthToken.serializer(), token))
        _state.value = ProviderSignInState.Done
    }

    private suspend fun run(): OAuthToken = when (provider) {
        AccountProvider.ChatGpt -> {
            val f = try { BrowserFlow.openAi(OpenAiOAuth(http)) } catch (e: OAuthException) { throw OAuthException("failed to start browser auth: ${e.message}", e) }
            flow = f
            _state.value = ProviderSignInState.Browser(f.url, codeEntry = false)
            f.await()
        }
        AccountProvider.Grok -> grokFlow()
        AccountProvider.Copilot -> {
            val copilot = CopilotOAuth(http)
            val dc = try { copilot.requestDeviceCode() } catch (e: OAuthException) { throw OAuthException("failed to initiate device auth: ${e.message}", e) }
            showDevice(dc)
            copilot.pollForToken(dc)
        }
    }

    /** Browser flow first; the device flow when the listener cannot start or the browser flow fails (declined, no callback). */
    private suspend fun grokFlow(): OAuthToken {
        val oauth = grok
        val f = try {
            BrowserFlow.grok(oauth)
        } catch (e: OAuthException) {
            val dc = try { oauth.requestDeviceCode() } catch (d: OAuthException) { throw OAuthException("failed to start browser auth: ${e.message} (device auth: ${d.message})", d) }
            showDevice(dc)
            return oauth.pollForToken(dc.deviceCode, dc.expiresIn)
        }
        flow = f
        _state.value = ProviderSignInState.Browser(f.url, codeEntry = true)
        try {
            return f.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val dc = try { oauth.requestDeviceCode() } catch (d: OAuthException) { throw e }
            f.close(); flow = null
            showDevice(dc)
            return oauth.pollForToken(dc.deviceCode, dc.expiresIn)
        }
    }

    private fun showDevice(dc: DeviceCode) {
        _state.value = ProviderSignInState.Device(dc.userCode, dc.verificationUri, http.now() + dc.expiresIn * 1000L)
    }
}
