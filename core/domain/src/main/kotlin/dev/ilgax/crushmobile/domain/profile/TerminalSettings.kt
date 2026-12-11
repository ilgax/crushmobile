package dev.ilgax.crushmobile.domain.profile

import kotlinx.coroutines.flow.Flow

/** Where the agent's terminals run (D66; DataStore in the app). */
public interface TerminalSettings {
    /** Run the agent's terminals on this device, shown in a panel above the composer; on by default. */
    public val onDevice: Flow<Boolean>
    public suspend fun setOnDevice(on: Boolean)
}
