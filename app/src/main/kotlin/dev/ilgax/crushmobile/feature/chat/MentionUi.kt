package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.domain.chat.ModelInfo
import dev.ilgax.crushmobile.domain.mention.MentionOutcome
import dev.ilgax.crushmobile.domain.mention.MentionRanker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException

/** What the composer's `@` list needs from the screen (D77): the files, and what picking one does. */
internal class MentionHost(
    val list: suspend () -> List<String>,
    val pick: suspend (path: String, model: ModelInfo?, attachmentId: Long) -> MentionOutcome,
)

/** An open `@` popup: the `@` is at [start] in the box; [files] null means still loading; [id] tells one opening from the next. */
internal data class MentionState(val start: Int, val query: String, val files: List<String>?, val id: Int)

/** The `@` file list above the message box. Loads the files when it opens and ranks them as the query changes. */
@Composable
internal fun MentionPopup(
    host: MentionHost, state: MentionState,
    onFiles: (List<String>) -> Unit, onWarn: (String) -> Unit, onPick: (String) -> Unit,
) {
    LaunchedEffect(state.id) {
        try {
            onFiles(host.list())
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            onWarn("Could not list the files: ${e.message ?: "unknown error"}")
            onFiles(emptyList())
        }
    }
    // Ranking a big workspace takes a moment: the previous list stays up meanwhile.
    val ranked by produceState<List<String>?>(null, state.files, state.query) {
        value = state.files?.let { files -> withContext(Dispatchers.Default) { MentionRanker.rank(files, state.query) } }
    }
    MentionList(ranked, loading = state.files == null, onPick)
}

/** At most [MAX_ROWS] rows show, as the TUI's popup; the rest scrolls. Nothing is drawn when no file matches. */
@Composable
internal fun MentionList(files: List<String>?, loading: Boolean, onPick: (String) -> Unit) {
    if (!loading && files.isNullOrEmpty()) return
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).heightIn(max = ROW_HEIGHT * MAX_ROWS), shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        if (loading) {
            Text("Loading files…", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyColumn {
            items(files.orEmpty(), key = { it }) { path ->
                Text(
                    path, Modifier.fillMaxWidth().clickable { onPick(path) }.heightIn(min = ROW_HEIGHT).padding(horizontal = 16.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private const val MAX_ROWS = 10
private val ROW_HEIGHT = 44.dp
