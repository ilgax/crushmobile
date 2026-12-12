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
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.ui.components.crushGradient
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import dev.ilgax.crushmobile.ui.theme.MonoLabel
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
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import dev.ilgax.crushmobile.ui.components.pulse
import dev.ilgax.crushmobile.ui.theme.crush
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.InputChip
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.PopupProperties
import dev.ilgax.crushmobile.domain.chat.AttachmentRules
import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import dev.ilgax.crushmobile.domain.mention.BoxText
import dev.ilgax.crushmobile.domain.mention.MentionOutcome
import dev.ilgax.crushmobile.domain.mention.MentionSpan
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.ilgax.crushmobile.domain.chat.ChatState

/**
 * The message box (D52, D53): Send stays available while a run is active (the prompt queues, as in the TUI) and Stop
 * sits beside it. The + button adds attachments (camera, photos, files) and rotates to a cross while its menu is open;
 * the menu does not take focus, so the keyboard stays up. Pills above show the queue, the to-do progress and whatever
 * [pills] adds; the history button opens earlier prompts.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun Composer(
    state: ChatState, enabled: Boolean, model: String?, cost: Double?, usage: List<String> = emptyList(),
    onSend: (String, List<PendingAttachment>) -> Unit, onStop: () -> Unit, onClearQueue: () -> Unit,
    onWarn: (String) -> Unit,
    loadHistory: suspend (allSessions: Boolean) -> List<String>,
    modes: dev.ilgax.crushmobile.domain.chat.ModeState,
    onMode: (dev.ilgax.crushmobile.domain.workspace.ModeAction) -> Unit,
    defaultMode: dev.ilgax.crushmobile.domain.workspace.ModeAction,
    onSetDefaultMode: (dev.ilgax.crushmobile.domain.workspace.ModeAction) -> Unit,
    slash: SlashHost,
    /** The `@` file mention (D77); null where the workspace's files cannot be reached. */
    mentions: MentionHost? = null,
    drafts: dev.ilgax.crushmobile.domain.offline.SessionDrafts? = null,
    /** The prompt of a first send whose session could not be made: put back into the box, then [onUnsentTaken]. */
    unsent: dev.ilgax.crushmobile.domain.chat.UnsentPrompt? = null, onUnsentTaken: () -> Unit = {},
    pills: @Composable () -> Unit = {},
) {
    var box by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    val text = box.text
    var mention by remember { mutableStateOf<MentionState?>(null) }
    var sheet by rememberSaveable { mutableStateOf<ComposerSheet?>(null) }
    val attachments = remember { mutableStateListOf<PendingAttachment>() }
    var menu by remember { mutableStateOf(false) }
    var nextId by remember { mutableLongStateOf(0L) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val todoLabel = todoPillLabel(state.todos)
    val queued = state.queue.shown

    /** Every change of the box goes through here: the `@` popup opens on a typed `@` and follows the word under the cursor (D77). */
    fun commit(new: TextFieldValue) {
        val old = box
        box = new
        val open = mention
        if (open == null) {
            if (mentions != null && enabled) {
                MentionSpan.typedAt(BoxText(old.text, old.selection.end), BoxText(new.text, new.selection.end))?.let { mention = MentionState(it, "", null, (mention?.id ?: 0) + 1) }
            }
        } else when (val s = MentionSpan.sync(BoxText(new.text, new.selection.end), open.start)) {
            MentionSpan.Sync.Close -> mention = null
            is MentionSpan.Sync.Query -> if (s.query != open.query) mention = open.copy(query = s.query)
        }
    }
    fun setText(t: String) = commit(TextFieldValue(t, TextRange(t.length)))

    fun add(a: PendingAttachment, tooBigMessage: String? = null) {
        val why = AttachmentRules.refusal(a, attachments, state.model)
        if (why != null) onWarn(if (tooBigMessage != null && a.bytes.size > AttachmentRules.MAX_BYTES) tooBigMessage else why) else attachments += a
    }
    fun addUris(uris: List<Uri>) {
        scope.launch {
            for (u in uris) {
                try {
                    add(withContext(Dispatchers.IO) { AttachmentIO.read(ctx, u, ++nextId) })
                } catch (e: AttachmentIO.Failure) {
                    onWarn(e.message ?: "Could not add the file")
                }
            }
        }
    }
    // The draft of this session (D58): restored once, then saved 500 ms after the last change and when leaving.
    var restored by remember { mutableStateOf(drafts == null) }
    LaunchedEffect(drafts) {
        val d = drafts?.load()
        if (d != null && box.text.isEmpty() && attachments.isEmpty()) {
            setText(d.text)
            d.attachments.forEach { attachments += PendingAttachment(++nextId, it.name, it.mimeType, it.bytes, it.path) }
        }
        restored = true
    }
    LaunchedEffect(unsent) {
        unsent?.let { u ->
            setText(if (box.text.isEmpty()) u.text else u.text + "\n" + box.text)
            u.attachments.forEach { attachments += PendingAttachment(++nextId, it.name, it.mimeType, it.bytes, it.path) }
            onUnsentTaken()
        }
    }
    val latestDraft = androidx.compose.runtime.rememberUpdatedState(Triple(restored, text, attachments.toList()))
    LaunchedEffect(drafts, restored, text, attachments.map { it.id }) {
        if (drafts == null || !restored) return@LaunchedEffect
        kotlinx.coroutines.delay(500)
        drafts.save(text, attachments.toList())
    }
    androidx.compose.runtime.DisposableEffect(drafts) {
        onDispose { latestDraft.value.let { (ok, t, a) -> if (ok) drafts?.save(t, a) } }
    }
    val supportsImages = state.model?.vision == true
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { addUris(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { addUris(it) }
    var cameraFile by remember { mutableStateOf<Pair<java.io.File, Uri>?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val t = cameraFile
        cameraFile = null
        if (ok && t != null) {
            addUris(listOf(Uri.fromFile(t.first)))
        }
    }
    val clipboard = remember(ctx) { ctx.getSystemService(android.content.ClipboardManager::class.java) }
    val hasClipImage = menu && clipboard.hasImage()

    // The `/` list (D54): open while the box holds a slash and no whitespace, like the palette on an empty prompt.
    val slashQuery = if (enabled) dev.ilgax.crushmobile.domain.chat.SlashCatalog.query(text) else null
    var commands by remember { mutableStateOf<List<dev.ilgax.crushmobile.domain.chat.SlashCommand>?>(null) }
    var mcpArgs by remember { mutableStateOf<dev.ilgax.crushmobile.api.model.MCPPrompt?>(null) }
    LaunchedEffect(slashQuery != null) {
        if (slashQuery != null) commands = slash.load() else commands = null
    }
    fun sendMcp(p: dev.ilgax.crushmobile.api.model.MCPPrompt, args: Map<String, String>) {
        scope.launch {
            try {
                val t = slash.mcpText(p, args)
                if (t.isNotBlank()) onSend(t, emptyList())
            } catch (e: java.io.IOException) {
                onWarn(e.message ?: "Could not run the prompt")
            }
        }
    }
    var customArgs by remember { mutableStateOf<dev.ilgax.crushmobile.domain.chat.CustomCommand?>(null) }
    fun runSlash(c: dev.ilgax.crushmobile.domain.chat.SlashCommand) {
        setText("")
        when (c) {
            is dev.ilgax.crushmobile.domain.chat.SlashCommand.Builtin -> slash.run(c.kind)
            is dev.ilgax.crushmobile.domain.chat.SlashCommand.Skill -> scope.launch {
                try { add(slash.skill(c.info, ++nextId)) } catch (e: java.io.IOException) { onWarn(e.message ?: "Could not read the skill") }
            }
            is dev.ilgax.crushmobile.domain.chat.SlashCommand.Custom ->
                if (c.command.arguments.isNotEmpty()) customArgs = c.command
                else onSend(dev.ilgax.crushmobile.domain.chat.CustomCommands.render(c.command, emptyMap()), emptyList())
            is dev.ilgax.crushmobile.domain.chat.SlashCommand.Mcp -> if (c.prompt.arguments.isNotEmpty()) mcpArgs = c.prompt else sendMcp(c.prompt, emptyMap())
        }
    }

    /** Picking a file in the `@` list: its path replaces the `@word`, then the file is attached unless the TUI would not (`insertFileCompletion`). */
    fun pickMention(path: String) {
        val m = mention ?: return
        val inserted = MentionSpan.insert(text, m.start, path)
        mention = null
        if (inserted == null) return
        box = TextFieldValue(inserted.text, TextRange(inserted.cursor))
        val id = ++nextId
        scope.launch {
            when (val r = mentions!!.pick(path, state.model, id)) {
                MentionOutcome.None -> {}
                is MentionOutcome.Warn -> onWarn(r.message)
                is MentionOutcome.Attach -> AttachmentRules.mentionLimitRefusal(attachments.size, state.model)?.let(onWarn) ?: run { attachments += r.attachment }
            }
        }
    }

    fun send() {
        val t = text.trim()
        if (!AttachmentRules.canSend(t, attachments)) {
            if (attachments.isNotEmpty() && t.isEmpty()) onWarn("Add a message, or a text file, to send")
            return
        }
        onSend(t, attachments.toList())
        setText("")
        attachments.clear()
        drafts?.clear()
    }

    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (queued > 0 || todoLabel != null) {
            Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (queued > 0) ComposerPill("$queued queued", { sheet = ComposerSheet.Queue })
                if (todoLabel != null) TodoPill(todoLabel, todoPillTask(state.todos), { sheet = ComposerSheet.Todos }, Modifier.weight(1f, fill = false))
            }
        }
        state.compaction?.let { CompactionPill(it) }
        pills()
        if (attachments.isNotEmpty()) AttachmentChips(attachments, onRemove = { attachments.remove(it) })
        mention?.takeIf { mentions != null }?.let { m -> MentionPopup(mentions!!, m, onFiles = { files -> mention = mention?.takeIf { it.id == m.id }?.copy(files = files) }, onWarn = onWarn, onPick = ::pickMention) }
        if (slashQuery != null) SlashList(commands?.let { dev.ilgax.crushmobile.domain.chat.SlashCatalog.filter(it, slashQuery) }, grouped = slashQuery.isEmpty(), onPick = ::runSlash)
        Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeChip(modes, defaultMode, onMode, onSetDefaultMode)
            if (state.canceling) {
                Text("Tap Stop again to cancel the run", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
            } else if (model != null) {
                Text(
                    model + (cost?.let { " \u00b7 $" + "%.2f".format(it) } ?: "") + usage.joinToString("") { " \u00b7 $it" },
                    style = MonoLabel.copy(letterSpacing = 0.sp), color = MaterialTheme.colorScheme.outline,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                box,
                { new ->
                    // A paste that is long enough becomes a paste_N.txt attachment, with the TUI's thresholds (D53).
                    val ins = new.text.length - text.length
                    val pasted = if (ins >= 20) insertedText(text, new.text) else null
                    if (pasted != null && AttachmentRules.pasteBecomesFile(pasted)) {
                        val bytes = pasted.replace("\r\n", "\n").toByteArray(Charsets.UTF_8)
                        if (bytes.size > AttachmentRules.MAX_BYTES) onWarn("Paste is too big (>5mb)")
                        else add(PendingAttachment(++nextId, AttachmentRules.nextPasteName(attachments.map { it.name }, "txt"), "text/plain; charset=utf-8", bytes))
                    } else commit(new)
                },
                Modifier.weight(1f).contentReceiver(object : ReceiveContentListener {
                    override fun onReceive(transferableContent: TransferableContent): TransferableContent? {
                        if (!transferableContent.hasMediaType(MediaType.Image)) return transferableContent
                        val uris = mutableListOf<Uri>()
                        val rest = transferableContent.consume { item -> item.uri?.let { uris += it; true } ?: false }
                        if (uris.isNotEmpty()) addUris(uris)
                        return rest
                    }
                }),
                enabled = enabled,
                placeholder = { Text(if (state.compaction != null) "Hang on..." else if (state.busy) "Queue another message" else "Message Crush") },
                leadingIcon = {
                    Box {
                        val turn by animateFloatAsState(if (menu) 45f else 0f, label = "plus")
                        IconButton({ menu = !menu }, Modifier.size(48.dp), enabled = enabled) {
                            Icon(Icons.Filled.Add, if (menu) "Close the attach menu" else "Attach", Modifier.rotate(turn))
                        }
                        DropdownMenu(menu, { menu = false }, properties = PopupProperties(focusable = false)) {
                            DropdownMenuItem({ Text("Camera") }, {
                                menu = false
                                if (!supportsImages) onWarn("The current model does not support image attachments")
                                else { val t = AttachmentIO.cameraTarget(ctx); cameraFile = t; camera.launch(t.second) }
                            }, Modifier.heightIn(min = 48.dp))
                            DropdownMenuItem({ Text("Photos") }, {
                                menu = false
                                if (!supportsImages) onWarn("The current model does not support image attachments")
                                else photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }, Modifier.heightIn(min = 48.dp))
                            DropdownMenuItem({ Text("Files") }, { menu = false; files.launch(arrayOf("*/*")) }, Modifier.heightIn(min = 48.dp))
                            if (hasClipImage) DropdownMenuItem({ Text("Paste image") }, {
                                menu = false
                                if (!supportsImages) onWarn("The current model does not support image attachments")
                                else clipboard.imageUris().let { addUris(it) }
                            }, Modifier.heightIn(min = 48.dp))
                        }
                    }
                },
                trailingIcon = if (text.isEmpty()) ({
                    IconButton({ sheet = ComposerSheet.History }, Modifier.size(48.dp)) { Icon(ChatIcons.History, "Prompt history") }
                }) else null,
                shape = RoundedCornerShape(24.dp), maxLines = 6,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                    unfocusedBorderColor = Color.Transparent, disabledBorderColor = Color.Transparent,
                ),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            if (state.busy) {
                FilledIconButton(
                    { haptics.confirm(); onStop() }, Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (state.canceling) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.errorContainer,
                        contentColor = if (state.canceling) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) { Icon(Icons.Filled.Close, if (state.queue.serverQueued) "Stop: clear the queue" else "Stop") }
            }
            val canSend = enabled && AttachmentRules.canSend(text, attachments)
            Box(
                Modifier.size(52.dp).clip(CircleShape)
                    .background(if (canSend) crushGradient() else androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.surfaceContainerHigh))
                    .clickable(enabled = canSend, role = androidx.compose.ui.semantics.Role.Button) { haptics.confirm(); send() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send, if (state.busy) "Queue message" else "Send",
                    tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                )
            }
        }
    }
    customArgs?.let { cmd ->
        ArgumentsDialog(
            "Custom Command Arguments", null,
            cmd.arguments.map { dev.ilgax.crushmobile.api.model.MCPPromptArgument(id = it, title = it, required = true) },
            onRun = { args -> customArgs = null; onSend(dev.ilgax.crushmobile.domain.chat.CustomCommands.render(cmd, args), emptyList()) },
            onWarn = onWarn, onDismiss = { customArgs = null },
        )
    }
    mcpArgs?.let { p ->
        McpArgumentsDialog(p, onRun = { args -> mcpArgs = null; sendMcp(p, args) }, onWarn = onWarn, onDismiss = { mcpArgs = null })
    }
    when (sheet) {
        ComposerSheet.Queue -> QueueSheet(state.queue.items, onClear = { onClearQueue(); sheet = null }, onDismiss = { sheet = null })
        ComposerSheet.Todos -> TodosSheet(state.todos, onDismiss = { sheet = null })
        ComposerSheet.History -> HistorySheet(loadHistory, onPick = { setText(it); sheet = null }, onDismiss = { sheet = null })
        null -> {}
    }
}

/** A small clickable mono pill (queue, to-dos). */
@Composable
internal fun ComposerPill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text, modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        style = MonoLabel.copy(letterSpacing = 0.2.sp), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/** The to-do pill: a spinner, "To-Do c/t" and the task in progress (`active_form`), as the TUI's pill (D73). */
@Composable
internal fun TodoPill(label: String, task: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (task != null) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = MaterialTheme.crush.busy)
            Spacer(Modifier.width(8.dp))
        }
        Text(label, style = MonoLabel.copy(letterSpacing = 0.2.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        if (task != null) Text(
            "  $task", Modifier.weight(1f, fill = false), style = MonoLabel.copy(letterSpacing = 0.2.sp), color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * What a compaction is doing (D63): the server's `summarize` notification carries "Compacting · 12 Messages", then the
 * progress of the checkpoint; the TUI shows it as a pill with a spinner until the closing notification (`done`) arrives.
 * The first part is the label, the rest are joined with bullets.
 */
@Composable
internal fun CompactionPill(note: String) {
    val parts = note.split(" \u00b7 ")
    Row(
        Modifier.padding(bottom = 6.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).pulse(true).background(MaterialTheme.crush.busy, androidx.compose.foundation.shape.CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(
            parts.joinToString(" \u2022 "), style = MonoLabel.copy(letterSpacing = 0.2.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The text [new] has and [old] lacks, when [new] is [old] with one block inserted. */
private fun insertedText(old: String, new: String): String? {
    var p = 0
    while (p < old.length && p < new.length && old[p] == new[p]) p++
    var s = 0
    while (s < old.length - p && old[old.length - 1 - s] == new[new.length - 1 - s]) s++
    return if (p + s == old.length) new.substring(p, new.length - s) else null
}

private fun android.content.ClipboardManager?.hasImage(): Boolean = this?.primaryClipDescription?.hasMimeType("image/*") == true

private fun android.content.ClipboardManager?.imageUris(): List<Uri> {
    val clip = this?.primaryClip ?: return emptyList()
    return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
}

/** The pending attachments as chips above the box, each with a remove button (D53). */
@Composable
private fun AttachmentChips(list: List<PendingAttachment>, onRemove: (PendingAttachment) -> Unit) {
    LazyRow(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(list, key = { it.id }) { a ->
            val thumb = remember(a.id) { if (a.isImage) decodeImage(a.bytes, 96) else null }
            InputChip(
                selected = false, onClick = {},
                label = { Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)) },
                leadingIcon = thumb?.let { { Image(it, null, Modifier.size(24.dp).clip(RoundedCornerShape(4.dp)), contentScale = ContentScale.Crop) } },
                trailingIcon = {
                    Icon(Icons.Filled.Close, "Remove ${a.name}", Modifier.size(24.dp).clip(CircleShape).clickable { onRemove(a) }.padding(4.dp))
                },
            )
        }
    }
}

internal enum class ComposerSheet { Queue, Todos, History }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheet(items: List<String>, onClear: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(), shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Queued messages", style = MaterialTheme.typography.titleLarge)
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
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            PrimaryTabRow(if (all) 1 else 0) {
                Tab(!all, { all = false }, text = { Text("This session") })
                Tab(all, { all = true }, text = { Text("All sessions") })
            }
            val list = items
            when {
                failed -> Text("Could not load the history.", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.error)
                list == null -> Text("Loading…", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                list.isEmpty() -> Text("None", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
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
