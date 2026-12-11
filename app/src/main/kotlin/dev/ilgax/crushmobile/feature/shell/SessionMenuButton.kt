package dev.ilgax.crushmobile.feature.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.domain.session.ContextLevel
import dev.ilgax.crushmobile.domain.session.ContextUsage
import dev.ilgax.crushmobile.ui.theme.crush

/**
 * The button of the chat top bar that opens the session details drawer (D73): a vertical-dots button with a thin ring
 * around it showing how full the session's context window is, the same percentage the Crush TUI prints in its header
 * (D50). No ring while the window of the session's model is unknown.
 */
@Composable
fun SessionMenuButton(percent: Int?, estimated: Boolean, onClick: () -> Unit) {
    val track = MaterialTheme.colorScheme.outlineVariant
    val color = when (percent?.let(ContextUsage::level)) {
        ContextLevel.Critical -> MaterialTheme.colorScheme.error
        ContextLevel.Warning -> MaterialTheme.crush.warning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val description = if (percent != null) "Session details, context ${ContextUsage.label(percent, estimated)} full" else "Session details"
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        if (percent != null) Canvas(Modifier.size(36.dp)) {
            val stroke = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
            val inset = stroke.width / 2
            val arc = Size(size.width - stroke.width, size.height - stroke.width)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = stroke)
            drawArc(color, -90f, 360f * percent.coerceIn(0, 100) / 100f, false, Offset(inset, inset), arc, style = stroke)
        }
        IconButton(onClick, Modifier.semantics { contentDescription = description }) { Icon(Icons.Filled.MoreVert, null) }
    }
}
