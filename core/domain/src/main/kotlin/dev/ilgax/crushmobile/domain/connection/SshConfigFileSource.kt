package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.domain.settings.ConfigFileSource
import dev.ilgax.crushmobile.domain.settings.ConfigScope
import dev.ilgax.crushmobile.transport.SshTransport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.IOException

/**
 * `cat`s the global (`ScopeGlobal`) and project (`<data_dir>/crush.json`) config files over the SSH
 * connection (D43). Termux is the same, its sshd is reached the same way.
 */
internal class SshConfigFileSource(
    private val transport: SshTransport,
    private val launcher: CrushServerLauncher,
    private val socket: String,
    /** The workspace's resolved data directory (`Workspace.data_dir`) and its folder, for a relative one. */
    private val projectDir: () -> Pair<String?, String>,
) : ConfigFileSource {
    private var global: GlobalConfigLocation? = null
    @Volatile override var globalVerified: Boolean = true
        private set

    override suspend fun read(scope: ConfigScope): JsonObject {
        val path = when (scope) {
            ConfigScope.Global -> (global ?: launcher.globalConfigLocation(socket).also { global = it; globalVerified = it.fromServer }).path
            ConfigScope.Project -> {
                val (dir, folder) = projectDir()
                val d = dir?.takeIf { it.isNotBlank() } ?: ".crush"
                (if (d.startsWith("/")) d else folder.trimEnd('/') + "/" + d).trimEnd('/') + "/crush.json"
            }
        }
        return readFile(path)
    }

    private suspend fun readFile(path: String): JsonObject {
        val q = shellQuote(path)
        val r = transport.run("sh -c " + shellQuote("if [ -f $q ]; then cat $q; fi"), 15_000)
        if (!r.ok) throw IOException("Cannot read $path: " + r.stderr.trim().ifBlank { "exit ${r.exit}" })
        if (r.stdout.isBlank()) return JsonObject(emptyMap())
        return try {
            Json.parseToJsonElement(r.stdout) as? JsonObject ?: throw IOException("$path is not a JSON object")
        } catch (e: kotlinx.serialization.SerializationException) {
            throw IOException("$path is not valid JSON: ${e.message}")
        }
    }
}
