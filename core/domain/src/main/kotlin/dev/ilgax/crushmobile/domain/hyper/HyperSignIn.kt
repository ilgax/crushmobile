package dev.ilgax.crushmobile.domain.hyper

import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/** What the Hyper sign-in sheet shows. */
public sealed interface HyperSignInState {
    public data object Starting : HyperSignInState

    /** Waiting for the user to approve [userCode] at [verificationUrl]; valid until [expiresAtMillis]. */
    public data class Waiting(val userCode: String, val verificationUrl: String, val expiresAtMillis: Long, val offline: Boolean = false) : HyperSignInState

    /** Signed in; storing the credential on the Crush machine and starting the agent. */
    public data object Saving : HyperSignInState
    public data object Done : HyperSignInState
    public data class Failed(val message: String) : HyperSignInState
}

/**
 * "Use Prism (Charm Hyper)" (D37): the device flow of Crush's `oauth_hyper.go`, then what the
 * TUI does with the result, through the server API: `SetProviderAPIKey(ScopeGlobal, "hyper",
 * token)`, `UpdatePreferredModel(ScopeGlobal, large, hyper/prism)` (and small `prism-flash` when
 * none is set), then agent init. Nothing is written to the Crush machine by any other route.
 */
public class HyperSignIn(
    private val auth: HyperAuthClient,
    private val session: WorkspaceSession,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow<HyperSignInState>(HyperSignInState.Starting)
    public val state: StateFlow<HyperSignInState> = _state.asStateFlow()
    private var job: Job? = null
    private var device: DeviceAuth? = null
    private var expiresAt = 0L
    private var refreshToken: String? = null
    private var token: OAuthToken? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** The app is back in the foreground: poll now rather than at the next tick. */
    public fun onResume() { wake.trySend(Unit) }

    /**
     * Starts a sign-in. After a failure, an unexpired device code is polled again (or, if the
     * refresh token had already arrived, exchanged again) before a new code is requested.
     */
    public fun start() {
        job?.cancel()
        _state.value = HyperSignInState.Starting
        job = scope.launch {
            try {
                val known = device?.takeIf { now() < expiresAt }
                val d = known ?: auth.initiate().also {
                    device = it; expiresAt = now() + it.expiresIn * 1000L; refreshToken = null
                }
                fun waiting(offline: Boolean) {
                    _state.value = HyperSignInState.Waiting(d.userCode, d.verificationUrl, expiresAt, offline)
                }
                waiting(false)
                val ready = token ?: run {
                    val refresh = refreshToken ?: auth.pollForRefreshToken(
                        d.deviceCode, ((expiresAt - now()) / 1000).toInt().coerceAtLeast(1), wake, { waiting(!it) },
                    ).also { refreshToken = it }
                    _state.value = HyperSignInState.Saving
                    // Hyper rotates refresh tokens, so a spent one is never exchanged twice: keep the result.
                    auth.finish(refresh).also { token = it }
                }
                _state.value = HyperSignInState.Saving
                session.useHyperToken(auth.tokenJson(ready))
                device = null; refreshToken = null; token = null
                _state.value = HyperSignInState.Done
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // Hyper refused the code (denied, expired): a new one is needed, not a re-poll.
                if (e is HyperAuthException && e !is HyperNetworkException && refreshToken == null) device = null
                _state.value = HyperSignInState.Failed(e.message ?: "Sign-in failed")
            }
        }
    }

    public fun cancel() { job?.cancel() }
}
