package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.ui.components.pulse
import dev.ilgax.crushmobile.ui.theme.MonoLabel
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.domain.chat.ChangedFile
import dev.ilgax.crushmobile.domain.chat.ChatItem
import dev.ilgax.crushmobile.domain.chat.ChatItems
import dev.ilgax.crushmobile.domain.chat.ChatState
import dev.ilgax.crushmobile.domain.chat.SessionFiles
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import dev.ilgax.crushmobile.ui.theme.crush

/** A read-only pill for a count that has nothing to open (the TUI header's "N jobs"). */
@Composable
internal fun InfoPill(text: String, busy: Boolean = false) {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.heightIn(min = 32.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (busy) { Box(Modifier.size(8.dp).pulse(true).background(MaterialTheme.crush.busy, CircleShape)); Spacer(Modifier.width(8.dp)) }
            Text(text, style = MonoLabel.copy(letterSpacing = 0.2.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Every dispatched sub-agent of the session; a tap opens its transcript. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AgentsSheet(dispatches: List<ChatItems.Dispatch>, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Sub-agents", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(dispatches, key = { it.callId }) { d ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(d.childSessionId); onDismiss() }.heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (d.running) Box(Modifier.size(16.dp).padding(4.dp).pulse(true).background(MaterialTheme.crush.busy, CircleShape))
                        else Icon(Icons.Filled.Check, "Reported", Modifier.size(16.dp), tint = MaterialTheme.crush.success)
                        Spacer(Modifier.width(12.dp))
                        Text(d.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (d.running) "working" else "done", style = MonoLabel, color = MaterialTheme.colorScheme.outline)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

/** A sub-agent's own transcript as a page with a back button (D53); its nested tools stay live. */
@Composable
internal fun SubAgentPage(childId: String, state: ChatState, onBack: () -> Unit, content: @Composable (List<ChatItem>) -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    val msgs = state.nested[childId].orEmpty()
    val items = remember(msgs, state.toolOutput, state.nested) { ChatItems.build(msgs, state.toolOutput, nested = state.nested) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text("Sub-agent", style = MaterialTheme.typography.titleMedium)
            }
            if (items.isEmpty()) {
                Text("None", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else content(items)
        }
    }
}

/** The files the session changed with +/- per file; a tap shows the file's diff (D53). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChangedFilesSheet(files: List<ChangedFile>, root: String?, onDismiss: () -> Unit) {
    var open by remember { mutableStateOf<ChangedFile?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("${files.size} ${if (files.size == 1) "file" else "files"} changed", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            if (files.isEmpty()) Text("None", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.heightIn(max = 520.dp)) {
                items(files, key = { it.path }) { f ->
                    Row(
                        Modifier.fillMaxWidth().clickable { open = f }.heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(SessionFiles.pretty(f.path, root), Modifier.weight(1f), style = CodeStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.width(8.dp))
                        Text("+${f.additions}", style = CodeStyle, color = MaterialTheme.crush.diffAddFg)
                        Spacer(Modifier.width(6.dp))
                        Text("-${f.removals}", style = CodeStyle, color = MaterialTheme.crush.diffDelFg)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
    open?.let { FullscreenDiff(SessionFiles.pretty(it.path, root), it.diff, onClose = { open = null }, fileName = it.path) }
}
