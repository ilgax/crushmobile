package dev.ilgax.crushmobile.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import dev.ilgax.crushmobile.domain.profile.TerminalSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** [TerminalSettings] in the app's Preferences DataStore. */
public class DataStoreTerminalSettings(private val store: DataStore<Preferences>) : TerminalSettings {
    private val onDeviceKey = booleanPreferencesKey("terminal_on_device")

    override val onDevice: Flow<Boolean> = store.data.map { it[onDeviceKey] ?: true }

    override suspend fun setOnDevice(on: Boolean) { store.edit { it[onDeviceKey] = on } }
}
