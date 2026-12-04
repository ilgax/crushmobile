package dev.ilgax.crushmobile.crash

import android.content.Intent
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.ui.theme.CodeStyle

/** "The app crashed last time", with the report to copy or share (D35). Shown once, until dismissed. */
@Composable
fun CrashDialog() {
    val ctx = LocalContext.current
    var report by remember { mutableStateOf(CrashReporter.pending(ctx)) }
    val clipboard = LocalClipboardManager.current
    val text = report ?: return
    AlertDialog(
        onDismissRequest = {},
        title = { Text("The app crashed last time") },
        text = {
            androidx.compose.foundation.layout.Column {
                Text("Copy or share this report when you ask for help. It stays on this phone unless you send it.", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text.lineSequence().take(40).joinToString("\n"), Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                    style = CodeStyle,
                )
            }
        },
        confirmButton = {
            TextButton({
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                ctx.startActivity(Intent.createChooser(send, "Share crash report"))
            }) { Text("Share") }
        },
        dismissButton = {
            androidx.compose.foundation.layout.Row {
                TextButton({ clipboard.setText(AnnotatedString(text)) }) { Text("Copy") }
                TextButton({ CrashReporter.dismiss(ctx); report = null }) { Text("Dismiss") }
            }
        },
    )
}
