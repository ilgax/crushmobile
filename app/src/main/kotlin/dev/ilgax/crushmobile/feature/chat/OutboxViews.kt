package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.domain.offline.OutboxItem
import dev.ilgax.crushmobile.ui.components.pulse
import dev.ilgax.crushmobile.ui.theme.MonoLabel

/** A prompt in the outbox (D58): a user bubble with a mono "waiting to send" pill and a cancel button; failed ones offer Retry. */
@Composable
internal fun OutboxBubble(item: OutboxItem, onCancel: () -> Unit, onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 48.dp), horizontalArrangement = Arrangement.End) {
        Surface(
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
        ) {
            Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 4.dp)) {
                item.attachments.forEach {
                    Text(it.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp))
                }
                if (item.prompt.isNotBlank()) {
                    Text(item.prompt, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(end = 12.dp))
                }
                item.error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp, end = 12.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val failed = item.failed
                    Text(
                        if (failed) "failed" else "waiting to send",
                        Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 10.dp, vertical = 4.dp).pulse(!failed),
                        style = MonoLabel.copy(letterSpacing = 0.2.sp),
                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    if (failed) TextButton(onRetry) { Text("Retry") }
                    IconButton(onCancel) { Icon(Icons.Filled.Close, "Cancel", Modifier.size(20.dp)) }
                }
            }
        }
    }
}
