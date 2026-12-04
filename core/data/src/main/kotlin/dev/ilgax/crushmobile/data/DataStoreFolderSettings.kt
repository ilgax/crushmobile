package dev.ilgax.crushmobile.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.ilgax.crushmobile.domain.profile.FolderDefaults
import dev.ilgax.crushmobile.domain.profile.FolderSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** [FolderDefaults] in the app's Preferences DataStore (D36). A blank value falls back to the built-in default. */
public class DataStoreFolderSettings(private val store: DataStore<Preferences>) : FolderSettings {
    private val termuxKey = stringPreferencesKey("default_folder_termux")
    private val sshKey = stringPreferencesKey("default_folder_ssh")

    override val defaults: Flow<FolderDefaults> = store.data.map {
        FolderDefaults(
            termux = it[termuxKey]?.trim().takeUnless { v -> v.isNullOrEmpty() } ?: FolderDefaults.DEFAULT_TERMUX,
            ssh = it[sshKey]?.trim().takeUnless { v -> v.isNullOrEmpty() } ?: FolderDefaults.DEFAULT_SSH,
        )
    }

    override suspend fun setTermux(path: String) { store.edit { it[termuxKey] = path.trim() } }
    override suspend fun setSsh(path: String) { store.edit { it[sshKey] = path.trim() } }
}
