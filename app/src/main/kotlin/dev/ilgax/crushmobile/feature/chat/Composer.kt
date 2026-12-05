package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.api.model.Todo
import dev.ilgax.crushmobile.domain.chat.ChatState

/**
 * The message box (D52): Send stays available while a run is active (the prompt queues, as in the TUI) and Stop
 * sits beside it. Pills above show the queue and the to-do progress; the history button opens earlier prompts.
 */
@Composable
internal fun Composer(
    state: ChatState, enabled: Boolean, model: String?, cost: Double?,
    onSend: (String) -> Unit, onStop: () -> Unit, onClearQueue: () -> Unit,
    loadHistory: suspend (allSessions: Boolean) -> List<String>,
) {
    var text by rememberSaveable { mutableStateOf("") }
    var sheet by rememberSaveable { mutableStateOf<ComposerSheet?>(null) }
    val todoLabel = todoPillLabel(state.todos)
    val queued = state.queue.shown
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (queued > 0 || todoLabel != null) {
            Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (queued > 0) AssistChip({ sheet = ComposerSheet.Queue }, { Text("$queued queued") })
                if (todoLabel != null) AssistChip({ sheet = ComposerSheet.Todos }, { Text(todoLabel) })
            }
        }
        if (state.canceling) {
            Text(
                "Tap Stop again to cancel the run", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 6.dp, bottom = 4.dp),
            )
        } else if (model != null) {
            Text(
                model + (cost?.let { " · $" + "%.2f".format(it) } ?: ""),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(start = 6.dp, bottom = 4.dp),
            )
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                text, { text = it }, Modifier.weight(1f), enabled = enabled,
                placeholder = { Text(if (state.busy) "Queue another message" else "Message Crush") },
                leadingIcon = {
                    IconButton({ sheet = ComposerSheet.History }, Modifier.size(48.dp)) { Icon(ChatIcons.History, "Prompt history") }
                },
                shape = RoundedCornerShape(24.dp), maxLines = 6,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            if (state.busy) {
                FilledIconButton(
                    onStop, Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (state.canceling) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.errorContainer,
                        contentColor = if (state.canceling) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) { Icon(Icons.Filled.Close, if (state.queue.serverQueued) "Stop: clear the queue" else "Stop") }
            }
            FilledIconButton(
                { val t = text.trim(); if (t.isNotEmpty()) { onSend(t); text = "" } },
                Modifier.size(52.dp), enabled = enabled && text.isNotBlank(),
            ) { Icon(Icons.AutoMirrored.Filled.Send, if (state.busy) "Queue message" else "Send") }
        }
    }
    when (sheet) {
        ComposerSheet.Queue -> QueueSheet(state.queue.items, onClear = { onClearQueue(); sheet = null }, onDismiss = { sheet = null })
        ComposerSheet.Todos -> TodosSheet(state.todos, onDismiss = { sheet = null })
        ComposerSheet.History -> HistorySheet(loadHistory, onPick = { text = it; sheet = null }, onDismiss = { sheet = null })
        null -> {}
    }
}

internal enum class ComposerSheet { Queue, Todos, History }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheet(items: List<String>, onClear: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Queued messages", style = MaterialTheme.typography.titleLarge)
            Text("They run one after another when the current turn ends.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                itemsIndexed(items) { i, p ->
                    Text("${i + 1}. $p", Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    HorizontalDivider()
                }
            }
            OutlinedButton(onClear, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(8.dp), enabled = items.isNotEmpty()) { Text("Clear queue") }
        }
    }
}

/** Earlier prompts of this session or of all sessions, newest first (the TUI's history); picking one fills the message box. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistorySheet(load: suspend (Boolean) -> List<String>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    var items by remember { mutableStateOf<List<String>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(all) {
        items = null; failed = false
        try { items = load(all) } catch (e: java.io.IOException) { failed = true }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            PrimaryTabRow(if (all) 1 else 0) {
                Tab(!all, { all = false }, text = { Text("This session") })
                Tab(all, { all = true }, text = { Text("All sessions") })
            }
            val list = items
            when {
                failed -> Text("Could not load the history.", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.error)
                list == null -> Text("Loading…", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                list.isEmpty() -> Text("No earlier prompts.", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    itemsIndexed(list) { _, p ->
                        Text(
                            p, Modifier.fillMaxWidth().clickable { onPick(p) }.heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}
