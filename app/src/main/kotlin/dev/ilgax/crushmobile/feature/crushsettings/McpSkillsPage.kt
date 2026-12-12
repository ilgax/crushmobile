package dev.ilgax.crushmobile.feature.crushsettings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.api.model.MCPClientInfo
import dev.ilgax.crushmobile.api.model.SkillInfo
import dev.ilgax.crushmobile.domain.settings.ConfigScope
import dev.ilgax.crushmobile.domain.settings.Restart
import dev.ilgax.crushmobile.domain.settings.SettingsCatalog
import dev.ilgax.crushmobile.domain.workspace.RepoToggles
import dev.ilgax.crushmobile.domain.workspace.ToggleScope
import dev.ilgax.crushmobile.ui.components.GroupHeader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private fun MCPClientInfo.loaded() = state == "connected" || state == "starting"

/**
 * MCP & skills (D41-3): up front only what is loaded, per `mcp/states` (connected or starting) and
 * the active skills (`GET skills`, which lists the skills Crush has loaded: enabled and discovered).
 * Adding servers, sign-in, failed or disabled entries, refreshes and Docker sit behind Show more.
 */
@Composable
fun McpSkillsPage(env: SettingsEnv) {
    var states by remember { mutableStateOf<Map<String, MCPClientInfo>>(emptyMap()) }
    var skills by remember { mutableStateOf<List<SkillInfo>>(emptyList()) }
    var note by remember { mutableStateOf<String?>(null) }
    fun load() = env.scope.launch {
        states = runCatching { env.session.withApi { a, id -> a.mcpStates(id) } }.getOrDefault(emptyMap())
        skills = runCatching { env.session.withApi { a, id -> a.listSkills(id) } }.getOrDefault(emptyList())
    }
    // Live (D73): an MCP or skills event changes the shared status, which reloads these lists.
    val live by env.session.details.collectAsStateWithLifecycle()
    LaunchedEffect(env.config, live.mcps, live.skills) { load() }

    GroupHeader("MCP servers running")
    val loaded = states.values.filter { it.loaded() }
    if (loaded.isEmpty()) Text("None", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    loaded.forEach { McpRow(it, env) }
    GroupHeader("Skills loaded")
    if (skills.isEmpty()) Text("None", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    skills.forEach { sk ->
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text(sk.name.ifBlank { sk.id }, style = MaterialTheme.typography.titleSmall)
            if (sk.description.isNotBlank()) Text(sk.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }

    TieredBody(listOf(SettingsCatalog.skills), emptyList(), env, "area/McpSkills", more = {
        GroupHeader("All MCP servers")
        val configured = (env.controller.value("mcp") as? JsonObject)?.keys.orEmpty()
        val notLoaded = (configured + states.keys).distinct().filter { states[it]?.loaded() != true }
        notLoaded.forEach { name -> McpRow(states[name] ?: MCPClientInfo(name = name, state = "disabled"), env) }
        if (notLoaded.isEmpty()) Text("None", style = MaterialTheme.typography.bodySmall)
        EntityList(
            env, "mcp", SettingsCatalog.mcpServer, NewEntity("Add MCP server", "command", "Command (stdio) "),
        )
        GroupHeader("Docker MCP")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ env.scope.launch { note = runCatching { env.session.withApi { a, id -> a.mcpDockerEnable(id) } }.fold({ "Docker MCP enabled." }, { it.message }); load() } }) { Text("Enable") }
            OutlinedButton({ env.scope.launch { note = runCatching { env.session.withApi { a, id -> a.mcpDockerDisable(id) } }.fold({ "Docker MCP disabled." }, { it.message }); load() } }) { Text("Disable") }
        }
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        // The TUI's Toggle MCPs / Toggle Skills (D75): Global writes the config flag, "This project" the repository's override
        // (not .crush/crush.json). Servers stop and start at once and skills apply from the next message, so no restart is asked.
        val toggleScope = if (env.controller.scope.value == ConfigScope.Project) ToggleScope.Local else ToggleScope.Global
        val overrides by env.session.overrides.collectAsStateWithLifecycle()
        GroupHeader(if (toggleScope == ToggleScope.Local) "MCP servers on and off (this project)" else "MCP servers on and off (global)")
        RepoToggles.mcpRows(env.config, states.values.toList(), overrides).forEach { r ->
            ToggleRow(r.name, r.status(toggleScope).takeIf { it != "connected" }, r.on(toggleScope)) { on ->
                env.scope.launch { env.controller.perform(Restart.None) { env.session.setMcpDisabled(r.name, !on, toggleScope) }; load() }
            }
        }
        GroupHeader(if (toggleScope == ToggleScope.Local) "Skills on and off (this project)" else "Skills on and off (global)")
        RepoToggles.skillRows(env.config, live.skills, overrides).forEach { r ->
            ToggleRow(r.name, null, r.on(toggleScope)) { on ->
                env.scope.launch { env.controller.perform(Restart.None) { env.session.setSkillDisabled(r.name, !on, toggleScope) }; load() }
            }
        }
        OutlinedButton({ load() }) { Text("Refresh") }
    })
}

