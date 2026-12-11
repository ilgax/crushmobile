package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.api.SummaryPreview
import dev.ilgax.crushmobile.domain.session.SessionSummary
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import dev.ilgax.crushmobile.ui.theme.MonoLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import java.io.IOException

private sealed interface SummarizeStep {
    data object Form : SummarizeStep
    data class Working(val label: String) : SummarizeStep
    data class Preview(val preview: SummaryPreview) : SummarizeStep
}

/**
 * "Summarize..." of the session menu (D63): optional instructions ("focus on the failing tests") and "Preview first".
 * Unchecked it summarizes at once. Checked it asks the server for a checkpoint it has not adopted yet and shows it with
 * Keep (accept the preview exactly as returned) and Discard (delete it); dismissing the preview discards it too.
 */
@Composable
internal fun SummarizeDialog(ws: WorkspaceSession, sessionId: String, onDone: (String?) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<SummarizeStep>(SummarizeStep.Form) }
    var instructions by rememberSaveable { mutableStateOf("") }
    var previewFirst by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun fail(e: IOException) { error = SessionSummary.errorText(e); step = SummarizeStep.Form }

    fun start() {
        error = null
        val text = instructions.trim().ifEmpty { null }
        scope.launch {
            try {
                if (previewFirst) {
                    step = SummarizeStep.Working("Writing a preview...")
                    val p = ws.previewSummary(sessionId, text)
                    if (p.isEmpty) { onDone(SessionSummary.NOTHING); onDismiss() } else step = SummarizeStep.Preview(p)
                } else {
                    step = SummarizeStep.Working("Summarizing...")
                    ws.summarize(sessionId, text)
                    onDone("Summarized."); onDismiss()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                fail(e)
            }
        }
    }

    // NonCancellable: the dialog (and its scope) is gone a moment after Discard, but the delete must still reach the server.
    fun discard(p: SummaryPreview) {
        scope.launch(NonCancellable) { runCatching { ws.discardSummary(sessionId, p) } }
        onDismiss()
    }

    fun keep(p: SummaryPreview) {
        step = SummarizeStep.Working("Keeping the summary...")
        scope.launch {
            try {
                ws.acceptSummary(sessionId, p)
                onDone("Summary kept."); onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                error = SessionSummary.errorText(e); step = SummarizeStep.Preview(p)
            }
        }
    }

    when (val s = step) {
        SummarizeStep.Form -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Summarize session") },
            shape = MaterialTheme.shapes.extraLarge,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Replaces the older messages with a summary so the context fits again.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        instructions, { instructions = it }, Modifier.fillMaxWidth(),
                        label = { Text("Instructions (optional)") }, placeholder = { Text("Focus on the failing tests") },
                        minLines = 2, maxLines = 5,
                    )
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(previewFirst, role = Role.Checkbox, onValueChange = { previewFirst = it }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(previewFirst, null)
                        Text("Preview first", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(::start) { Text(if (previewFirst) "Preview" else "Summarize") } },
            dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        )
        is SummarizeStep.Working -> AlertDialog(
            onDismissRequest = {}, // the request is in flight; closing now would leave its outcome unseen
            title = { Text("Summarize session") },
            shape = MaterialTheme.shapes.extraLarge,
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text(s.label, style = MaterialTheme.typography.bodyLarge)
                }
            },
            confirmButton = {},
        )
        is SummarizeStep.Preview -> AlertDialog(
            onDismissRequest = { discard(s.preview) },
            title = { Text("Keep this summary?") },
            shape = MaterialTheme.shapes.extraLarge,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Replaces ${s.preview.replaced} ${if (s.preview.replaced == 1L) "message" else "messages"}, keeps ${s.preview.kept}" +
                            " · ${s.preview.promptTokens} prompt tokens",
                        style = MonoLabel, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) { ChatMarkdown(s.preview.text) }
                    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton({ keep(s.preview) }) { Text("Keep") } },
            dismissButton = { TextButton({ discard(s.preview) }) { Text("Discard") } },
        )
    }
}
