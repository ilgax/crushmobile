package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.domain.profile.ConnectionProfile

/** The remote command the terminal tab (D19) runs inside an SSH PTY. */
public object TerminalCommand {
    /**
     * Runs the profile's Crush TUI in [cwd] (or the login shell when there is no workspace).
     * `exec` makes the channel end when Crush ends.
     */
    public fun build(profile: ConnectionProfile, cwd: String?): String {
        val env = "${CrushServerLauncher.PATH_PREFIX} export TERM=xterm-256color COLORTERM=truecolor;"
        if (cwd == null) return "$env exec \"\${SHELL:-sh}\" -l"
        val crush = CrushServerLauncher.expandable(profile.crushCommand, "crush command")
        return "$env cd ${shellQuote(cwd)} && exec $crush"
    }

    /**
     * The inert local process behind the terminal view: it puts its pty in raw mode and copies
     * everything the view writes (keys, pastes, emulator replies) into the FIFO at [fifo], from
     * where the app forwards it to the SSH channel.
     */
    public fun localInputBridge(fifo: String): String = "stty raw -echo 2>/dev/null; exec cat > ${shellQuote(fifo)}"
}
