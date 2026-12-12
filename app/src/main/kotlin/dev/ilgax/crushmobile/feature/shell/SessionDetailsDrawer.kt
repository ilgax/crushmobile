package dev.ilgax.crushmobile.feature.shell

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.api.model.MCPClientInfo
import dev.ilgax.crushmobile.domain.chat.ChangedFile
import dev.ilgax.crushmobile.domain.chat.ChatItems
import dev.ilgax.crushmobile.domain.chat.ChatState
import dev.ilgax.crushmobile.domain.chat.SessionFiles
import dev.ilgax.crushmobile.domain.session.ContextUsage
import dev.ilgax.crushmobile.domain.session.SessionFormat
import dev.ilgax.crushmobile.domain.session.SessionSummary
import dev.ilgax.crushmobile.domain.usage.UsageDisplay
import dev.ilgax.crushmobile.domain.usage.UsageFormat
import dev.ilgax.crushmobile.domain.workspace.LspState
import dev.ilgax.crushmobile.domain.workspace.LspStatus
import dev.ilgax.crushmobile.domain.workspace.RepoToggles
import dev.ilgax.crushmobile.domain.workspace.ToggleScope
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import dev.ilgax.crushmobile.feature.chat.SummarizeDialog
import dev.ilgax.crushmobile.ui.components.GroupHeader
import dev.ilgax.crushmobile.ui.components.StatusDot
import dev.ilgax.crushmobile.ui.components.pulse
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import dev.ilgax.crushmobile.ui.theme.MonoLabel
import dev.ilgax.crushmobile.ui.theme.crush
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException

/** The context percentage of the session (D50): its tokens over the window of its model; null while either is unknown. */
@Composable
internal fun rememberContextPercent(ws: WorkspaceSession, sessionId: String, state: ChatState?): Pair<Int?, Boolean> {
    val sessions by ws.sessions.collectAsStateWithLifecycle()
    val s = sessions.firstOrNull { it.id == sessionId }
    val window = state?.model?.contextWindow?.takeIf { it > 0 }
    return Pair(s?.let { ContextUsage.percent(it.promptTokens, it.completionTokens, window) }, s?.estimatedUsage == true)
}

/**
 * The right-hand details drawer (D73): the app's version of the TUI sidebar (`internal/ui/model/sidebar.go`). Session
 * title, folder and branch, model with reasoning, context and cost, sub-agents and jobs, changed files, LSP, MCP and
 * skills, in the TUI's order; below them the session's actions.
 */