@Composable
private fun ToggleRow(name: String, note: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(on, onChange)
    }
}

@Composable
private fun McpRow(info: MCPClientInfo, env: SettingsEnv) {
    Card(colors = settingsCardColors(), shape = SettingsCardShape, modifier = Modifier.fillMaxWidth().clickable { env.navigate("entity/${SettingsCatalog.mcpServer.id}/${info.name}") }) {
        Column(Modifier.padding(12.dp)) {
            Text(info.name, style = MaterialTheme.typography.titleSmall)
            Text(
                listOfNotNull(info.state, info.toolCount?.takeIf { it > 0 }?.let { "$it tools" }, info.promptCount?.takeIf { it > 0 }?.let { "$it prompts" }, info.resourceCount?.takeIf { it > 0 }?.let { "$it resources" }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            info.error?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** One MCP server: live state and actions, then its configuration (all behind Show more, D42). */
@Composable
fun McpServerPage(name: String, env: SettingsEnv, back: () -> Unit) {
    var info by remember { mutableStateOf<MCPClientInfo?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var authUrl by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    fun load() = env.scope.launch { info = runCatching { env.session.withApi { a, id -> a.mcpStates(id) }[name] }.getOrNull() }
    LaunchedEffect(env.config) { load() }
    fun run(label: String, block: suspend (dev.ilgax.crushmobile.api.CrushApi, String) -> Unit) = env.scope.launch {
        note = runCatching { env.session.withApi { a, id -> block(a, id) } }.fold({ "$label done." }, { it.message })
        load()
    }
    Text(info?.let { "State: ${it.state}" } ?: "State: not running", style = MaterialTheme.typography.titleSmall)
    info?.error?.takeIf { it.isNotBlank() }?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ run("Start") { a, id -> a.mcpStart(id, name) } }) { Text("Start") }
        OutlinedButton({ run("Refresh tools") { a, id -> a.mcpRefreshTools(id, name) } }) { Text("Tools") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ run("Refresh prompts") { a, id -> a.mcpRefreshPrompts(id, name) } }) { Text("Prompts") }
        OutlinedButton({ run("Refresh resources") { a, id -> a.mcpRefreshResources(id, name) } }) { Text("Resources") }
    }
    if (info?.state == "needs auth" || (env.controller.value("mcp.*.oauth", name) as? JsonPrimitive)?.content == "true") {
        OutlinedButton({
            // The call blocks until the browser flow ends; meanwhile poll for the URL to show.
            env.scope.launch { run("Sign-in") { a, id -> a.mcpAuth(id, name) }.join(); authUrl = null }
            env.scope.launch {
                repeat(60) {
                    val u = runCatching { env.session.withApi { a, id -> a.mcpAuthUrl(id, name) } }.getOrNull()
                    if (u != null) { authUrl = u; return@launch }
                    delay(1000)
                }
            }
        }) { Text("Sign in with OAuth") }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    TieredBody(listOf(SettingsCatalog.mcpServer), listOf(name), env, "entity/mcp-server/$name", more = {
        RemoveEntityButton(env, "mcp", name, "MCP server", back)
    })
    authUrl?.let { u ->
        AlertDialog(
            onDismissRequest = { authUrl = null }, title = { Text("Sign in to $name") },
            text = { Text(u, style = MaterialTheme.typography.bodySmall) },
            confirmButton = { TextButton({ runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) { Text("Open browser") } },
            dismissButton = { TextButton({ authUrl = null }) { Text("Close") } },
        )
    }
}
