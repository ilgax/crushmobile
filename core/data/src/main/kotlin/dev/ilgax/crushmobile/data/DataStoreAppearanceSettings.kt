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

    override val amoled: Flow<Boolean> = store.data.map { it[amoledKey] ?: false }

    override suspend fun setAmoled(on: Boolean) { store.edit { it[amoledKey] = on } }
}
