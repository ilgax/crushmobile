package dev.ilgax.crushmobile.feature.shell

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.domain.session.SessionDot
import dev.ilgax.crushmobile.ui.components.StatusDot
import dev.ilgax.crushmobile.ui.components.pulse
import dev.ilgax.crushmobile.ui.theme.crush

/** The status dot of a session (D59): working is green and pulsing, needs you yellow, unread blue. */
@Composable
fun SessionDotView(dot: SessionDot, modifier: Modifier = Modifier, size: Dp = 9.dp) {
    val c = MaterialTheme.crush
    val (color, label) = when (dot) {
        SessionDot.Working -> c.success to "Working"
        SessionDot.NeedsYou -> c.warning to "Needs you"
        SessionDot.Unread -> c.info to "Unread"
    }
    StatusDot(color, size, modifier.semantics { contentDescription = label }.pulse(dot == SessionDot.Working))
}
