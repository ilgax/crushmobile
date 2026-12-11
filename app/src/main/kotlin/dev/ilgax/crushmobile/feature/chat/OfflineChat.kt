package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.domain.chat.ChatItems
import dev.ilgax.crushmobile.domain.chat.ChatState
import dev.ilgax.crushmobile.domain.chat.ModeState
import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import dev.ilgax.crushmobile.domain.offline.OutboxItem
import dev.ilgax.crushmobile.domain.offline.SessionDrafts
import dev.ilgax.crushmobile.ui.components.Banner
import dev.ilgax.crushmobile.ui.components.BannerKind
import dev.ilgax.crushmobile.ui.components.EmptyState

/**
 * The saved copy of a session (D58), shown while the live one loads or the server cannot be reached. Read-only: a prompt
 * typed here goes to the outbox and is sent once the workspace is open. [top] is for a status line above the list.
 */
@Composable
fun OfflineChat(
    state: ChatState,
    outbox: List<OutboxItem>,
    drafts: SessionDrafts?,
    workspacePath: String,
    onSend: (String, List<PendingAttachment>) -> Unit,
    onCancelOutbox: (String) -> Unit,
    onRetryOutbox: (String) -> Unit,
    top: @Composable () -> Unit = {},
) {
    val items = remember(state.messages, state.nested) { ChatItems.build(state.messages, emptyMap(), emptyList(), state.nested) }
    var warning by remember { mutableStateOf<String?>(null) }
    val slash = remember {
        SlashHost(
            load = { emptyList() }, run = {},
            skill = { _, _ -> throw java.io.IOException("Offline") },
            mcpText = { _, _ -> throw java.io.IOException("Offline") },
        )
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalWorkspaceRoot provides workspacePath) {
        Column(Modifier.fillMaxSize().imePadding()) {
            top()
            Box(Modifier.weight(1f)) {
                if (items.isEmpty() && outbox.isEmpty()) EmptyState(Icons.Filled.Add, "Ask Crush anything")
                else MessageList(items, streaming = false, outbox = outbox, onCancelOutbox = onCancelOutbox, onRetryOutbox = onRetryOutbox)
            }
            warning?.let { Banner(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), kind = BannerKind.Warning, onDismiss = { warning = null }) }
            androidx.compose.runtime.key(state.sessionId) {
                Composer(
                    state = state, enabled = true, model = null, cost = null, drafts = drafts,
                    onSend = onSend, onStop = {}, onClearQueue = {}, onWarn = { warning = it },
                    loadHistory = { emptyList() }, modes = ModeState(), onMode = {}, defaultMode = dev.ilgax.crushmobile.domain.workspace.ModeAction.Code, onSetDefaultMode = {}, slash = slash,
                )
            }
        }
    }
}