@Composable
internal fun SessionDetailsDrawer(
    ws: WorkspaceSession, sessionId: String, title: String, folder: String, state: ChatState?, open: Boolean,
    onSettings: () -> Unit, onFiles: () -> Unit, onRefreshModel: () -> Unit, close: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
    var summarize by remember(sessionId) { mutableStateOf(false) }
    var undo by remember(sessionId) { mutableStateOf(false) }
    val sessions by ws.sessions.collectAsStateWithLifecycle()
    val session = sessions.firstOrNull { it.id == sessionId }
    val details by ws.details.collectAsStateWithLifecycle()
    val config by ws.config.collectAsStateWithLifecycle()
    val overrides by ws.overrides.collectAsStateWithLifecycle()
    val mcpRows = remember(config, details.mcps, overrides) { RepoToggles.mcpRows(config, details.mcps, overrides) }
    val skillRows = remember(config, details.skills, overrides) { RepoToggles.skillRows(config, details.skills, overrides) }
    // The switches are this project's overrides (the TUI's Local scope, D75); a refusal shows as a toast.
    fun guarded(block: suspend () -> Unit) = scope.launch { try { block() } catch (e: IOException) { toast(e.message ?: "Crush rejected the change") } }
    // As the TUI's TTL backstop: whatever events were missed are read again when the drawer is shown.
    LaunchedEffect(open) { if (open) { ws.refreshStatus(); onRefreshModel() } }

    if (summarize) SummarizeDialog(ws, sessionId, onDone = { it?.let(::toast) }, onDismiss = { summarize = false })
    if (undo) AlertDialog(
        onDismissRequest = { undo = false },
        title = { Text("Undo the last summary?") },
        text = { Text("The messages it replaced are sent to the model again.") },
        shape = MaterialTheme.shapes.extraLarge,
        confirmButton = {
            TextButton({
                undo = false
                scope.launch { toast(try { ws.undoSummary(sessionId); "Summary undone." } catch (e: IOException) { SessionSummary.errorText(e) }) }
            }) { Text("Undo") }
        },
        dismissButton = { TextButton({ undo = false }) { Text("Cancel") } },
    )

    val busy = state?.busy == true
    val files = remember(state?.files) { SessionFiles.changed(state?.files.orEmpty()) }
    val dispatches = remember(state?.messages) { ChatItems.dispatches(state?.messages.orEmpty()) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text(
                title, Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp), style = MaterialTheme.typography.titleLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(folder, Modifier.weight(1f, fill = false), style = CodeStyle, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (details.gitBranch.isNotEmpty()) Text(details.gitBranch, style = CodeStyle, color = MaterialTheme.crush.success, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            // Model, provider, reasoning, then the context share with tokens and cost.
            val model = state?.model
            if (model != null) {
                val providerName = model.provider?.let { id -> providerName(config, id) }
                Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(model.name, style = MaterialTheme.typography.titleMedium)
                    if (providerName != null) Text("via $providerName", style = MaterialTheme.typography.bodySmall, color = muted)
                    model.reasoning?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
                    if (session != null) {
                        val tokens = session.promptTokens + session.completionTokens
                        val percent = ContextUsage.percent(session.promptTokens, session.completionTokens, model.contextWindow)
                        val shown = percent?.let { ContextUsage.label(it, session.estimatedUsage == true) + " " }.orEmpty()
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "$shown(${SessionFormat.tokens(tokens)}) ${SessionFormat.cost(session.cost)}", style = CodeStyle,
                                color = if ((percent ?: 0) > 80) MaterialTheme.crush.warning else muted,
                            )
                        }
                    }
                    // As the sidebar's ModelInfo: the Hyper balance, then one line per limit the model draws from (D74).
                    val usageState by ws.usage.collectAsStateWithLifecycle()
                    val usage = remember(usageState, config) { UsageDisplay.of(usageState, config) }
                    usage.credits?.let { Text("\u25c6 ${UsageFormat.credits(it)} Hypercredits", Modifier.padding(top = 6.dp), style = CodeStyle, color = muted) }
                    usage.meters.forEach { Text("\u25c6 " + it.summary(System.currentTimeMillis()), Modifier.padding(top = 2.dp), style = CodeStyle, color = muted) }
                }
            }

            if (dispatches.isNotEmpty()) {
                GroupHeader("Subagents")
                dispatches.forEach { d ->
                    StatusRow(
                        if (d.running) MaterialTheme.crush.busy else muted, d.label, if (d.running) "working" else "done", pulsing = d.running,
                    )
                }
            }
            val jobs = state?.runningJobs ?: 0
            if (jobs > 0) Text(
                "$jobs ${if (jobs == 1) "job" else "jobs"} running in background", Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall, color = muted,
            )

            GroupHeader("Modified files")
            if (files.isEmpty()) None() else FilesList(files, ws.path, onFiles)

            GroupHeader("LSPs")
            if (details.lsps.isEmpty()) None() else details.lsps.forEach { LspRow(it) }

            GroupHeader("MCPs")
            if (mcpRows.isEmpty()) None() else mcpRows.forEach { r ->
                McpRow(r.info.copy(state = r.status(ToggleScope.Local))) {
                    Switch(r.on(ToggleScope.Local), { on -> guarded { ws.setMcpDisabled(r.name, !on, ToggleScope.Local) } })
                }
            }

            GroupHeader("Skills")
            if (skillRows.isEmpty()) None() else skillRows.forEach { r ->
                val off = r.localDisabled
                StatusRow(
                    if (r.failed) MaterialTheme.colorScheme.error else if (off) MaterialTheme.colorScheme.outline else MaterialTheme.crush.success,
                    r.name, if (r.failed) "error" else if (off) "disabled" else "",
                    trailing = { Switch(r.on(ToggleScope.Local), { on -> guarded { ws.setSkillDisabled(r.name, !on, ToggleScope.Local) } }) },
                )
            }

            HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
            ActionRow("Session settings") { close(); onSettings() }
            ActionRow("Summarize…") { if (busy) toast(SessionSummary.BUSY) else { close(); summarize = true } }
            // The server undoes the checkpoint the session points at (`summary_message_id`), so that is when the item applies.
            if (SessionSummary.canUndo(session)) ActionRow("Undo summarize") { if (busy) toast(SessionSummary.BUSY) else { close(); undo = true } }
        }
    }
}

