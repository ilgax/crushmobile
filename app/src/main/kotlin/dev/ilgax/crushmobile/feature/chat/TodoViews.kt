package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.api.model.Todo
import dev.ilgax.crushmobile.ui.theme.crush
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

internal object TodoStatus {
    const val COMPLETED = "completed"
    const val IN_PROGRESS = "in_progress"
}

/** "c/t" progress while some todo is unfinished, as Crush's own pill shows it (it hides when all are done). */
internal fun todoPillLabel(todos: List<Todo>): String? {
    if (todos.isEmpty() || todos.all { it.status == TodoStatus.COMPLETED }) return null
    return "To-Do ${todos.count { it.status == TodoStatus.COMPLETED }}/${todos.size}"
}

/** The task being worked on, as the TUI's pill shows it (`pills.go` todoPill): the first in-progress todo's `active_form`, else its content. */
internal fun todoPillTask(todos: List<Todo>): String? =
    todos.firstOrNull { it.status == TodoStatus.IN_PROGRESS }?.let { it.activeForm.ifBlank { it.content } }?.takeIf { it.isNotBlank() }

/** The todos a `todos` tool call carries (its input JSON), empty when it cannot be read. */
internal fun parseTodosInput(input: String): List<Todo> = try {
    val arr = Json.parseToJsonElement(input).jsonObject["todos"] as? JsonArray ?: JsonArray(emptyList())
    arr.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        Todo(content = s("content"), status = s("status"), activeForm = s("active_form"))
    }
} catch (_: Exception) {
    emptyList()
}

@Composable
internal fun TodoList(todos: List<Todo>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        todos.forEach { t ->
            val done = t.status == TodoStatus.COMPLETED
            val active = t.status == TodoStatus.IN_PROGRESS
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    done -> Icon(Icons.Filled.Check, "Done", Modifier.size(18.dp), tint = MaterialTheme.crush.success)
                    active -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.crush.busy)
                    else -> Spacer(Modifier.size(16.dp).border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape))
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    if (active && t.activeForm.isNotBlank()) t.activeForm else t.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (done) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface,
                    textDecoration = if (done) TextDecoration.LineThrough else null,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TodosSheet(todos: List<Todo>, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("To-Do ${todos.count { it.status == TodoStatus.COMPLETED }}/${todos.size}", style = MaterialTheme.typography.titleLarge)
            TodoList(todos)
        }
    }
}
