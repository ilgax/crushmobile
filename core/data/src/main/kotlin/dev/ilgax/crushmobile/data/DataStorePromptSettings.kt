package dev.ilgax.crushmobile.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.ilgax.crushmobile.domain.chat.BusyPromptMode
import dev.ilgax.crushmobile.domain.profile.PromptSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** [PromptSettings] in the app's Preferences DataStore. */
public class DataStorePromptSettings(private val store: DataStore<Preferences>) : PromptSettings {
    private val key = stringPreferencesKey("prompt_busy_mode")

    override val busyPromptMode: Flow<BusyPromptMode> =
        store.data.map { p -> BusyPromptMode.entries.firstOrNull { it.name == p[key] } ?: BusyPromptMode.Steer }

    override suspend fun setBusyPromptMode(mode: BusyPromptMode) { store.edit { it[key] = mode.name } }
}
