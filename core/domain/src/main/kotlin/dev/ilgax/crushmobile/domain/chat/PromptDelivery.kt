package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.CrushApiException
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** What a prompt sent while the agent is working does (D67); the app's own setting, not Crush's. */
public enum class BusyPromptMode {
    /** Added to the running turn at its next step, as the TUI does. */
    Steer,

    /** Runs as its own turn after the current one. */
    Queue,
}

/** How one prompt reaches the server (D67). */
internal object PromptDelivery {
    /**
     * A prompt steers (is sent without a run id) only while the session is busy and the setting says so; hidden prompts
     * are harness text that the server leaves as they are when folded, so they keep their own run.
     */
    fun steers(mode: BusyPromptMode, busy: Boolean, hidden: Boolean): Boolean = mode == BusyPromptMode.Steer && busy && !hidden

    sealed interface Result {
        /** The server took it; a steered prompt has nothing more to wait for. */
        data object Accepted : Result

        /** The server answered with a refusal. */
        data class Refused(val message: String) : Result

        /** Transport failure; the prompt was filed in the outbox (with its run id) to go out again. */
        data object Filed : Result

        /** Transport failure and no outbox to keep it in. */
        data class Lost(val message: String) : Result
    }

    /**
     * Posts the prompt: [post] gets null for a steered one, else [runId]. A transport failure refiles it through [refile]
     * (always as a run-id prompt: a steered send has no id to make a retry safe, so the retry queues, D67).
     */
    suspend fun deliver(
        steer: Boolean,
        runId: String,
        canRefile: Boolean,
        post: suspend (runId: String?) -> Unit,
        refile: suspend () -> Unit,
    ): Result =
        try {
            post(if (steer) null else runId)
            Result.Accepted
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            if (e is CrushApiException) Result.Refused(e.message ?: "Could not send the prompt")
            else if (canRefile) { refile(); Result.Filed }
            else Result.Lost(e.message ?: "Could not send the prompt")
        }
}
