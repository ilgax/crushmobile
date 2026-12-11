package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ButtonDefaults
import dev.ilgax.crushmobile.ui.components.GradientButton
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.api.PermissionAction
import dev.ilgax.crushmobile.api.model.PermissionRequest
import dev.ilgax.crushmobile.api.model.QuestionItem
import dev.ilgax.crushmobile.api.model.QuestionRequest
import dev.ilgax.crushmobile.api.model.QuestionResponse
import dev.ilgax.crushmobile.domain.chat.Diff
import dev.ilgax.crushmobile.domain.chat.DiffEngine
import dev.ilgax.crushmobile.ui.components.Banner
import dev.ilgax.crushmobile.ui.components.BannerKind
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private val ButtonShape = RoundedCornerShape(16.dp)
private val ButtonHeight = 48.dp

private fun PermissionRequest.param(vararg keys: String): String? {
    val o = (params as? JsonObject) ?: return null
    return keys.firstNotNullOfOrNull { (o[it] as? JsonPrimitive)?.contentOrNull?.takeIf { v -> v.isNotEmpty() } }
}

/** The diff a write-like request carries; null for other tools. Crush shows one diff for multiedit too (mirrored). */
private fun PermissionRequest.diff(): Diff? {
    val old = param("old_content", "old_string")
    val new = param("new_content", "new_string", "content")
    return when {
        new == null -> null
        else -> DiffEngine.diff(old.orEmpty(), new)
    }
}

/** Params not already shown by the tool's own body, as `key: value` lines (all of them for an MCP tool). */
private fun PermissionRequest.otherParams(shown: Set<String>): List<Pair<String, String>> =
    (params as? JsonObject)?.entries?.filter { it.key !in shown }?.map { (k, v) ->
        k to ((v as? JsonPrimitive)?.contentOrNull ?: v.toString())
    }.orEmpty()

/**
 * Permission prompt (D52). Not dismissable by swipe: the agent is blocked until the user decides, and a dropped
 * sheet would hide that. The body follows the tool; long commands and diffs show a short form that expands.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionSheet(request: PermissionRequest, onAnswer: (String) -> Unit) {
    val haptics = rememberHaptics()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden })
    ModalBottomSheet(onDismissRequest = {}, sheetState = sheetState, sheetGesturesEnabled = false) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Allow ${request.toolName.ifBlank { "this action" }}?", style = MaterialTheme.typography.titleLarge)
                request.danger?.takeIf { it.isNotBlank() }?.let { Banner("Potentially dangerous: $it", kind = BannerKind.Warning) }
                if (request.description.isNotBlank()) Text(request.description, style = MaterialTheme.typography.bodyMedium)
                PermissionBody(request)
            }
            GradientButton("Allow", { haptics.confirm(); onAnswer(PermissionAction.ALLOW) }, Modifier.fillMaxWidth())
            FilledTonalButton({ haptics.tap(); onAnswer(PermissionAction.ALLOW_SESSION) }, Modifier.fillMaxWidth().heightIn(min = ButtonHeight), shape = ButtonShape) { Text("Allow for session") }
            OutlinedButton(
                { haptics.confirm(); onAnswer(PermissionAction.DENY) }, Modifier.fillMaxWidth().heightIn(min = ButtonHeight), shape = ButtonShape,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
            ) { Text("Deny") }
        }
    }
}

@Composable
private fun PermissionBody(r: PermissionRequest) {
    val path = r.param("file_path", "path").orEmpty().ifEmpty { r.path }
    when (r.toolName) {
        "bash" -> {
            ExpandableCode(r.param("command").orEmpty())
            r.param("working_dir")?.let { Labeled("Directory", it) }
            if (r.param("run_in_background") == "true") Labeled("Runs in", "the background")
        }
        "terminal" -> {
            // What the terminal tool asks about (`TerminalPermissionsParams`): the command, or the input for a write.
            val t = dev.ilgax.crushmobile.domain.terminal.TerminalPermission.parse(r.params)
            if (t != null) {
                if (t.description.isNotEmpty()) Text(t.description, style = MaterialTheme.typography.bodyMedium)
                if (t.command.isNotEmpty()) ExpandableCode(t.command)
                if (t.workingDir.isNotEmpty()) Labeled("Directory", t.workingDir)
            } else {
                r.otherParams(emptySet()).forEach { (k, v) -> Labeled(k, v) }
            }
        }
        "edit", "write", "multiedit", "replace_symbol" -> {
            if (path.isNotEmpty()) Text(path, style = CodeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val diff = r.diff()
            if (diff != null) PermissionDiff(path.ifEmpty { r.toolName }, diff)
            r.otherParams(setOf("file_path", "path", "old_content", "new_content", "old_string", "new_string", "content")).forEach { (k, v) -> Labeled(k, v) }
        }
        "download" -> {
            r.param("url")?.let { Labeled("URL", it) }
            if (path.isNotEmpty()) Labeled("Save to", path)
            r.param("timeout")?.let { Labeled("Timeout", "$it s") }
        }
        "fetch", "agentic_fetch" -> {
            r.param("url")?.let { Labeled("URL", it) }
            r.param("format")?.let { Labeled("Format", it) }
            r.param("prompt")?.let { ExpandableCode(it, plain = true) }
        }
        "view" -> {
            if (path.isNotEmpty()) Labeled("File", path)
            r.param("offset")?.let { Labeled("From line", it) }
            r.param("limit")?.let { Labeled("Lines", it) }
        }
        "ls" -> {
            if (path.isNotEmpty()) Labeled("Folder", path)
            r.param("ignore")?.let { Labeled("Ignore", it) }
        }
        else -> {
            // MCP and any tool without a dedicated body: show every parameter.
            if (path.isNotEmpty()) Text(path, style = CodeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val rest = r.otherParams(setOf("path"))
            if (rest.isEmpty() && r.action.isNotBlank()) Labeled("Action", r.action)
            rest.forEach { (k, v) -> Labeled(k, v) }
        }
    }
}

@Composable
private fun Labeled(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ExpandableCode(value, plain = true)
    }
}

/** Two lines of [text]; "Show all" expands it in place when it is longer. */
@Composable
private fun ExpandableCode(text: String, plain: Boolean = false) {
    var open by remember(text) { mutableStateOf(false) }
    val long = text.lines().size > 2 || text.length > 120
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text, style = if (plain) MaterialTheme.typography.bodyMedium else CodeStyle,
            maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
        )
        if (long) TextButton({ open = !open }, Modifier.heightIn(min = ButtonHeight)) { Text(if (open) "Show less" else "Show all") }
    }
}

