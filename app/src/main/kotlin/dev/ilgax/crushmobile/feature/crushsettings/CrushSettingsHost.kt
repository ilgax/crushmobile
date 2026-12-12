package dev.ilgax.crushmobile.feature.crushsettings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.ilgax.crushmobile.domain.settings.ConfigScope
import dev.ilgax.crushmobile.domain.settings.Restart
import dev.ilgax.crushmobile.domain.settings.Setting
import dev.ilgax.crushmobile.domain.settings.SettingsArea
import dev.ilgax.crushmobile.domain.settings.SettingsCatalog
import dev.ilgax.crushmobile.domain.settings.SettingsController
import dev.ilgax.crushmobile.domain.settings.SettingsScreenSpec
import dev.ilgax.crushmobile.domain.settings.Tier
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import dev.ilgax.crushmobile.ui.components.Banner
import dev.ilgax.crushmobile.ui.components.BannerKind
import dev.ilgax.crushmobile.ui.components.GradientButton
import dev.ilgax.crushmobile.ui.components.GroupDivider
import dev.ilgax.crushmobile.ui.components.GroupHeader
import dev.ilgax.crushmobile.ui.components.SettingsGroup
import dev.ilgax.crushmobile.ui.components.SettingsRow
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CardDefaults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject

/** Which "Show more" sections are open (D42); lives as long as the app does, so it survives leaving and returning. */
@HiltViewModel
class CrushSettingsViewModel @Inject constructor() : ViewModel() {
    private val _expanded = MutableStateFlow<Set<String>>(emptySet())
    val expanded: StateFlow<Set<String>> = _expanded.asStateFlow()
    fun toggle(key: String) { _expanded.value = _expanded.value.let { if (key in it) it - key else it + key } }
    fun open(key: String) { _expanded.value = _expanded.value + key }
}

/** What every settings composable shares. A new instance is made when the config changes, so rows re-read their values. */
class SettingsEnv(
    val session: WorkspaceSession,
    val scope: CoroutineScope,
    private val expandedKeys: Set<String>,
    private val toggleKey: (String) -> Unit,
    val config: JsonElement?,
    val scopeFiles: Map<ConfigScope, JsonObject>,
    val navigate: (String) -> Unit,
) {
    val controller: SettingsController get() = session.settings
    fun isExpanded(key: String) = key in expandedKeys
    fun toggle(key: String) = toggleKey(key)

    fun actions(st: Setting, keys: List<String> = emptyList()) = RowActions(
        controller.value(st.path, *keys.toTypedArray()),
        { v -> scope.launch { controller.set(st.path, keys, v, st.restart) } },
        { scope.launch { controller.remove(st.path, keys, st.restart) } },
        own = controller.ownValue(st.path, *keys.toTypedArray()),
        origin = controller.origin(st.path, *keys.toTypedArray()),
    )
}

private val routeSaver = listSaver<SnapshotStateList<String>, String>(save = { it.toList() }, restore = { it.toMutableStateList() })

