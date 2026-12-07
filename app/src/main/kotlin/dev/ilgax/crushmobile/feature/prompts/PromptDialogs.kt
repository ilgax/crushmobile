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
import dev.ilgax.crushmobile.ui.components.CodeBox
import dev.ilgax.crushmobile.ui.components.GradientButton
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import dev.ilgax.crushmobile.ui.theme.MonoLabel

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
    val haptics = rememberHaptics()
    AlertDialog(
        onDismissRequest = { p.answer.complete(false) },
        title = { Text("Trust this server?") },
        text = {
            Column {
                Text("${p.host}:${p.port}", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                Text(p.keyType.uppercase(), Modifier.padding(bottom = 4.dp), style = MonoLabel, color = MaterialTheme.colorScheme.onSurfaceVariant)
                CodeBox(p.fingerprint)
            }
        },
        confirmButton = { GradientButton("Trust and connect", { haptics.confirm(); p.answer.complete(true) }) },
        dismissButton = { TextButton({ p.answer.complete(false) }) { Text("Cancel") } },
    )
}

@Composable
private fun PasswordDialog(p: Prompt.Password) {
    var password by remember(p) { mutableStateOf("") }
    var remember by remember(p) { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val done: () -> Unit = { haptics.confirm(); p.answer.complete(PasswordAnswer(password.toCharArray(), remember)) }
    AlertDialog(
        onDismissRequest = { p.answer.complete(null) },
        title = { Text("SSH password") },
        text = {
            Column {
                Text(
                    (if (p.retry) "That password was not accepted. " else "") + "${p.user}@${p.host}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    password, { password = it }, shape = MaterialTheme.shapes.medium, singleLine = true, label = { Text("Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(remember, { remember = it })
                    Text("Remember (encrypted on this device)", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { GradientButton("Log in", done, enabled = password.isNotEmpty()) },
        dismissButton = { TextButton({ p.answer.complete(null) }) { Text("Cancel") } },
    )
}
