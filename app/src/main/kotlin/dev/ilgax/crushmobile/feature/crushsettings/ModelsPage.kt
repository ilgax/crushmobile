package dev.ilgax.crushmobile.feature.crushsettings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.api.ConfigPath
import dev.ilgax.crushmobile.domain.settings.ConfigSchema
import dev.ilgax.crushmobile.domain.settings.Restart
import dev.ilgax.crushmobile.domain.settings.SettingsCatalog
import dev.ilgax.crushmobile.domain.oauth.AccountProvider
import dev.ilgax.crushmobile.feature.shell.AppViewModel
import dev.ilgax.crushmobile.ui.components.GroupHeader
import dev.ilgax.crushmobile.ui.components.GradientButton
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** A model a provider offers, reduced to what the pickers need. */
data class ModelChoice(val provider: String, val providerName: String, val id: String, val name: String, val efforts: List<Pair<String, String>>, val defaultEffort: String, val thinking: Boolean)

private fun JsonElement?.str(k: String) = ((this as? JsonObject)?.get(k) as? JsonPrimitive)?.contentOrNull.orEmpty()

private fun parseModels(providerId: String, providerName: String, models: JsonElement?): List<ModelChoice> =
    (models as? JsonArray).orEmpty().mapNotNull { m ->
        val o = m as? JsonObject ?: return@mapNotNull null
        val r = o["reasoning"] as? JsonObject
        ModelChoice(
            providerId, providerName, o.str("id"), o.str("name").ifBlank { o.str("id") },
            (r?.get("effort_levels") as? JsonArray).orEmpty().mapNotNull { e -> (e as? JsonObject)?.let { it.str("value") to it.str("display").ifBlank { it.str("value") } } },
            r.str("default_effort_level"), r.str("thinking").isNotBlank(),
        )
    }

/** Known providers from `GET providers` plus those (and their models) in the config. */
@Composable
fun rememberChoices(env: SettingsEnv): List<ModelChoice> = rememberChoices(env.session, env.controller.value("providers"))

/** [rememberChoices] for a workspace and its merged `providers` config (the per-session model picker has no settings env). */
@Composable
fun rememberChoices(session: dev.ilgax.crushmobile.domain.workspace.WorkspaceSession, providers: JsonElement?): List<ModelChoice> {
    var known by remember { mutableStateOf<List<ModelChoice>>(emptyList()) }
    LaunchedEffect(Unit) {
        known = runCatching { session.withApi { a, id -> a.getProviders(id) } }.getOrNull().let { arr ->
            (arr as? JsonArray).orEmpty().flatMap { p -> parseModels(p.str("id"), p.str("name"), (p as? JsonObject)?.get("models")) }
        }
    }
    val cfg = (providers as? JsonObject).orEmpty()
    val fromCfg = cfg.flatMap { (id, p) -> parseModels(id, p.str("name").ifBlank { id }, (p as? JsonObject)?.get("models")) }
    return (known + fromCfg).distinctBy { it.provider to it.id }
}

/** Crush's recent models of [type] (`large` or `small`, D59) that are still offered, most recent first. */
@Composable
fun rememberRecentChoices(config: JsonElement?, type: String, choices: List<ModelChoice>): List<ModelChoice> =
    remember(config, type, choices) {
        dev.ilgax.crushmobile.domain.settings.RecentModels.of(config, type).mapNotNull { (p, m) -> choices.firstOrNull { it.provider == p && it.id == m } }
    }

private fun JsonObject?.orEmpty(): JsonObject = this ?: JsonObject(emptyMap())