/** Settings > Crush (D39-D41): configuration of the open workspace's Crush, in four areas. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CrushSettingsHost(session: WorkspaceSession, cfgScope: ConfigScope, title: String, onBack: () -> Unit, vm: CrushSettingsViewModel = hiltViewModel()) {
    val route = rememberSaveable(saver = routeSaver) { mutableListOf("home").toMutableStateList() }
    val scope = rememberCoroutineScope()
    val expanded by vm.expanded.collectAsStateWithLifecycle()
    val config by session.settings.config.collectAsStateWithLifecycle()
    remember(session, cfgScope) { session.settings.setScope(cfgScope) } // the entry point decides the scope (D48)
    val scopeFiles by session.settings.scopeConfigs.collectAsStateWithLifecycle() // re-read by the rows: where each value comes from
    LaunchedEffect(Unit) { session.settings.reloadScopes() }
    val error by session.settings.error.collectAsStateWithLifecycle()
    val pending by session.settings.pendingRestarts.collectAsStateWithLifecycle()
    fun back() { if (route.size > 1) route.removeAt(route.lastIndex) else onBack() }
    BackHandler(onBack = ::back)
    val env = SettingsEnv(session, scope, expanded, vm::toggle, config, scopeFiles) { route += it }
    val app: dev.ilgax.crushmobile.feature.shell.AppViewModel = hiltViewModel()
    val signIn by app.hyperSignIn.collectAsStateWithLifecycle()
    val restarting by app.crushRestart.collectAsStateWithLifecycle()
    restarting?.let { r ->
        when (r) {
            is dev.ilgax.crushmobile.feature.shell.AppViewModel.CrushRestart.Running -> AlertDialog(
                onDismissRequest = {}, title = { Text("Restarting\u2026") },
                text = { CircularProgressIndicator() }, confirmButton = {},
            )
            is dev.ilgax.crushmobile.feature.shell.AppViewModel.CrushRestart.Failed -> AlertDialog(
                onDismissRequest = app::dismissCrushRestart, title = { Text("Restart failed") }, text = { Text(r.message) },
                confirmButton = { TextButton(app::dismissCrushRestart) { Text("OK") } },
            )
        }
    }
    signIn?.let { dev.ilgax.crushmobile.feature.chat.HyperSignInSheet(it, onClose = app::closeHyperSignIn) }
    val accountSignIn by app.providerSignIn.collectAsStateWithLifecycle()
    accountSignIn?.let { dev.ilgax.crushmobile.feature.chat.ProviderSignInSheet(it, onClose = app::closeProviderSignIn) }
    val current = route.last()
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(if (current == "home") title else routeTitle(current), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (current != "search") IconButton({ route += "search" }) { Icon(Icons.Filled.Search, "Search settings") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            error?.let { Banner(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), kind = BannerKind.Error, onDismiss = session.settings::clearError) }
            RestartBar(pending, env, app)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    current == "home" -> Home(env)
                    current == "search" -> SearchPage(env, vm::open)
                    current.startsWith("area/") -> AreaPage(SettingsArea.valueOf(current.removePrefix("area/")), env)
                    current.startsWith("entity/") -> EntityPage(current, env, ::back)
                }
            }
        }
    }
}

private fun routeTitle(r: String): String = when {
    r == "home" -> "Crush settings"
    r == "search" -> "Search settings"
    r.startsWith("area/") -> SettingsArea.valueOf(r.removePrefix("area/")).title
    r.startsWith("entity/") -> r.split('/', limit = 3).let { "${SettingsCatalog.screen(it[1]).title}: ${it.getOrElse(2) { "" }}".trimEnd(' ', ':') }
    else -> "Crush settings"
}

@Composable
private fun RestartBar(pending: Set<Restart>, env: SettingsEnv, app: dev.ilgax.crushmobile.feature.shell.AppViewModel) {
    var confirm by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, title = { Text("Restart Crush?") },
        confirmButton = { TextButton({ haptics.confirm(); confirm = false; env.controller.consumeRestarts(Restart.Crush); app.restartCrush() }) { Text("Restart Crush", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
    )
    if (pending.isEmpty()) return
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), shape = SettingsCardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pending.forEach { r ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(r.note.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    when (r) {
                        Restart.Agent -> GradientButton("Restart agent", { env.scope.launch { runCatching { env.session.withApi { a, id -> a.updateAgent(id) } }.onSuccess { env.controller.consumeRestarts(r) } } })
                        Restart.Lsp -> GradientButton("Restart", { env.scope.launch { runCatching { env.session.withApi { a, id -> a.stopLsps(id) } }.onSuccess { env.controller.consumeRestarts(r) } } })
                        Restart.Crush -> Row {
                            TextButton({ env.controller.consumeRestarts(r) }) { Text("Dismiss") }
                            GradientButton("Restart Crush", { confirm = true })
                        }
                        else -> TextButton({ env.controller.consumeRestarts(r) }) { Text("Dismiss") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Home(env: SettingsEnv) {
    SettingsGroup(null) {
        SettingsArea.entries.forEachIndexed { i, a ->
            if (i > 0) GroupDivider(16.dp)
            SettingsRow(
                a.title, onClick = { env.navigate("area/${a.name}") },
                trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.outline) },
            )
        }
    }
}

@Composable
private fun AreaPage(area: SettingsArea, env: SettingsEnv) {
    when (area) {
        SettingsArea.Permissions -> PermissionsPage(env)
        SettingsArea.Models -> ModelsPage(env)
        SettingsArea.McpSkills -> McpSkillsPage(env)
        SettingsArea.Options -> OptionsPage(env)
    }
}

@Composable
private fun EntityPage(route: String, env: SettingsEnv, back: () -> Unit) {
    val (_, id, name) = route.split('/', limit = 3).let { Triple(it[0], it[1], it.getOrElse(2) { "" }) }
    when (id) {
        SettingsCatalog.provider.id -> ProviderPage(name, env, back)
        SettingsCatalog.mcpServer.id -> McpServerPage(name, env, back)
        else -> OptionsEntityPage(id, name, env, back)
    }
}

@Composable
private fun SearchPage(env: SettingsEnv, reveal: (String) -> Unit) {
    var q by remember { mutableStateOf("") }
    OutlinedTextField(
        q, { q = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search every setting") },
        leadingIcon = { Icon(Icons.Filled.Search, null) }, shape = RoundedCornerShape(28.dp),
    )
    val hits = SettingsCatalog.search(q)
    if (q.isNotBlank() && hits.isEmpty()) Text("None", style = MaterialTheme.typography.bodyMedium)
    hits.forEach { (spec, st) ->
        if (spec.entity == null) {
            GroupHeader(spec.title)
            SettingRow(st, env.actions(st))
        } else {
            Card(Modifier.fillMaxWidth().clickable { reveal(spec.id); env.navigate("area/${spec.area.name}") }) {
                Column(Modifier.padding(12.dp)) {
                    Text(st.label, style = MaterialTheme.typography.titleSmall)
                    Text("${spec.title} (per ${spec.entity}), open ${spec.area.title}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * The rows of [specs] with the important ones first (D42): the rest sits behind a "Show more"
 * button that expands in place; [expandKey] names the state, [forceOpen] opens it for search.
 */