@Composable
private fun PermissionDiff(title: String, diff: Diff) {
    var full by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("+${diff.additions} −${diff.removals}", Modifier.weight(1f), style = CodeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton({ full = true }, Modifier.size(ButtonHeight)) { Icon(ChatIcons.Fullscreen, "Open the diff full screen") }
        }
        DiffView(diff, maxHeight = 220.dp)
    }
    if (full) FullscreenDiff(title, diff, onClose = { full = false })
}

private class Answer {
    var yes by mutableStateOf<Boolean?>(null)
    var text by mutableStateOf("")
    val selected = mutableStateListOf<String>()
    var other by mutableStateOf(false)
    var otherText by mutableStateOf("")
    val notes = mutableStateMapOf<String, String>()

    fun answered(q: QuestionItem): Boolean = when (q.type) {
        "yes_no" -> yes != null
        "single_choice", "multi_choice" -> selected.isNotEmpty() || (other && otherText.isNotBlank())
        else -> text.isNotBlank()
    }

    fun summary(q: QuestionItem): String = when (q.type) {
        "yes_no" -> when (yes) { true -> "Yes"; false -> "No"; null -> "No answer" }
        "single_choice", "multi_choice" -> (selected.map { id -> q.choices.firstOrNull { it.id == id }?.label ?: id } + listOfNotNull(otherText.takeIf { other && it.isNotBlank() }))
            .joinToString(", ").ifEmpty { "No answer" }
        else -> text.ifBlank { "No answer" }
    }

    fun response(q: QuestionItem) = QuestionResponse(
        requestId = q.id,
        selectedIds = selected.toList(),
        fillInText = when {
            q.type == "single_choice" || q.type == "multi_choice" -> otherText.takeIf { other && it.isNotBlank() }
            q.type == "yes_no" -> null
            else -> text.takeIf { it.isNotBlank() }
        },
        yes = yes.takeIf { q.type == "yes_no" },
        notes = notes.filterValues { it.isNotBlank() },
    )
}

/** The note key for a note on the question itself, as the server expects it. */
private const val QUESTION_NOTE = "_question"

