package dev.ilgax.crushmobile.domain.profile

import kotlinx.serialization.Serializable

/** Where the Crush server of a [ConnectionProfile] runs. */
@Serializable
public enum class ProfileKind {
    /** A server reached over SSH (R-A): everything lives on that machine. */
    Remote,

    /** The user's Termux on this phone (L2), reached over its own loopback sshd. */
    LocalTermux,
}

/** How the app logs in over SSH. */
@Serializable
public enum class AuthKind {
    /** The app's non-exportable Android Keystore key (D29). */
    AppKey,

    /** A key the user imported, stored encrypted (D29). */
    ImportedKey,

    /** Password / keyboard-interactive, asked for each time unless remembered (D30). */
    Password,
}

/** One saved server. Secrets (keys, passwords) are never part of the profile; see [SecretStore]. */
@Serializable
public data class ConnectionProfile(
    val id: String,
    val name: String,
    val kind: ProfileKind = ProfileKind.Remote,
    val host: String,
    val port: Int = 22,
    val user: String,
    val auth: AuthKind = AuthKind.AppKey,
    /** Unix socket of `crush server` on the server; `~/` and `$HOME/` are expanded there. */
    val socketPath: String = DEFAULT_SOCKET_PATH,
    /** The command that starts Crush on the server (a name on PATH or a path). */
    val crushCommand: String = DEFAULT_CRUSH_COMMAND,
    /** Most recently opened workspace paths, newest first. */
    val recentWorkspaces: List<String> = emptyList(),
) {
    public companion object {
        public const val DEFAULT_SOCKET_PATH: String = "~/.crush-mobile/crush.sock"
        public const val DEFAULT_CRUSH_COMMAND: String = "crush"

        /** Fixed settings of the Termux profile (D11): its own sshd on loopback, key only. */
        public const val TERMUX_PORT: Int = 8122
        public const val TERMUX_ID: String = "local-termux"
        public const val TERMUX_NAME: String = "This device"

        /** Name the Termux profile had before D68; saved copies with exactly this name are renamed on load. */
        public const val LEGACY_TERMUX_NAME: String = "This device (Termux)"

        /** The (single) local Termux profile; the user name is filled in by the onboarding. */
        public fun termux(user: String = "", crushCommand: String = DEFAULT_CRUSH_COMMAND): ConnectionProfile = ConnectionProfile(
            id = TERMUX_ID, name = TERMUX_NAME, kind = ProfileKind.LocalTermux, host = "127.0.0.1",
            port = TERMUX_PORT, user = user, auth = AuthKind.AppKey, crushCommand = crushCommand,
            socketPath = "~/.crush-mobile/crush.sock",
        )

        const val MAX_RECENT: Int = 8
    }

    /** Remembers [path] as the most recent workspace. */
    public fun withRecentWorkspace(path: String): ConnectionProfile =
        copy(recentWorkspaces = (listOf(path) + recentWorkspaces.filter { it != path }).take(MAX_RECENT))
}