/** Models & providers (D41-1). */
@Composable
fun ModelsPage(env: SettingsEnv, app: AppViewModel = hiltViewModel()) {
    val choices = rememberChoices(env)
    GroupHeader("Models")
    listOf("large" to "Large model (the main agent)", "small" to "Small model (titles and summaries)").forEach { (type, title) ->
        ModelCard(type, title, choices, env)
    }
    HyperCard(env, app)
    AccountsCard(env, app)
    GroupHeader("Providers")
    ProviderList(env, choices)
    TieredBody(
        listOf(SettingsCatalog.providerCatalog), emptyList(), env, "area/Models",
        more = {
            listOf("large", "small").forEach { t ->
                GroupHeader("${t.replaceFirstChar { it.uppercase() }} model options")
                SettingsCatalog.selectedModels.settings.filter { it.tier == dev.ilgax.crushmobile.domain.settings.Tier.More && it.control != dev.ilgax.crushmobile.domain.settings.Control.ModelPicker && it.control != dev.ilgax.crushmobile.domain.settings.Control.ProviderPicker }
                    .forEach { st -> SettingRow(st, env.actions(st, listOf(t))) }
            }
        },
    )
}

@Composable
private fun ModelCard(type: String, title: String, choices: List<ModelChoice>, env: SettingsEnv) {
    val sel = env.controller.value("models.*", type) as? JsonObject
    val prov = sel.str("provider")
    val model = sel.str("model")
    val cur = choices.firstOrNull { it.provider == prov && it.id == model }
    var picking by remember { mutableStateOf(false) }
    var effortMenu by remember { mutableStateOf(false) }
    fun apply(next: JsonObject) {
        env.scope.launch {
            if (env.controller.perform(Restart.None) { env.session.withApi { a, id -> a.setPreferredModel(id, env.controller.scope.value.wire, type, next) } }) {
                // The TUI refreshes the agent right after picking a model; do the same.
                runCatching { env.session.withApi { a, id -> a.updateAgent(id) } }
            }
        }
    }
    Card(colors = settingsCardColors(), shape = SettingsCardShape, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                if (model.isBlank()) "Not chosen" else (cur?.let { "${it.name} · ${it.providerName}" } ?: "$model · $prov"),
                style = if (model.isBlank()) MaterialTheme.typography.bodyLarge else CodeStyle,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                GradientButton(if (model.isBlank()) "Choose" else "Change", { picking = true })
                if (cur != null && cur.efforts.isNotEmpty()) {
                    val shown = sel.str("reasoning_effort").ifBlank { cur.defaultEffort }
                    OutlinedButton({ effortMenu = true }) { Text("Reasoning: " + (cur.efforts.firstOrNull { it.first == shown }?.second ?: shown.ifBlank { "default" })) }
                    DropdownMenu(effortMenu, { effortMenu = false }) {
                        cur.efforts.forEach { (v, d) -> DropdownMenuItem({ Text(d) }, { effortMenu = false; apply(JsonObject((sel ?: JsonObject(emptyMap())) + ("reasoning_effort" to JsonPrimitive(v)))) }) }
                    }
                }
            }
            if (cur != null && cur.thinking) {
                val on = (sel?.get("think") as? JsonPrimitive)?.booleanOrNull ?: false
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Think", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(on, { v -> apply(JsonObject((sel ?: JsonObject(emptyMap())) + ("think" to JsonPrimitive(v)))) })
                }
            }
        }
    }
    val config by env.session.config.collectAsStateWithLifecycle()
    if (picking) ModelPickerDialog(choices, rememberRecentChoices(config, type, choices), onDismiss = { picking = false }) { m ->
        picking = false
        // Same as the TUI's model dialog: provider, model and that model's default reasoning effort.
        apply(JsonObject(buildMap {
            put("model", JsonPrimitive(m.id)); put("provider", JsonPrimitive(m.provider))
            if (m.defaultEffort.isNotBlank()) put("reasoning_effort", JsonPrimitive(m.defaultEffort))
        }))
    }
}

