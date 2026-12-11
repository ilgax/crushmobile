package dev.ilgax.crushmobile.domain.profile

import dev.ilgax.crushmobile.domain.chat.BusyPromptMode
import kotlinx.coroutines.flow.Flow

/** App-wide choices about sending prompts (DataStore in the app, D67); Crush's own config is not involved. */
public interface PromptSettings {
    /** What a prompt sent while the agent is working does; [BusyPromptMode.Steer] by default. */
    public val busyPromptMode: Flow<BusyPromptMode>
    public suspend fun setBusyPromptMode(mode: BusyPromptMode)
}
