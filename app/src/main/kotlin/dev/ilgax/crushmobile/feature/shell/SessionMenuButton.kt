package dev.ilgax.crushmobile.feature.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.domain.session.ContextLevel
import dev.ilgax.crushmobile.domain.session.ContextUsage
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import dev.ilgax.crushmobile.ui.theme.crush
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * The session menu button of the chat top bar (D50): a vertical-dots button with a thin ring around it showing how full
 * the session's context window is, the same percentage the Crush TUI prints in its header. Hidden ring when the
 * window of the session's model is unknown. The token counts arrive live with the session events.
 */
@Composable
fun SessionMenuButton(ws: WorkspaceSession, sessionId: String, onSettings: () -> Unit, onFiles: () -> Unit, onDelete: () -> Unit) {
    val sessions by ws.sessions.collectAsStateWithLifecycle()
    val session = sessions.firstOrNull { it.id == sessionId }
    var window by remember(sessionId) { mutableStateOf<Long?>(null) }
    // The window belongs to the session's model, which can differ from the default: ask the agent session once per session.
    LaunchedEffect(sessionId) {
        window = runCatching { ws.withApi { a, id -> a.getAgentSession(id, sessionId) } }.getOrNull()
            ?.model.let { (it as? JsonObject)?.get("context_window") as? JsonPrimitive }?.longOrNull
    }
    val percent = session?.let { ContextUsage.percent(it.promptTokens, it.completionTokens, window) }
    val track = MaterialTheme.colorScheme.outlineVariant
    val color = when (percent?.let(ContextUsage::level)) {
        ContextLevel.Critical -> MaterialTheme.colorScheme.error
        ContextLevel.Warning -> MaterialTheme.crush.warning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    var menu by remember { mutableStateOf(false) }
    val description = if (percent != null) "Session menu, context ${ContextUsage.label(percent, session?.estimatedUsage == true)} full" else "Session menu"
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        if (percent != null) Canvas(Modifier.size(36.dp)) {
            val stroke = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
            val inset = stroke.width / 2
            val arc = Size(size.width - stroke.width, size.height - stroke.width)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = stroke)
            drawArc(color, -90f, 360f * percent.coerceIn(0, 100) / 100f, false, Offset(inset, inset), arc, style = stroke)
        }
        IconButton({ menu = true }, Modifier.semantics { contentDescription = description }) {
            Icon(Icons.Filled.MoreVert, null)
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Session settings") }, { menu = false; onSettings() })
                DropdownMenuItem({ Text("Modified files") }, { menu = false; onFiles() })
                DropdownMenuItem({ Text("Delete", color = MaterialTheme.colorScheme.error) }, { menu = false; onDelete() })
            }
        }
    }
}
