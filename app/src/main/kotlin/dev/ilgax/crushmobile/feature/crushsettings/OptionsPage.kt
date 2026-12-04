package dev.ilgax.crushmobile.feature.crushsettings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.api.model.LSPClientInfo
import dev.ilgax.crushmobile.domain.settings.Restart
import dev.ilgax.crushmobile.domain.settings.SettingsCatalog
import dev.ilgax.crushmobile.ui.components.SectionLabel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Options & LSP (D41-4): context, auto-summarize, notifications, attribution and the theme up front; the rest behind Show more. */
@Composable
fun OptionsPage(env: SettingsEnv) {
    val specs = listOf(SettingsCatalog.general, SettingsCatalog.terminalUi, SettingsCatalog.experimental, SettingsCatalog.lspGlobal)
    TieredBody(specs, emptyList(), env, "area/Options", more = {
        SectionLabel("Language servers")
        LspSection(env)
        SectionLabel("Hooks")
        EntityList(env, "hooks", SettingsCatalog.hooks, NewEntity("Add hook event", "command", "Command", build = { c -> JsonArray(listOf(JsonObject(mapOf("command" to JsonPrimitive(c))))) }), subtitle = { _, b -> "" })
        SectionLabel("Custom tools")
        EntityList(
            env, "custom_tools", SettingsCatalog.customTool, NewEntity("Add custom tool", "command", "Command"),
            subtitle = { _, b -> (b?.get("description") as? JsonPrimitive)?.contentOrNull.orEmpty() },
        )
    })
}

@Composable
private fun LspSection(env: SettingsEnv) {
    var states by remember { mutableStateOf<Map<String, LSPClientInfo>>(emptyMap()) }
    var note by remember { mutableStateOf<String?>(null) }
    var starting by remember { mutableStateOf(false) }
    fun load() = env.scope.launch { states = runCatching { env.session.withApi { a, id -> a.listLsps(id) } }.getOrDefault(emptyMap()) }
    LaunchedEffect(Unit) { load() }
    EntityList(
        env, "lsp", SettingsCatalog.lspServer, NewEntity("Add language server", "command", "Command"),
        subtitle = { name, b ->
            val st = states[name]?.state?.let { (it as? JsonPrimitive)?.contentOrNull }
            listOfNotNull(st?.let { "State: $it" }, (b?.get("command") as? JsonPrimitive)?.contentOrNull).joinToString(" · ")
        },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ starting = true }) { Text("Start for file") }
        OutlinedButton({ env.scope.launch { runCatching { env.session.withApi { a, id -> a.stopLsps(id) } }.onFailure { note = it.message }.onSuccess { note = "All language servers stopped; they start again when a matching file is used." }; load() } }) { Text("Stop all") }
        OutlinedButton({ load() }) { Text("Refresh") }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (states.isEmpty()) Text("No language server is running.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    states.values.filter { it.error != null }.forEach { Text("${it.name}: ${it.error}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    if (starting) {
        var path by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { starting = false }, title = { Text("Start language server") },
            text = {
                androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Crush picks the server by the file's type. Enter a file in the workspace.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(path, { path = it }, singleLine = true, label = { Text("File path") })
                }
            },
            confirmButton = {
                TextButton({
                    starting = false
                    env.scope.launch { runCatching { env.session.withApi { a, id -> a.startLsp(id, path.trim()) } }.onFailure { note = it.message }.onSuccess { note = null }; load() }
                }, enabled = path.isNotBlank()) { Text("Start") }
            },
            dismissButton = { TextButton({ starting = false }) { Text("Cancel") } },
        )
    }
}

/** Detail pages of the entries listed in [OptionsPage]. */
@Composable
fun OptionsEntityPage(id: String, name: String, env: SettingsEnv, onGone: () -> Unit) {
    when (id) {
        SettingsCatalog.lspServer.id -> {
            TieredBody(listOf(SettingsCatalog.lspServer), listOf(name), env, "entity/$id")
            RemoveEntityButton(env, "lsp", name, "language server", onGone)
        }
        SettingsCatalog.customTool.id -> {
            val tool = SettingsCatalog.customTool
            val toolLevel = tool.copy(groups = tool.groups.map { g -> g.copy(settings = g.settings.filter { !it.path.contains(".actions.") }) }.filter { it.settings.isNotEmpty() })
            TieredBody(listOf(toolLevel), listOf(name), env, "entity/$id")
            SectionLabel("Actions")
            val actions = (env.controller.value("custom_tools.*.actions", name) as? JsonObject)?.keys.orEmpty()
            val actionSettings = tool.settings.filter { it.path.contains(".actions.") }
            actions.forEach { act ->
                SectionLabel(act)
                actionSettings.forEach { st -> SettingRow(st, env.actions(st, listOf(name, act))) }
                OutlinedButton({ env.scope.launch { env.controller.removeRaw(dev.ilgax.crushmobile.api.ConfigPath.of("custom_tools", name, "actions", act), Restart.Agent) } }) { Text("Remove action $act") }
            }
            var adding by remember { mutableStateOf(false) }
            OutlinedButton({ adding = true }) { Text("Add action") }
            if (adding) {
                var n by remember { mutableStateOf("") }
                var cmd by remember { mutableStateOf("") }
                AlertDialog(
                    onDismissRequest = { adding = false }, title = { Text("Add action") },
                    text = {
                        androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(n, { n = it }, singleLine = true, label = { Text("Name") })
                            OutlinedTextField(cmd, { cmd = it }, singleLine = true, label = { Text("Command") })
                        }
                    },
                    confirmButton = {
                        TextButton({
                            adding = false
                            env.scope.launch { env.controller.setRaw(dev.ilgax.crushmobile.api.ConfigPath.of("custom_tools", name, "actions", n.trim()), JsonObject(mapOf("command" to JsonPrimitive(cmd))), Restart.Agent) }
                        }, enabled = n.isNotBlank() && cmd.isNotBlank()) { Text("Add") }
                    },
                    dismissButton = { TextButton({ adding = false }) { Text("Cancel") } },
                )
            }
            RemoveEntityButton(env, "custom_tools", name, "custom tool", onGone)
        }
        SettingsCatalog.hooks.id -> {
            Text("Runs on the $name event.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ObjectArrayEditor(
                env, "hooks.*", listOf(name), SettingsCatalog.hooks.settings,
                title = { (it["name"] as? JsonPrimitive)?.contentOrNull ?: (it["command"] as? JsonPrimitive)?.contentOrNull.orEmpty() },
                addLabel = "Add hook", newElement = { JsonObject(mapOf("command" to JsonPrimitive("echo hook"))) },
            )
            RemoveEntityButton(env, "hooks", name, "event and its hooks", onGone)
        }
    }
}
