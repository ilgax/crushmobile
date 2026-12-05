package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.domain.chat.CommandFile
import dev.ilgax.crushmobile.domain.chat.CommandFileSource

/** Reads Crush's custom command directories over the SSH connection (D55), the way D43 reads the config files. */
internal class SshCommandFileSource(
    private val launcher: CrushServerLauncher,
    private val socket: String,
    /** The workspace's resolved data directory (`Workspace.data_dir`) and its folder, for a relative one. */
    private val projectDir: () -> Pair<String?, String>,
) : CommandFileSource {
    override suspend fun read(): List<CommandFile> {
        val (dir, folder) = projectDir()
        val d = dir?.takeIf { it.isNotBlank() } ?: ".crush"
        val abs = if (d.startsWith("/")) d else folder.trimEnd('/') + "/" + d
        return launcher.readCommandFiles(socket, abs.trimEnd('/') + "/commands")
    }
}
