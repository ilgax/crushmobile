package dev.ilgax.crushmobile.domain.settings

import kotlinx.serialization.json.JsonObject

/**
 * Reads the config file of one [ConfigScope] as it is on the server (D43). Read-only: every write still goes
 * through `config/set`. A missing file is an empty object.
 */
public interface ConfigFileSource {
    public suspend fun read(scope: ConfigScope): JsonObject

    /** False when the global file's location was taken from the login shell and not from the running server. */
    public val globalVerified: Boolean get() = true
}