@Composable
fun TieredBody(
    specs: List<SettingsScreenSpec>, keys: List<String>, env: SettingsEnv, expandKey: String,
    more: (@Composable () -> Unit)? = null, primaryExtra: (@Composable () -> Unit)? = null,
    override: (Setting) -> RowActions? = { null },
) {
    val open = env.isExpanded(expandKey) || specs.any { env.isExpanded(it.id) }
    val primary = specs.flatMap { sc -> sc.settings.filter { it.tier == Tier.Primary } }
    if (primary.isNotEmpty()) SettingsGroup(null) {
        primary.forEachIndexed { i, st ->
            if (i > 0) GroupDivider(16.dp)
            SettingRow(st, override(st) ?: env.actions(st, keys), card = false)
        }
    }
    primaryExtra?.invoke()
    val rest = specs.map { sc -> sc to sc.groups.map { g -> g to g.settings.filter { it.tier == Tier.More } }.filter { it.second.isNotEmpty() } }.filter { it.second.isNotEmpty() }
    if (rest.isNotEmpty() || more != null) {
        val haptics = rememberHaptics()
        TextButton({ haptics.tap(); env.toggle(expandKey) }) { Text(if (open) "Show less" else "Show more") }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rest.forEach { (sc, groups) ->
                    groups.forEach { (g, items) ->
                        SettingsGroup(if (specs.size > 1) "${sc.title}: ${g.title}" else g.title) {
                            items.forEachIndexed { i, st ->
                                if (i > 0) GroupDivider(16.dp)
                                SettingRow(st, override(st) ?: env.actions(st, keys), card = false)
                            }
                        }
                    }
                }
                more?.invoke()
            }
        }
    }
}
