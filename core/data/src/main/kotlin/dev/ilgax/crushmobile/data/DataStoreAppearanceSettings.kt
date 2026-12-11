package dev.ilgax.crushmobile.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import dev.ilgax.crushmobile.domain.profile.AppearanceSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** [AppearanceSettings] in the app's Preferences DataStore. */
public class DataStoreAppearanceSettings(private val store: DataStore<Preferences>) : AppearanceSettings {
    private val amoledKey = booleanPreferencesKey("appearance_amoled")

    private val stretchLogoKey = booleanPreferencesKey("appearance_stretch_logo")

    override val amoled: Flow<Boolean> = store.data.map { it[amoledKey] ?: false }

    override suspend fun setAmoled(on: Boolean) { store.edit { it[amoledKey] = on } }

    override val stretchLogo: Flow<Boolean> = store.data.map { it[stretchLogoKey] ?: true }

    override suspend fun setStretchLogo(on: Boolean) { store.edit { it[stretchLogoKey] = on } }
}