/**
 * Question batch (D52): one question per step with its label, choices with descriptions, an "Other" fill-in on
 * choice types and optional notes; a review step lists the answers before sending when there is more than one
 * question or the server asks for a confirmation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuestionSheet(request: QuestionRequest, onSubmit: (List<QuestionResponse>) -> Unit, onDismiss: () -> Unit) {
    val answers = remember(request.id) { request.questions.associate { it.id to Answer() } }
    val review = request.questions.size > 1 || request.confirmTitle != null
    var step by remember(request.id) { mutableIntStateOf(0) }
    val last = request.questions.lastIndex
    val onReview = review && step > last
    fun submit() = onSubmit(request.questions.map { answers.getValue(it.id).response(it) })
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (onReview) {
                    Text(request.confirmTitle ?: "Review your answers", style = MaterialTheme.typography.titleLarge)
                    request.confirmDescription?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    request.questions.forEachIndexed { i, q ->
                        Column(Modifier.fillMaxWidth().clickable { step = i }.heightIn(min = ButtonHeight)) {
                            Text(q.label?.takeIf { it.isNotBlank() } ?: "Question ${i + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text(q.question, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(answers.getValue(q.id).summary(q), style = MaterialTheme.typography.titleSmall)
                        }
                    }
                } else {
                    val q = request.questions[step]
                    val label = q.label?.takeIf { it.isNotBlank() }
                    Text(
                        listOfNotNull(label, if (request.questions.size > 1) "${step + 1} of ${request.questions.size}" else null).joinToString(" · ").ifEmpty { "Crush has a question" },
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                    )
                    QuestionView(q, answers.getValue(q.id))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (step > 0) OutlinedButton({ step-- }, Modifier.weight(1f).heightIn(min = ButtonHeight), shape = ButtonShape) { Text("Back") }
                else TextButton(onDismiss, Modifier.weight(1f).heightIn(min = ButtonHeight), shape = ButtonShape) { Text("Skip") }
                val canNext = onReview || answers.getValue(request.questions[step].id).answered(request.questions[step])
                if (review && !onReview) {
                    Button({ step++ }, Modifier.weight(1f).heightIn(min = ButtonHeight), shape = ButtonShape, enabled = canNext) { Text(if (step == last) "Review" else "Next") }
                } else {
                    Button(::submit, Modifier.weight(1f).heightIn(min = ButtonHeight), shape = ButtonShape, enabled = canNext && request.questions.all { answers.getValue(it.id).answered(it) }) { Text("Send") }
                }
            }
        }
    }
}

@Composable
private fun QuestionView(q: QuestionItem, a: Answer) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(q.question, style = MaterialTheme.typography.titleMedium)
        q.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        when (q.type) {
            "yes_no" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ a.yes = true }, Modifier.heightIn(min = ButtonHeight), shape = ButtonShape, enabled = a.yes != true) { Text("Yes") }
                OutlinedButton({ a.yes = false }, Modifier.heightIn(min = ButtonHeight), shape = ButtonShape, enabled = a.yes != false) { Text("No") }
            }
            "single_choice", "multi_choice" -> {
                val single = q.type == "single_choice"
                q.choices.forEach { c ->
                    val on = c.id in a.selected
                    val toggle = {
                        if (single) { a.selected.clear(); a.other = false; if (!on) a.selected.add(c.id) }
                        else if (on) a.selected.remove(c.id) else a.selected.add(c.id)
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = ButtonHeight).clickable { toggle() }, verticalAlignment = Alignment.CenterVertically) {
                        if (single) RadioButton(on, { toggle() }) else Checkbox(on, { toggle() })
                        Column(Modifier.weight(1f)) {
                            Text(c.label, style = MaterialTheme.typography.bodyMedium)
                            c.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                    if (on) OutlinedTextField(
                        a.notes[c.id].orEmpty(), { a.notes[c.id] = it }, Modifier.fillMaxWidth().padding(start = 40.dp),
                        label = { Text("Note on this choice (optional)") }, minLines = 1, maxLines = 3,
                    )
                }
                val toggleOther = {
                    if (single && !a.other) a.selected.clear()
                    a.other = !a.other
                }
                Row(Modifier.fillMaxWidth().heightIn(min = ButtonHeight).clickable { toggleOther() }, verticalAlignment = Alignment.CenterVertically) {
                    if (single) RadioButton(a.other, { toggleOther() }) else Checkbox(a.other, { toggleOther() })
                    Text("Other", style = MaterialTheme.typography.bodyMedium)
                }
                if (a.other) OutlinedTextField(
                    a.otherText, { a.otherText = it }, Modifier.fillMaxWidth().padding(start = 40.dp),
                    label = { Text("Your answer") }, minLines = 1, maxLines = 4,
                )
            }
            else -> OutlinedTextField(a.text, { a.text = it }, Modifier.fillMaxWidth(), minLines = 2)
        }
        OutlinedTextField(
            a.notes[QUESTION_NOTE].orEmpty(), { a.notes[QUESTION_NOTE] = it }, Modifier.fillMaxWidth(),
            label = { Text("Note (optional)") }, minLines = 1, maxLines = 3,
        )
    }
}