@Composable
fun ModelPickerDialog(choices: List<ModelChoice>, recent: List<ModelChoice> = emptyList(), onDismiss: () -> Unit, onPick: (ModelChoice) -> Unit) {
    var q by remember { mutableStateOf("") }
    fun match(it: ModelChoice) = q.isBlank() || it.name.contains(q, true) || it.id.contains(q, true) || it.providerName.contains(q, true)
    val shown = choices.filter(::match)
    val shownRecent = recent.filter(::match)
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Choose a model") },
        text = {
            Column {
                OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search") })
                if (choices.isEmpty()) Text("No models", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    if (shownRecent.isNotEmpty()) {
                        item(key = "recent-header") { GroupHeader("Recent") }
                        items(shownRecent, key = { "r:" + it.provider + "/" + it.id }) { m -> ModelRow(m, onPick) }
                        item(key = "all-header") { GroupHeader("All") }
                    }
                    items(shown, key = { it.provider + "/" + it.id }) { m -> ModelRow(m, onPick) }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ModelRow(m: ModelChoice, onPick: (ModelChoice) -> Unit) {
    Column(Modifier.fillMaxWidth().clickable { onPick(m) }.padding(vertical = 8.dp)) {
        Text(m.name, style = MaterialTheme.typography.bodyLarge)
        Text(m.providerName + " · " + m.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun HyperCard(env: SettingsEnv, app: AppViewModel) {
    val signedIn = env.controller.value("providers.*.oauth", "hyper") != null
    Card(colors = settingsCardColors(), shape = SettingsCardShape, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Charm Hyper", style = MaterialTheme.typography.titleSmall)
            Text(if (signedIn) "Signed in." else "Not signed in.", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton(if (signedIn) "Sign in again" else "Sign in", app::startHyperSignIn)
                if (signedIn) OutlinedButton({
                    env.scope.launch {
                        // Sign-in is saved at the global scope (as the TUI does), so sign-out removes it there.
                        env.controller.perform(Restart.Agent) {
                            env.session.withApi { a, id ->
                                a.removeConfigField(id, 0, ConfigPath.of("providers", "hyper", "oauth"))
                                a.removeConfigField(id, 0, ConfigPath.of("providers", "hyper", "api_key"))
                            }
                        }
                    }
                }) { Text("Sign out") }
            }
        }
    }
}

/**
 * Sign in with a ChatGPT, Grok or GitHub Copilot account (D76), as the TUI's provider list does. ChatGPT and Grok also take an
 * API key, so (as `auth_method.go`) a provider that is not signed in first asks which one; the key goes to the provider's page.
 */
@Composable
private fun AccountsCard(env: SettingsEnv, app: AppViewModel) {
    var choosing by remember { mutableStateOf<AccountProvider?>(null) }
    Card(colors = settingsCardColors(), shape = SettingsCardShape, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Accounts", style = MaterialTheme.typography.titleSmall)
            AccountProvider.entries.forEach { p ->
                val signedIn = env.controller.value("providers.*.oauth", p.id) != null
                val hasKey = !signedIn && p.offersApiKey && (env.controller.value("providers.*.api_key", p.id) as? JsonPrimitive)?.contentOrNull.orEmpty().isNotBlank()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.displayName, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (signedIn) "Signed in" else if (hasKey) "API key set" else "Not signed in",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton({ if (signedIn || !p.offersApiKey) app.startProviderSignIn(p) else choosing = p }) {
                        Text(if (signedIn) "Sign in again" else "Sign in")
                    }
                }
            }
        }
    }
    choosing?.let { p ->
        AlertDialog(
            onDismissRequest = { choosing = null }, title = { Text("Authenticate with ${p.displayName}") },
            text = { Text("How would you like to authenticate?") },
            confirmButton = { TextButton({ choosing = null; app.startProviderSignIn(p) }) { Text(p.accountLabel.replaceFirstChar { it.uppercase() }) } },
            dismissButton = { TextButton({ choosing = null; env.navigate("entity/${SettingsCatalog.provider.id}/${p.id}") }) { Text("API key") } },
        )
    }
}

@Composable
private fun ProviderList(env: SettingsEnv, choices: List<ModelChoice>) {
    val configured = (env.controller.value("providers") as? JsonObject).orEmpty()
    val ids = (choices.map { it.provider to it.providerName } + configured.keys.map { it to it }).distinctBy { it.first }
    ids.forEach { (id, name) ->
        val p = configured[id] as? JsonObject
        val hasKey = p.str("api_key").isNotBlank() || p?.get("oauth") != null
        Card(colors = settingsCardColors(), shape = SettingsCardShape, modifier = Modifier.fillMaxWidth().clickable { env.navigate("entity/${SettingsCatalog.provider.id}/$id") }) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(name.ifBlank { id }, style = MaterialTheme.typography.titleSmall)
                    Text(if (hasKey) "Key set" else "No key", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    var adding by remember { mutableStateOf(false) }
    OutlinedButton({ adding = true }) { Text("Add custom provider") }
    if (adding) AddProviderDialog(env) { adding = false }
}

@Composable
private fun AddProviderDialog(env: SettingsEnv, onDone: () -> Unit) {
    var id by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("completions") }
    var typeMenu by remember { mutableStateOf(false) }
    val types = ConfigSchema.field("providers.*.type")!!.enum
    AlertDialog(
        onDismissRequest = onDone, title = { Text("Add custom provider") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(id, { id = it }, singleLine = true, label = { Text("Id") })
                OutlinedButton({ typeMenu = true }) { Text("API type: $type") }
                DropdownMenu(typeMenu, { typeMenu = false }) { types.forEach { t -> DropdownMenuItem({ Text(t) }, { type = t; typeMenu = false }) } }
                OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("Base URL") })
                OutlinedTextField(key, { key = it }, singleLine = true, label = { Text("API key") })
            }
        },
        confirmButton = {
            TextButton({
                env.scope.launch {
                    val body = JsonObject(buildMap {
                        put("type", JsonPrimitive(type)); put("base_url", JsonPrimitive(url.trim()))
                        if (key.isNotBlank()) put("api_key", JsonPrimitive(key.trim()))
                    })
                    if (env.controller.setRaw(ConfigPath.of("providers", id.trim()), body, Restart.Agent)) { onDone(); env.navigate("entity/${SettingsCatalog.provider.id}/${id.trim()}") }
                }
            }, enabled = id.isNotBlank() && url.isNotBlank()) { Text("Add") }
        },
        dismissButton = { TextButton(onDone) { Text("Cancel") } },
    )
}

/** One provider: its API key and sign-in up front; connection details, headers, models and the rest behind Show more. */
@Composable
fun ProviderPage(id: String, env: SettingsEnv, back: () -> Unit) {
    val keyRow = SettingsCatalog.provider.settings.first { it.path == "providers.*.api_key" }
    val current = env.controller.value("providers.*.api_key", id)
    TieredBody(
        listOf(SettingsCatalog.provider, SettingsCatalog.providerAuth, SettingsCatalog.providerUsage), listOf(id), env, "entity/provider/$id",
        // The key goes through config/provider-key, as in the TUI, so Crush also sets the provider up in memory.
        override = { st ->
            if (st.path != keyRow.path) null else RowActions(
                current,
                { v -> env.scope.launch { env.controller.perform(Restart.Agent) { env.session.withApi { a, wid -> a.setProviderApiKey(wid, env.controller.scope.value.wire, id, (v as JsonPrimitive).content) } } } },
                { env.scope.launch { env.controller.remove(st.path, listOf(id), Restart.Agent) } },
            )
        },
        more = {
            GroupHeader("Models of this provider")
            ObjectArrayEditor(
                env, "providers.*.models", listOf(id), SettingsCatalog.providerModels.settings,
                title = { ((it["name"] as? JsonPrimitive)?.contentOrNull).orEmpty().ifBlank { (it["id"] as? JsonPrimitive)?.contentOrNull.orEmpty() } },
                addLabel = "Add model", newElement = { JsonObject(mapOf("id" to JsonPrimitive("new-model"), "name" to JsonPrimitive("New model"))) },
            )
            RemoveEntityButton(env, "providers", id, "provider", back)
        },
    )
}
