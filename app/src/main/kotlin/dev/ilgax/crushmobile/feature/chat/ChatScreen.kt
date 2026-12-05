package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.domain.chat.ChatController
import dev.ilgax.crushmobile.domain.chat.ChatItem
import dev.ilgax.crushmobile.domain.chat.ChatItems
import dev.ilgax.crushmobile.domain.hyper.HyperSignIn
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import dev.ilgax.crushmobile.ui.components.Banner
import dev.ilgax.crushmobile.ui.components.BannerKind
import dev.ilgax.crushmobile.ui.components.EmptyState
import dev.ilgax.crushmobile.ui.components.ErrorState
import dev.ilgax.crushmobile.ui.components.LoadingState
import dev.ilgax.crushmobile.ui.theme.crush

@Composable
fun ChatScreen(
    chat: ChatController,
    workspace: WorkspaceSession,
    changedFiles: Int,
    onOpenFiles: () -> Unit,
    onOpenTerminal: () -> Unit,
    onRetryAgent: () -> Unit,
    hyperSignIn: HyperSignIn?,
    onUsePrism: () -> Unit,
    onCloseSignIn: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val state by chat.state.collectAsStateWithLifecycle()
    val agentError by workspace.agentError.collectAsStateWithLifecycle()
    val touchHint by workspace.touchHint.collectAsStateWithLifecycle()
    val items = remember(state.messages, state.toolOutput, state.permissions, state.nested) {
        ChatItems.build(state.messages, state.toolOutput, state.permissions, state.nested)
    }

    val dispatches = remember(state.messages) { ChatItems.dispatches(state.messages) }
    val running = dispatches.filter { it.running }
    val stack = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    var agentsSheet by remember { mutableStateOf(false) }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalWorkspaceRoot provides workspace.path,
        LocalOpenSubAgent provides { id -> stack.add(id) },
    ) {
    Column(Modifier.fillMaxSize().imePadding()) {
        Box(Modifier.weight(1f)) {
            when {
                state.loadError != null && !state.loaded -> ErrorState(
                    "Could not load the session", state.loadError!!, primaryLabel = "Try again",
                    onPrimary = { scope.launch { chat.load() } },
                )
                !state.loaded -> LoadingState("Loading messages")
                items.isEmpty() -> EmptyState(
                    Icons.Filled.Add, "Ask Crush anything", "Describe what you want done in this folder.",
                )
                else -> MessageList(items, streaming = state.busy)
            }
        }
        state.error?.let {
            Banner(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), kind = BannerKind.Error, onDismiss = chat::clearError)
        }
        touchHint?.let {
            Banner(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), kind = BannerKind.Warning)
        }
        agentError?.let { AgentNotReady(it.message.orEmpty(), onRetryAgent, onOpenTerminal, onUsePrism) }
        Composer(
            state = state, enabled = agentError == null,
            model = state.model?.let { listOfNotNull(it.name, it.provider).joinToString(" · ") },
            cost = state.session?.cost?.takeIf { it > 0 },
            onSend = chat::send, onStop = chat::stopOrClear, onClearQueue = chat::clearQueue, onWarn = chat::reportWarning,
            loadHistory = chat::history,
            pills = {
                if (changedFiles > 0 || running.isNotEmpty() || state.runningJobs > 0) {
                    Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (changedFiles > 0) androidx.compose.material3.AssistChip({ onOpenFiles() }, { Text("$changedFiles ${if (changedFiles == 1) "file" else "files"} changed") })
                        if (running.isNotEmpty()) androidx.compose.material3.AssistChip({ agentsSheet = true }, { Text("${running.size} ${if (running.size == 1) "sub-agent" else "sub-agents"} running") })
                        if (state.runningJobs > 0) InfoPill("${state.runningJobs} ${if (state.runningJobs == 1) "job" else "jobs"} running", busy = true)
                    }
                }
            },
        )
    }

        // A sub-agent's own transcript, pushed over the chat; Back pops (D53).
        stack.lastOrNull()?.let { id ->
            SubAgentPage(id, state, onBack = { stack.removeAt(stack.lastIndex) }) { items -> MessageList(items, streaming = state.busy) }
        }
    }
    if (agentsSheet) AgentsSheet(dispatches, onOpen = { stack.add(it) }, onDismiss = { agentsSheet = false })
    hyperSignIn?.let { HyperSignInSheet(it, onClose = onCloseSignIn) }
    state.permissions.firstOrNull()?.let { PermissionSheet(it, onAnswer = { a -> chat.grant(it, a) }) }
    state.question?.let { q ->
        QuestionSheet(q, onSubmit = chat::answerQuestions, onDismiss = chat::dismissQuestions)
    }
}

@Composable
private fun MessageList(items: List<ChatItem>, streaming: Boolean) {
    val listState = rememberLazyListState()
    // Follow the stream unless the reader scrolled up.
    val atBottom by remember { derivedStateOf { !listState.canScrollForward } }
    var lastCount by remember { mutableStateOf(0) }
    LaunchedEffect(items.size) {
        if (items.size != lastCount) {
            listState.scrollToItem(items.lastIndex.coerceAtLeast(0), scrollOffset = Int.MAX_VALUE / 2)
            lastCount = items.size
        }
    }
    LaunchedEffect(items.lastOrNull()) {
        if (streaming && atBottom) listState.scrollToItem(items.lastIndex, scrollOffset = Int.MAX_VALUE / 2)
    }
    LazyColumn(
        state = listState, modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(items, key = { it.key }) { item ->
            when (item) {
                is ChatItem.User -> UserBubble(item)
                is ChatItem.Assistant -> AssistantView(item)
                is ChatItem.Report -> ReportCard(item)
            }
        }
    }
}

@Composable
private fun AgentNotReady(message: String, onRetry: () -> Unit, onTerminal: () -> Unit, onUsePrism: () -> Unit) {
    val missing = message.contains("configuration is missing", ignoreCase = true)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp)).background(MaterialTheme.crush.warning.copy(alpha = 0.14f)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(if (missing) "Crush has no model provider yet" else "The agent is not ready", style = MaterialTheme.typography.titleSmall)
        Text(
            if (missing) "Sign in to Charm Hyper to use Prism, or configure a provider in the terminal (sign in or add an API key) and retry."
            else message.ifBlank { "The agent could not start." },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (missing) Button(onUsePrism, Modifier.fillMaxWidth()) { Text("Use Prism (Charm Hyper)") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (missing) {
                OutlinedButton(onRetry) { Text("Retry") }
            } else {
                Button(onRetry) { Text("Retry") }
            }
            OutlinedButton(onTerminal) { Text("Open terminal") }
        }
    }
}
