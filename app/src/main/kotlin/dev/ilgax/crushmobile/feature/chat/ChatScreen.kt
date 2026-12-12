package dev.ilgax.crushmobile.feature.chat

import dev.ilgax.crushmobile.ui.components.GradientButton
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
    onNewSession: () -> Unit,
    onSessionSettings: () -> Unit,
    onInitialize: () -> Unit,
    onSignIn: (dev.ilgax.crushmobile.domain.oauth.AccountProvider) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val state by chat.state.collectAsStateWithLifecycle()
    // Null in the landing state of a new session: the server has no session until the first send (D71).
    val sessionId by chat.sessionId.collectAsStateWithLifecycle()
    val modes by chat.modes.collectAsStateWithLifecycle()
    val config by workspace.config.collectAsStateWithLifecycle()
    val choices = dev.ilgax.crushmobile.feature.crushsettings.rememberChoices(workspace, (config as? kotlinx.serialization.json.JsonObject)?.get("providers"))
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val toast = { msg: String -> android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show() }
    // Landing state (no session yet): the TUI's model pick writes only the global large model (`saveModelPick` with no session id).
    var pickingModel by remember { mutableStateOf(false) }
    val slash = rememberSlashHost(chat, workspace, state, modes, config, choices, onNewSession, onSessionSettings, { pickingModel = true }, onInitialize, toast)
    val mentions = remember(chat, workspace) {
        if (workspace.canMention) MentionHost(list = workspace::listMentionFiles, pick = chat::mention) else null
    }
    val defaultMode = remember(config) { dev.ilgax.crushmobile.domain.workspace.DefaultMode.of(config) }
    val showTimestamps = remember(config) { dev.ilgax.crushmobile.domain.chat.ReplyTimestamps.enabled(config) }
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
        LocalReplyTimestamps provides showTimestamps,
    ) {
    Column(Modifier.fillMaxSize().imePadding()) {
        Box(Modifier.weight(1f)) {
            when {
                state.loadError != null && !state.loaded -> ErrorState(
                    "Could not load the session", state.loadError!!, primaryLabel = "Try again",
                    onPrimary = { scope.launch { chat.load() } },
                )
                !state.loaded -> LoadingState("Loading messages")
                items.isEmpty() && state.outbox.isEmpty() -> EmptyState(Icons.Filled.Add, "Ask Crush anything")
                else -> MessageList(items, streaming = state.busy, outbox = state.outbox, onCancelOutbox = chat::cancelOutbox, onRetryOutbox = chat::retryOutbox)
            }
        }
        state.error?.let {
            Banner(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), kind = BannerKind.Error, onDismiss = chat::clearError)
        }
        state.notice?.let {
            Banner(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), kind = BannerKind.Info, onDismiss = chat::clearNotice)
        }
        touchHint?.let {
            Banner(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), kind = BannerKind.Warning)
        }
        agentError?.let { AgentNotReady(it.message.orEmpty(), onRetryAgent, onOpenTerminal, onUsePrism, onSignIn) }
        if (state.planCardOpen && modes.input == dev.ilgax.crushmobile.domain.chat.InputMode.Plan) {
            Box(Modifier.padding(horizontal = 12.dp)) {
                PlanHandoffCard(
                    onStart = { chat.startCoding(false) }, onYolo = { chat.startCoding(true) },
                    onRevise = chat::revisePlan, onDismiss = chat::dismissPlanCard,
                )
            }
        }
        sessionId?.let { sid -> workspace.terminals?.let { dev.ilgax.crushmobile.feature.terminal.TerminalDock(it, sid) } }
        val usageState by workspace.usage.collectAsStateWithLifecycle()
        val usageConfig by workspace.config.collectAsStateWithLifecycle()
        val usageParts = remember(usageState, usageConfig) { dev.ilgax.crushmobile.domain.usage.UsageDisplay.of(usageState, usageConfig).headerParts() }
        val drafts = remember(workspace, sessionId) { workspace.drafts(sessionId) }
        // Keyed by the chat, not the session id, so the composer survives its first send making the session.
        androidx.compose.runtime.key(chat) {
        Composer(
            state = state, enabled = agentError == null, drafts = drafts,
            unsent = state.unsent, onUnsentTaken = chat::clearUnsent,
            model = state.model?.let { listOfNotNull(it.name, it.provider, it.reasoning).joinToString(" · ") },
            cost = state.session?.cost?.takeIf { it > 0 },
            usage = usageParts,
            onSend = chat::send, onStop = chat::stopOrClear, onClearQueue = chat::clearQueue, onWarn = chat::reportWarning,
            loadHistory = chat::history,
            modes = modes, onMode = chat::switchMode, slash = slash, defaultMode = defaultMode,
            mentions = mentions,
            onSetDefaultMode = { a ->
                scope.launch { toast(try { workspace.setDefaultMode(a) } catch (e: java.io.IOException) { e.message ?: "Could not save the default mode" }) }
            },
            pills = {
                if (state.planReady && !state.planCardOpen && modes.input == dev.ilgax.crushmobile.domain.chat.InputMode.Plan) {
                    Row(Modifier.padding(bottom = 6.dp)) { androidx.compose.material3.AssistChip({ chat.reopenPlanCard() }, { Text("Plan ready: start coding?") }) }
                }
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
    }

        // A sub-agent's own transcript, pushed over the chat; Back pops (D53).
        stack.lastOrNull()?.let { id ->
            SubAgentPage(id, state, onBack = { stack.removeAt(stack.lastIndex) }) { items -> MessageList(items, streaming = state.busy) }
        }
    }
    if (pickingModel) dev.ilgax.crushmobile.feature.crushsettings.ModelPickerDialog(
        choices, dev.ilgax.crushmobile.feature.crushsettings.rememberRecentChoices(config, "large", choices), onDismiss = { pickingModel = false },
    ) { m ->
        pickingModel = false
        val sel = dev.ilgax.crushmobile.api.model.SelectedModel(model = m.id, provider = m.provider, reasoningEffort = m.defaultEffort.ifBlank { null })
        scope.launch {
            toast(try {
                workspace.withApi { a, id ->
                    a.setPreferredModel(id, 0, "large", kotlinx.serialization.json.Json.encodeToJsonElement(dev.ilgax.crushmobile.api.model.SelectedModel.serializer(), sel))
                    a.updateAgent(id)
                }
                "Large model changed to ${m.name}"
            } catch (e: java.io.IOException) { e.message ?: "Could not change the model" })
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
internal fun MessageList(
    items: List<ChatItem>, streaming: Boolean,
    outbox: List<dev.ilgax.crushmobile.domain.offline.OutboxItem> = emptyList(),
    onCancelOutbox: (String) -> Unit = {}, onRetryOutbox: (String) -> Unit = {},
) {
    val listState = rememberLazyListState()
    // Follow the stream unless the reader scrolled up.
    val atBottom by remember { derivedStateOf { !listState.canScrollForward } }
    var lastCount by remember { mutableStateOf(0) }
    val total = items.size + outbox.size
    LaunchedEffect(total) {
        if (total != lastCount) {
            listState.scrollToItem((total - 1).coerceAtLeast(0), scrollOffset = Int.MAX_VALUE / 2)
            lastCount = total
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
        items(outbox, key = { "outbox-" + it.id }) { o -> OutboxBubble(o, onCancel = { onCancelOutbox(o.id) }, onRetry = { onRetryOutbox(o.id) }) }
    }
}

@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
private fun AgentNotReady(
    message: String, onRetry: () -> Unit, onTerminal: () -> Unit, onUsePrism: () -> Unit,
    onSignIn: (dev.ilgax.crushmobile.domain.oauth.AccountProvider) -> Unit,
) {
    val missing = message.contains("configuration is missing", ignoreCase = true)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp)).background(MaterialTheme.crush.warning.copy(alpha = 0.14f)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(if (missing) "No model. Sign in to Hyper." else "The agent is not ready", style = MaterialTheme.typography.titleSmall)
        if (!missing) Text(
            message.ifBlank { "The agent could not start." },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (missing) GradientButton("Use Prism (Charm Hyper)", onUsePrism, Modifier.fillMaxWidth())
        if (missing) {
            Text("Or sign in with an account:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                dev.ilgax.crushmobile.domain.oauth.AccountProvider.entries.forEach { p -> OutlinedButton({ onSignIn(p) }) { Text(p.displayName) } }
            }
        }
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

/** The actions behind the `/` list (D54): each runs what the app's own screens run for the same job. */
@Composable
private fun rememberSlashHost(
    chat: ChatController, workspace: WorkspaceSession, state: dev.ilgax.crushmobile.domain.chat.ChatState,
    modes: dev.ilgax.crushmobile.domain.chat.ModeState, config: kotlinx.serialization.json.JsonElement?,
    choices: List<dev.ilgax.crushmobile.feature.crushsettings.ModelChoice>,
    onNewSession: () -> Unit, onSessionSettings: () -> Unit, onPickModel: () -> Unit, onInitialize: () -> Unit, toast: (String) -> Unit,
): SlashHost {
    val scope = rememberCoroutineScope()
    val latest = androidx.compose.runtime.rememberUpdatedState(Triple(state, modes, Pair(config, choices)))
    return remember(chat, workspace) {
        fun large(): kotlinx.serialization.json.JsonObject? =
            (((latest.value.third.first as? kotlinx.serialization.json.JsonObject)?.get("models") as? kotlinx.serialization.json.JsonObject)?.get("large")) as? kotlinx.serialization.json.JsonObject
        fun prim(o: kotlinx.serialization.json.JsonObject?, k: String) = (o?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        // The TUI offers the toggle for models that think without effort levels.
        fun thinking(): dev.ilgax.crushmobile.domain.chat.SlashCatalog.Thinking? {
            val sel = large()
            val cur = latest.value.third.second.firstOrNull { it.provider == prim(sel, "provider") && it.id == prim(sel, "model") }
            return if (cur != null && cur.thinking && cur.efforts.isEmpty()) {
                dev.ilgax.crushmobile.domain.chat.SlashCatalog.Thinking((sel?.get("think") as? kotlinx.serialization.json.JsonPrimitive)?.content == "true")
            } else null
        }
        SlashHost(
            load = {
                val (skills, prompts) = workspace.slashSources()
                dev.ilgax.crushmobile.domain.chat.SlashCatalog.build(skills, prompts, thinking(), hasSession = chat.sessionId.value != null, modes = latest.value.second, custom = workspace.customCommands())
            },
            run = { kind ->
                val busy = latest.value.first.busy
                fun report(block: suspend () -> String) = scope.launch {
                    toast(try { block() } catch (e: java.io.IOException) { e.message ?: "Failed" })
                }
                when (kind) {
                    dev.ilgax.crushmobile.domain.chat.BuiltinCommand.NewSession -> onNewSession()
                    dev.ilgax.crushmobile.domain.chat.BuiltinCommand.SwitchModel ->
                        if (chat.sessionId.value == null) onPickModel() else onSessionSettings()
                    dev.ilgax.crushmobile.domain.chat.BuiltinCommand.Summarize ->
                        if (busy) toast("Agent is busy, please wait before summarizing session...")
                        else report { val sid = chat.sessionId.value ?: return@report "No session yet."; workspace.withApi { a, id -> a.summarizeSession(id, sid) }; "Summarized." }
                    dev.ilgax.crushmobile.domain.chat.BuiltinCommand.ToggleThinking -> report {
                        val sel = large() ?: throw java.io.IOException("agent configuration not found")
                        val on = thinking()?.on == true
                        workspace.withApi { a, id ->
                            a.setPreferredModel(id, dev.ilgax.crushmobile.domain.settings.ConfigScope.Global.wire, "large", kotlinx.serialization.json.JsonObject(sel + ("think" to kotlinx.serialization.json.JsonPrimitive(!on))))
                            a.updateAgent(id)
                        }
                        if (on) "Thinking mode disabled" else "Thinking mode enabled"
                    }
                    dev.ilgax.crushmobile.domain.chat.BuiltinCommand.TogglePlan ->
                        chat.switchMode(if (latest.value.second.input == dev.ilgax.crushmobile.domain.chat.InputMode.Plan) dev.ilgax.crushmobile.domain.workspace.ModeAction.Code else dev.ilgax.crushmobile.domain.workspace.ModeAction.Plan)
                    dev.ilgax.crushmobile.domain.chat.BuiltinCommand.ToggleYolo -> chat.switchMode(dev.ilgax.crushmobile.domain.workspace.ModeAction.Yolo)
                    dev.ilgax.crushmobile.domain.chat.BuiltinCommand.ToggleSysadmin -> chat.switchMode(dev.ilgax.crushmobile.domain.workspace.ModeAction.Sysadmin)
                    dev.ilgax.crushmobile.domain.chat.BuiltinCommand.Initialize ->
                        if (busy) toast("Agent is busy, please wait before initializing the project...") else onInitialize()
                }
            },
            skill = { skill, id -> workspace.skillAttachment(skill, id) },
            mcpText = { p, args -> workspace.mcpPromptText(p, args) },
        )
    }
}
