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
import dev.ilgax.crushmobile.feature.shell.AppViewModel
import dev.ilgax.crushmobile.feature.shell.ConfirmDeleteSessionDialog
import dev.ilgax.crushmobile.ui.components.SectionLabel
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
    val server = vm.selectedProfile.collectAsStateWithLifecycle().value?.name.orEmpty()
    val scope = rememberCoroutineScope()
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
        ws.withApi { a, id -> a.setSessionModel(id, sessionId, m) }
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
            message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }

            SectionLabel("Name")
            OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("New session") })
            if (title != session?.title.orEmpty()) {
                Button({ run("Renamed.") { ws.withApi { a, id -> a.renameSession(id, sessionId, title.trim()) } } }, enabled = title.isNotBlank()) { Text("Rename") }
            }

            SectionLabel("Model for this session")
            Text(
                if (curModel.isBlank()) "The workspace default" else (cur?.let { "${it.name} · ${it.providerName}" } ?: "$curModel · $curProvider"),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text("Applies from the next turn; the workspace default is untouched.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button({ picking = true }) { Text("Change model") }
                if (cur != null && cur.efforts.isNotEmpty()) {
                    val shown = modelCfg.text("reasoning_effort").ifBlank { cur.defaultEffort }
                    OutlinedButton({ effortMenu = true }) { Text("Reasoning: " + (cur.efforts.firstOrNull { it.first == shown }?.second ?: shown.ifBlank { "default" })) }
                    DropdownMenu(effortMenu, { effortMenu = false }) {
                        cur.efforts.forEach { (v, d) ->
                            DropdownMenuItem({ Text(d) }, { effortMenu = false; pin(SelectedModel(model = cur.id, provider = cur.provider, reasoningEffort = v)) })
                        }
                    }
                }
            }

            SectionLabel("Context")
            OutlinedButton(
                { run("Summarized.") { ws.withApi { a, id -> a.summarizeSession(id, sessionId) } } },
                Modifier.fillMaxWidth(), enabled = session?.isBusy != true,
            ) { Text("Summarize this session") }
            Text("Compacts the conversation so far into a summary to free context.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            SectionLabel("Note for the next prompt")
            OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), minLines = 2, placeholder = { Text("Something Crush should know") })
            OutlinedButton(
                { run("Note added.") { ws.withApi { a, id -> a.addSessionNote(id, sessionId, note.trim()) }; note = "" } },
                enabled = note.isNotBlank(),
            ) { Text("Add note") }
            Text("Read with the next prompt. It starts no run and is not a chat message.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            SectionLabel("Permissions")
            OutlinedButton({ confirmApprove = true }, Modifier.fillMaxWidth()) { Text("Auto-approve permissions for this session") }
            Text("Crush stops asking before tools run in this session.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            SectionLabel("Delete")
            OutlinedButton(
                { confirmDelete = true }, Modifier.fillMaxWidth(),
                colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Delete session") }
        }
    }

    if (picking) ModelPickerDialog(choices, onDismiss = { picking = false }) { m ->
        picking = false
        pin(SelectedModel(model = m.id, provider = m.provider, reasoningEffort = m.defaultEffort.ifBlank { null }))
    }
    if (confirmApprove) AlertDialog(
        onDismissRequest = { confirmApprove = false }, title = { Text("Auto-approve this session?") },
        text = { Text("Tools in this session run without asking you first. The app has no way to turn it off again for this session.") },
        confirmButton = { TextButton({ confirmApprove = false; run("Auto-approve is on for this session.") { ws.withApi { a, id -> a.autoApproveSession(id, sessionId) } } }) { Text("Auto-approve") } },
        dismissButton = { TextButton({ confirmApprove = false }) { Text("Cancel") } },
    )
    if (confirmDelete) ConfirmDeleteSessionDialog(title, server, onConfirm = { confirmDelete = false; vm.deleteSession(sessionId); onBack() }, onDismiss = { confirmDelete = false })
}
