package dev.ilgax.crushmobile.domain.profile

import kotlinx.coroutines.flow.Flow

/** The default folders (D36), one per kind of connection, as the user set them in Settings. */
public data class FolderDefaults(val termux: String = DEFAULT_TERMUX, val ssh: String = DEFAULT_SSH) {
    public fun forProfile(p: ConnectionProfile): String = if (p.kind == ProfileKind.LocalTermux) termux else ssh

    public companion object {
        public const val DEFAULT_TERMUX: String = "~/projects"
        public const val DEFAULT_SSH: String = "~"
    }
}

/** Persistence of [FolderDefaults] (DataStore in the app). A blank value means "use the built-in default". */
public interface FolderSettings {
    public val defaults: Flow<FolderDefaults>
    public suspend fun setTermux(path: String)
    public suspend fun setSsh(path: String)
}
