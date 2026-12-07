package dev.ilgax.crushmobile.feature.session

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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import dev.ilgax.crushmobile.ui.theme.MonoLabel
import dev.ilgax.crushmobile.ui.components.GradientButton
import dev.ilgax.crushmobile.ui.components.GroupDivider
import dev.ilgax.crushmobile.ui.components.SettingsRow
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.api.model.SelectedModel
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import dev.ilgax.crushmobile.feature.crushsettings.ModelPickerDialog
import dev.ilgax.crushmobile.feature.crushsettings.rememberChoices
import dev.ilgax.crushmobile.feature.crushsettings.rememberRecentChoices
import dev.ilgax.crushmobile.feature.shell.AppViewModel
import dev.ilgax.crushmobile.feature.shell.ConfirmDeleteSessionDialog
import dev.ilgax.crushmobile.ui.components.SettingsGroup
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private fun JsonObject?.text(k: String) = ((this?.get(k)) as? JsonPrimitive)?.contentOrNull.orEmpty()

/**
 * Settings of one session (D48): rename, the model it runs on (and reasoning effort), summarize,
 * auto-approve, a note for its next prompt, and delete.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionSettingsScreen(ws: WorkspaceSession, sessionId: String, vm: AppViewModel, onBack: () -> Unit) {
    val sessions by ws.sessions.collectAsStateWithLifecycle()
    val config by ws.config.collectAsStateWithLifecycle()
    val session = sessions.firstOrNull { it.id == sessionId }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    var title by remember(session?.title) { mutableStateOf(session?.title.orEmpty()) }
    var note by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var modelCfg by remember { mutableStateOf<JsonObject?>(null) }
    var picking by remember { mutableStateOf(false) }
    var effortMenu by remember { mutableStateOf(false) }
    var confirmApprove by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val choices = rememberChoices(ws, (config as? JsonObject)?.get("providers"))

    suspend fun loadModel() {
        modelCfg = runCatching { ws.withApi { a, id -> a.getAgentSession(id, sessionId) } }.getOrNull()?.modelCfg as? JsonObject
    }
    LaunchedEffect(sessionId) { loadModel() }
    fun run(ok: String, block: suspend () -> Unit) = scope.launch {
        message = runCatching { block() }.fold({ ok }, { it.message ?: it.javaClass.simpleName })
    }

    val curProvider = modelCfg.text("provider")
    val curModel = modelCfg.text("model")
    val cur = choices.firstOrNull { it.provider == curProvider && it.id == curModel }
    fun pin(m: SelectedModel) = run("Model set for this session.") {
        // As the TUI's model pick: pin the session first, then make it the default (updates Crush's recents).
        ws.withApi { a, id ->
            a.setSessionModel(id, sessionId, m)
            a.setPreferredModel(id, 0, "large", kotlinx.serialization.json.Json.encodeToJsonElement(SelectedModel.serializer(), m))
        }
        loadModel()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Session settings", maxLines = 1) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AnimatedVisibility(message != null) {
                Text(message.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 4.dp))
            }

            SettingsGroup("Name") {
                OutlinedTextField(
                    title, { title = it }, Modifier.fillMaxWidth().padding(12.dp), singleLine = true, placeholder = { Text("New session") },
                )
                AnimatedVisibility(title != session?.title.orEmpty()) {
                    GradientButton(
                        "Rename", { haptics.tap(); run("Renamed.") { ws.withApi { a, id -> a.renameSession(id, sessionId, title.trim()) } } },
                        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp), enabled = title.isNotBlank(),
                    )
                }
            }

            SettingsGroup("Model for this session") {
                SettingsRow(
                    if (curModel.isBlank()) "The workspace default" else (cur?.name ?: curModel),
                    subtitle = if (curModel.isBlank()) null else (cur?.providerName ?: curProvider), icon = Icons.Filled.Settings,
                    monoSubtitle = true, onClick = { picking = true },
                    trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                )
                if (cur != null && cur.efforts.isNotEmpty()) {
                    GroupDivider()
                    val shown = modelCfg.text("reasoning_effort").ifBlank { cur.defaultEffort }
                    Box {
                        SettingsRow(
                            "Reasoning", icon = Icons.Filled.Info, onClick = { effortMenu = true },
                            trailing = { Text(cur.efforts.firstOrNull { it.first == shown }?.second ?: shown.ifBlank { "default" }, style = MonoLabel, color = MaterialTheme.colorScheme.primary) },
                        )
                        DropdownMenu(effortMenu, { effortMenu = false }) {
                            cur.efforts.forEach { (v, d) ->
                                DropdownMenuItem({ Text(d) }, { effortMenu = false; pin(SelectedModel(model = cur.id, provider = cur.provider, reasoningEffort = v)) })
                            }
                        }
                    }
                }
            }

            SettingsGroup("Context") {
                SettingsRow(
                    "Summarize this session", icon = Icons.Filled.Refresh, enabled = session?.isBusy != true,
                    onClick = { haptics.tap(); run("Summarized.") { ws.withApi { a, id -> a.summarizeSession(id, sessionId) } } },
                )
            }

            SettingsGroup("Note for the next prompt") {
                OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth().padding(12.dp), minLines = 2, placeholder = { Text("Something Crush should know") })
                GroupDivider(16.dp)
                SettingsRow(
                    "Add note", icon = Icons.Filled.Add, enabled = note.isNotBlank(),
                    onClick = { haptics.tap(); run("Note added.") { ws.withApi { a, id -> a.addSessionNote(id, sessionId, note.trim()) }; note = "" } },
                )
            }

            SettingsGroup("Permissions") {
                SettingsRow("Auto-approve permissions for this session", icon = Icons.Filled.Lock, onClick = { confirmApprove = true })
            }

            SettingsGroup("Delete") {
                SettingsRow(
                    "Delete session", icon = Icons.Filled.Delete, onClick = { confirmDelete = true },
                    titleColor = MaterialTheme.colorScheme.error, iconTint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    if (picking) ModelPickerDialog(choices, rememberRecentChoices(config, "large", choices), onDismiss = { picking = false }) { m ->
        picking = false
        pin(SelectedModel(model = m.id, provider = m.provider, reasoningEffort = m.defaultEffort.ifBlank { null }))
    }
    if (confirmApprove) AlertDialog(
        onDismissRequest = { confirmApprove = false }, title = { Text("Auto-approve this session?") },
        text = { Text("Can't be turned off.") },
        confirmButton = { TextButton({ confirmApprove = false; run("Auto-approve is on for this session.") { ws.withApi { a, id -> a.autoApproveSession(id, sessionId) } } }) { Text("Auto-approve") } },
        dismissButton = { TextButton({ confirmApprove = false }) { Text("Cancel") } },
    )
    if (confirmDelete) ConfirmDeleteSessionDialog(title, onConfirm = { haptics.confirm(); confirmDelete = false; vm.deleteSession(sessionId); onBack() }, onDismiss = { confirmDelete = false })
}
