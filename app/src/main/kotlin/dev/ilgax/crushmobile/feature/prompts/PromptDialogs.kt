package dev.ilgax.crushmobile.feature.prompts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.domain.connection.PasswordAnswer
import dev.ilgax.crushmobile.session.Prompt
import dev.ilgax.crushmobile.session.PromptBridge
import dev.ilgax.crushmobile.ui.theme.CodeStyle

/** Dialogs for questions the SSH layer blocks on: unknown host key (TOFU, D23) and password (D30). */
@Composable
fun PromptDialogs(bridge: PromptBridge) {
    val prompt by bridge.current.collectAsStateWithLifecycle()
    when (val p = prompt) {
        is Prompt.HostKey -> HostKeyDialog(p)
        is Prompt.Password -> PasswordDialog(p)
        null -> Unit
    }
}

@Composable
private fun HostKeyDialog(p: Prompt.HostKey) {
    AlertDialog(
        onDismissRequest = { p.answer.complete(false) },
        title = { Text("Trust this server?") },
        text = {
            Column {
                Text(
                    "First connection to ${p.host}:${p.port} (${p.profileName}). Compare the fingerprint with the one " +
                        "your server shows (ssh-keygen -lf /etc/ssh/ssh_host_*_key.pub) before you trust it.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                Text(p.keyType, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(p.fingerprint, style = CodeStyle)
            }
        },
        confirmButton = { TextButton({ p.answer.complete(true) }) { Text("Trust and connect") } },
        dismissButton = { TextButton({ p.answer.complete(false) }) { Text("Cancel") } },
    )
}

@Composable
private fun PasswordDialog(p: Prompt.Password) {
    var password by remember(p) { mutableStateOf("") }
    var remember by remember(p) { mutableStateOf(false) }
    val done: () -> Unit = { p.answer.complete(PasswordAnswer(password.toCharArray(), remember)) }
    AlertDialog(
        onDismissRequest = { p.answer.complete(null) },
        title = { Text("SSH password") },
        text = {
            Column {
                Text(
                    (if (p.retry) "That password was not accepted. " else "") + "Password for ${p.user}@${p.host} (${p.profileName}).",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    password, { password = it }, singleLine = true, label = { Text("Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(remember, { remember = it })
                    Text("Remember (encrypted on this phone)", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(done, enabled = password.isNotEmpty()) { Text("Log in") } },
        dismissButton = { TextButton({ p.answer.complete(null) }) { Text("Cancel") } },
    )
}
