package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.api.PermissionAction
import dev.ilgax.crushmobile.api.model.PermissionRequest
import dev.ilgax.crushmobile.api.model.QuestionItem
import dev.ilgax.crushmobile.api.model.QuestionRequest
import dev.ilgax.crushmobile.api.model.QuestionResponse
import dev.ilgax.crushmobile.domain.chat.DiffEngine
import dev.ilgax.crushmobile.ui.components.Banner
import dev.ilgax.crushmobile.ui.components.BannerKind
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

private fun PermissionRequest.param(vararg keys: String): String? {
    val o = (params as? JsonObject) ?: return null
    return keys.firstNotNullOfOrNull { (o[it] as? JsonPrimitive)?.contentOrNull?.takeIf { v -> v.isNotEmpty() } }
}

/**
 * Permission prompt. Not dismissable by swipe: the agent is blocked until the user decides, and
 * a dropped sheet would hide that.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionSheet(request: PermissionRequest, onAnswer: (String) -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden })
    ModalBottomSheet(onDismissRequest = {}, sheetState = sheetState, sheetGesturesEnabled = false) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Allow ${request.toolName.ifBlank { "this action" }}?", style = MaterialTheme.typography.titleLarge)
            request.danger?.takeIf { it.isNotBlank() }?.let { Banner("Potentially dangerous: $it", kind = BannerKind.Warning) }
            if (request.description.isNotBlank()) Text(request.description, style = MaterialTheme.typography.bodyMedium)
            if (request.path.isNotBlank()) Text(request.path, style = CodeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            request.param("command")?.let { Text(it, style = CodeStyle) }
            val old = request.param("old_string")
            val new = request.param("new_string")
            val content = request.param("content")
            when {
                old != null && new != null -> DiffView(DiffEngine.diff(old, new), maxHeight = 220.dp)
                content != null -> DiffView(DiffEngine.diff("", content), maxHeight = 220.dp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ onAnswer(PermissionAction.DENY) }, Modifier.weight(1f)) { Text("Deny") }
                FilledTonalButton({ onAnswer(PermissionAction.ALLOW_SESSION) }, Modifier.weight(1f)) { Text("For session") }
                Button({ onAnswer(PermissionAction.ALLOW) }, Modifier.weight(1f)) { Text("Allow") }
            }
        }
    }
}

private class Answer {
    var yes by mutableStateOf<Boolean?>(null)
    var text by mutableStateOf("")
    val selected = mutableStateMapOf<String, Boolean>()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuestionSheet(request: QuestionRequest, onSubmit: (List<QuestionResponse>) -> Unit, onDismiss: () -> Unit) {
    val answers = remember(request.id) { request.questions.associate { it.id to Answer() } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(request.confirmTitle ?: "Crush has a question", style = MaterialTheme.typography.titleLarge)
            request.confirmDescription?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            request.questions.forEach { q -> QuestionView(q, answers.getValue(q.id)) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onDismiss, Modifier.weight(1f)) { Text("Skip") }
                Button(
                    {
                        onSubmit(request.questions.map { q ->
                            val a = answers.getValue(q.id)
                            QuestionResponse(
                                requestId = q.id,
                                selectedIds = a.selected.filterValues { it }.keys.toList(),
                                fillInText = a.text.takeIf { it.isNotBlank() },
                                yes = a.yes,
                            )
                        })
                    },
                    Modifier.weight(1f),
                ) { Text("Send") }
            }
        }
    }
}

@Composable
private fun QuestionView(q: QuestionItem, a: Answer) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(q.question, style = MaterialTheme.typography.titleSmall)
        q.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        when (q.type) {
            "yes_no" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ a.yes = true }, enabled = a.yes != true) { Text("Yes") }
                OutlinedButton({ a.yes = false }, enabled = a.yes != false) { Text("No") }
            }
            "single_choice" -> q.choices.forEach { c ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(a.selected[c.id] == true, { a.selected.keys.toList().forEach { k -> a.selected[k] = false }; a.selected[c.id] = true })
                    Text(c.label, style = MaterialTheme.typography.bodyMedium)
                }
            }
            "multi_choice" -> q.choices.forEach { c ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(a.selected[c.id] == true, { a.selected[c.id] = it })
                    Text(c.label, style = MaterialTheme.typography.bodyMedium)
                }
            }
            else -> OutlinedTextField(a.text, { a.text = it }, Modifier.fillMaxWidth(), minLines = 2)
        }
    }
}
