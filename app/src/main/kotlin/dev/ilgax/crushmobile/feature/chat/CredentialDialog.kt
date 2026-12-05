package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.domain.credential.CredentialPrompt
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import kotlinx.coroutines.launch

/**
 * The GPG passphrase or PIN dialog and the SSH password, passphrase or confirmation dialog (D52). The secret lives only in this composition's state: it is not saved, not restored
 * after rotation and not logged; it is sent once and cleared.
 */
@Composable
fun CredentialHost(workspace: WorkspaceSession) {
    val prompt by workspace.credential.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    prompt?.let { p ->
        CredentialDialog(
            p,
            onSubmit = { secret -> scope.launch { try { workspace.answerCredential(p, if (p.needsSecret) secret else "yes") } catch (_: java.io.IOException) {} } },
            onCancel = { scope.launch { try { workspace.cancelCredential(p) } catch (_: java.io.IOException) {} } },
        )
    }
}

@Composable
private fun CredentialDialog(prompt: CredentialPrompt, onSubmit: (String) -> Unit, onCancel: () -> Unit) {
    // Keyed by the request so a retry (the server asks again) starts with an empty field.
    var secret by remember(prompt.id) { mutableStateOf("") }
    val error = (prompt as? CredentialPrompt.Pinentry)?.error
    AlertDialog(
        onDismissRequest = { secret = ""; onCancel() },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(prompt.title) },
        text = {
            Column(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(prompt.message, style = MaterialTheme.typography.bodyMedium)
                prompt.details.forEach {
                    Text(it, style = dev.ilgax.crushmobile.ui.theme.CodeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                if (prompt.needsSecret) {
                    OutlinedTextField(
                        secret, { secret = it }, Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text(prompt.placeholder) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                { val s = secret; secret = ""; onSubmit(s) }, Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(8.dp),
                enabled = !prompt.needsSecret || secret.isNotEmpty(),
            ) { Text(prompt.submitLabel) }
        },
        dismissButton = { OutlinedButton({ secret = ""; onCancel() }, Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(8.dp)) { Text("Cancel") } },
    )
}
