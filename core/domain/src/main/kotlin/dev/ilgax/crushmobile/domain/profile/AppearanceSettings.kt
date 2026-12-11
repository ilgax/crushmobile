package dev.ilgax.crushmobile.domain.profile

import kotlinx.coroutines.flow.Flow

/** Look-and-feel preferences of the app itself (DataStore in the app). */
public interface AppearanceSettings {
    /** Pure black backgrounds in dark themes; off by default. */
    public val amoled: Flow<Boolean>
    public suspend fun setAmoled(on: Boolean)

    /** Stretch one random letter of the CRUSH logo, as the Crush terminal app does (D69); on by default. */
    public val stretchLogo: Flow<Boolean>
    public suspend fun setStretchLogo(on: Boolean)
}
