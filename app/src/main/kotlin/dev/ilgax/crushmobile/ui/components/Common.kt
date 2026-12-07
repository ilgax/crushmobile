package dev.ilgax.crushmobile.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.ui.theme.crush

/** Centered illustration-less empty state: icon, title, body and up to two actions. */
@Composable
fun EmptyState(
    icon: ImageVector?,
    title: String,
    body: String? = null,
    modifier: Modifier = Modifier,
    primaryLabel: String? = null,
    onPrimary: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CrushWordmark()
        Spacer(Modifier.height(10.dp))
        StripeDivider(Modifier.width(96.dp))
        Spacer(Modifier.height(20.dp))
        if (icon != null) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(64.dp)) {
                Icon(icon, null, Modifier.padding(18.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(16.dp))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (!body.isNullOrEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (primaryLabel != null && onPrimary != null) {
            Spacer(Modifier.height(24.dp))
            GradientButton(primaryLabel, onPrimary)
        }
        if (secondaryLabel != null && onSecondary != null) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onSecondary) { Text(secondaryLabel) }
        }
    }
}

@Composable
fun LoadingState(label: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(strokeWidth = 3.dp)
        Spacer(Modifier.height(16.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

/** A failure the user can read: title, details (selectable text would be nicer, kept simple) and actions. */
@Composable
fun ErrorState(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    primaryLabel: String? = "Try again",
    onPrimary: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.size(64.dp)) {
            Icon(Icons.Filled.Warning, null, Modifier.padding(18.dp), tint = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (primaryLabel != null && onPrimary != null) {
            Spacer(Modifier.height(20.dp))
            Button(onPrimary) { Text(primaryLabel) }
        }
        if (secondaryLabel != null && onSecondary != null) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onSecondary) { Text(secondaryLabel) }
        }
    }
}

enum class BannerKind { Error, Warning, Info }

/** Inline notice above content, optionally dismissable and with one action. */
@Composable
fun Banner(
    text: String,
    modifier: Modifier = Modifier,
    kind: BannerKind = BannerKind.Error,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val bg = when (kind) {
        BannerKind.Error -> MaterialTheme.colorScheme.errorContainer
        BannerKind.Warning -> MaterialTheme.crush.warning.copy(alpha = 0.18f)
        BannerKind.Info -> MaterialTheme.crush.info.copy(alpha = 0.18f)
    }
    val accent = when (kind) {
        BannerKind.Error -> MaterialTheme.colorScheme.error
        BannerKind.Warning -> MaterialTheme.crush.warning
        BannerKind.Info -> MaterialTheme.crush.info
    }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = bg) {
        Row(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Warning, null, Modifier.size(18.dp), tint = accent)
            Spacer(Modifier.width(10.dp))
            Text(text, Modifier.weight(1f).padding(vertical = 4.dp), style = MaterialTheme.typography.bodyMedium)
            if (actionLabel != null && onAction != null) androidx.compose.material3.TextButton(onAction) { Text(actionLabel) }
            if (onDismiss != null) IconButton(onDismiss) { Icon(Icons.Filled.Close, "Dismiss", Modifier.size(18.dp)) }
        }
    }
}

/** A small filled dot, e.g. connection status. */
@Composable
fun StatusDot(color: Color, size: Dp = 9.dp, modifier: Modifier = Modifier) {
    Spacer(modifier.size(size).background(color, CircleShape))
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    GroupHeader(text, modifier)
}

/** An OpenSSH public key with copy and share buttons. */
@Composable
fun PublicKeyCard(publicKey: String, modifier: Modifier = Modifier, fingerprint: String? = null) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(publicKey, style = dev.ilgax.crushmobile.ui.theme.CodeStyle)
        fingerprint?.let { Text(it, style = dev.ilgax.crushmobile.ui.theme.MonoLabel.copy(letterSpacing = 0.2.sp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString(publicKey)) }, enabled = publicKey.isNotEmpty()) { Text("Copy") }
            OutlinedButton(
                {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, publicKey)
                    ctx.startActivity(android.content.Intent.createChooser(send, "Share public key"))
                },
                enabled = publicKey.isNotEmpty(),
            ) { Text("Share") }
        }
    }
}
