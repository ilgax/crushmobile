package dev.ilgax.crushmobile.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.ProfileRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Saved servers as one JSON document in a Preferences DataStore. Secrets never go in here. */
public class DataStoreProfileRepository(private val store: DataStore<Preferences>) : ProfileRepository {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val ser = ListSerializer(ConnectionProfile.serializer())
    private val key = stringPreferencesKey("profiles_v1")

    override val profiles: Flow<List<ConnectionProfile>> = store.data.map { decode(it[key]) }

    private fun decode(text: String?): List<ConnectionProfile> =
        if (text.isNullOrBlank()) emptyList() else runCatching { json.decodeFromString(ser, text) }.getOrDefault(emptyList()).map(::migrate)

    /** D68: the Termux profile used to be called "This device (Termux)"; a name the user chose stays. */
    private fun migrate(p: ConnectionProfile): ConnectionProfile =
        if (p.id == ConnectionProfile.TERMUX_ID && p.name == ConnectionProfile.LEGACY_TERMUX_NAME) p.copy(name = ConnectionProfile.TERMUX_NAME) else p

    override suspend fun get(id: String): ConnectionProfile? = profiles.first().firstOrNull { it.id == id }

    override suspend fun upsert(profile: ConnectionProfile) {
        store.edit { p ->
            val list = decode(p[key])
            val i = list.indexOfFirst { it.id == profile.id }
            p[key] = json.encodeToString(ser, if (i >= 0) list.toMutableList().also { it[i] = profile } else list + profile)
        }
    }

    override suspend fun delete(id: String) {
        store.edit { p -> p[key] = json.encodeToString(ser, decode(p[key]).filter { it.id != id }) }
    }
}
