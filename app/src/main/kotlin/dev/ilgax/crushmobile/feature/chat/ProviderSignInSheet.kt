package dev.ilgax.crushmobile.feature.chat

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.domain.oauth.ProviderSignIn
import dev.ilgax.crushmobile.domain.oauth.ProviderSignInState
import kotlinx.coroutines.delay

/**
 * The TUI's OAuth dialog (`oauth.go`) for ChatGPT, Grok and GitHub Copilot (D76): a browser flow shows the page to open
 * (Grok also takes a pasted code), a device flow shows the code and the verification page, then the waiting, saving
 * and error states.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderSignInSheet(signIn: ProviderSignIn, onClose: () -> Unit) {
    val state by signIn.state.collectAsState()
    // Closing while the credential is being stored would leave the provider half set up.
    val closable = state !is ProviderSignInState.Saving
    LaunchedEffect(state) {
        if (state is ProviderSignInState.Done) { delay(1200); onClose() }
    }
    ModalBottomSheet(onDismissRequest = { if (closable) onClose() }) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Authenticate with ${signIn.provider.displayName}", style = MaterialTheme.typography.titleLarge)
            val cancel = { signIn.cancel(); onClose() }
            when (val s = state) {
                ProviderSignInState.Starting -> { Working("Initializing"); TextButton(cancel) { Text("Cancel") } }
                is ProviderSignInState.Browser -> BrowserWaiting(s, signIn::submitCode, cancel)
                is ProviderSignInState.Device -> DeviceWaiting(s, cancel)
                ProviderSignInState.Saving -> Working("Saving the sign-in and fetching models")
                ProviderSignInState.Done -> Text(
                    "Signed in. Choose a model to use ${signIn.provider.displayName} (Crush settings, Models).",
                    style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                )
                is ProviderSignInState.Failed -> {
                    Text(s.message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(signIn::start) { Text("Try again") }
                        OutlinedButton(onClose) { Text("Close") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Working(label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        Text(label)
    }
}

private fun open(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
private fun BrowserWaiting(s: ProviderSignInState.Browser, onCode: (String) -> Unit, onCancel: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var code by remember { mutableStateOf("") }
    Text("Open the browser and authenticate. Crush comes back here by itself.", textAlign = TextAlign.Center)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ open(context, s.url) }) { Text("Open browser") }
        OutlinedButton({ clipboard.setText(AnnotatedString(s.url)) }) { Text("Copy URL") }
    }
    Working("Waiting for browser authentication")
    if (s.codeEntry) {
        Text("Declined, or the browser didn't connect? Enter the code from the page:", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Code or callback URL") })
        Button({ onCode(code) }, enabled = code.isNotBlank()) { Text("Submit code") }
    }
    TextButton(onCancel) { Text("Cancel") }
}

@Composable
private fun DeviceWaiting(s: ProviderSignInState.Device, onCancel: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var remaining by remember { mutableLongStateOf(secondsLeft(s)) }
    LaunchedEffect(s) { while (true) { remaining = secondsLeft(s); delay(1000) } }
    Text("Copy the code, open the page and enter it there.", textAlign = TextAlign.Center)
    Text(s.userCode, fontSize = 40.sp, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ clipboard.setText(AnnotatedString(s.userCode)) }) { Text("Copy code") }
        Button({ clipboard.setText(AnnotatedString(s.userCode)); open(context, s.verificationUrl) }) { Text("Copy and open") }
    }
    Text("Browser not opening? Pay a visit to:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
    Text(s.verificationUrl, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.Center)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text("Verifying, expires in ${remaining / 60}:${"%02d".format(remaining % 60)}", style = MaterialTheme.typography.bodyMedium)
    }
    TextButton(onCancel) { Text("Cancel") }
}

private fun secondsLeft(s: ProviderSignInState.Device): Long = ((s.expiresAtMillis - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