private fun providerName(config: kotlinx.serialization.json.JsonElement?, id: String): String =
    (((config as? JsonObject)?.get("providers") as? JsonObject)?.get(id) as? JsonObject)?.get("name")
        .let { (it as? JsonPrimitive)?.contentOrNull }?.takeIf { it.isNotBlank() } ?: id

@Composable
private fun None() = Text("None", Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun ActionRow(text: String, onClick: () -> Unit) {
    Text(
        text, Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 12.dp),
        style = MaterialTheme.typography.bodyLarge,
    )
}

/** A dot, a name and a short note (the sidebar's `common.Status`). */
@Composable
private fun StatusRow(dot: Color, name: String, note: String, pulsing: Boolean = false, trailing: (@Composable () -> Unit)? = null, extra: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(dot, 8.dp, Modifier.pulse(pulsing))
        Spacer(Modifier.width(10.dp))
        Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (note.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(note, Modifier.weight(1f, fill = false), style = MonoLabel.copy(letterSpacing = 0.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        extra()
        if (trailing != null) { Spacer(Modifier.weight(1f)); trailing() }
    }
}

@Composable
private fun FilesList(files: List<ChangedFile>, root: String, onOpen: () -> Unit) {
    Column(Modifier.clickable(onClick = onOpen)) {
        files.take(FILES_SHOWN).forEach { f ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(SessionFiles.pretty(f.path, root), Modifier.weight(1f), style = CodeStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                Text("+${f.additions}", style = CodeStyle, color = MaterialTheme.crush.diffAddFg)
                Spacer(Modifier.width(6.dp))
                Text("-${f.removals}", style = CodeStyle, color = MaterialTheme.crush.diffDelFg)
            }
        }
        if (files.size > FILES_SHOWN) Text(
            "…and ${files.size - FILES_SHOWN} more", Modifier.padding(horizontal = 20.dp, vertical = 3.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private const val FILES_SHOWN = 8

/** One language server: its state, and once ready its diagnostics by severity (`lsp.go` lspList). */
@Composable
private fun LspRow(l: LspStatus) {
    val c = MaterialTheme.crush
    val (dot, note) = when (l.state) {
        LspState.Ready -> c.success to ""
        LspState.Starting -> c.busy to "starting..."
        LspState.Error -> MaterialTheme.colorScheme.error to (l.error?.let { "error: $it" } ?: "error")
        LspState.Disabled -> MaterialTheme.colorScheme.outline to "disabled"
        LspState.Stopped -> MaterialTheme.colorScheme.outline to "stopped"
        LspState.Unstarted -> MaterialTheme.colorScheme.outline to "unstarted"
        LspState.Unknown -> return
    }
    StatusRow(dot, l.name, note, pulsing = l.state == LspState.Starting) {
        val n = l.counts
        if (l.state == LspState.Ready && n != null) {
            Spacer(Modifier.width(8.dp))
            if (n.error > 0) Text("E${n.error} ", style = CodeStyle, color = MaterialTheme.colorScheme.error)
            if (n.warning > 0) Text("W${n.warning} ", style = CodeStyle, color = c.warning)
            if (n.hint > 0) Text("H${n.hint} ", style = CodeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (n.information > 0) Text("I${n.information}", style = CodeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One MCP server: its state and, when connected, its tool, prompt and resource counts (`mcp.go`). */
@Composable
private fun McpRow(m: MCPClientInfo, trailing: (@Composable () -> Unit)? = null) {
    val c = MaterialTheme.crush
    val dot = when (m.state) {
        "connected" -> c.success
        "starting" -> c.busy
        "error" -> MaterialTheme.colorScheme.error
        "needs auth" -> c.warning
        else -> MaterialTheme.colorScheme.outline
    }
    val note = when (m.state) {
        "connected" -> listOfNotNull(
            m.toolCount?.takeIf { it > 0 }?.let { "$it tools" }, m.promptCount?.takeIf { it > 0 }?.let { "$it prompts" },
            m.resourceCount?.takeIf { it > 0 }?.let { "$it resources" },
        ).joinToString(" · ")
        "starting" -> "starting..."
        "error" -> m.error?.takeIf { it.isNotBlank() }?.let { "error: $it" } ?: "error"
        else -> m.state
    }
    StatusRow(dot, m.name, note, pulsing = m.state == "starting", trailing = trailing)
}
