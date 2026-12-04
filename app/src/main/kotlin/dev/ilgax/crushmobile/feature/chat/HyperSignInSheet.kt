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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.domain.hyper.HyperSignIn
import dev.ilgax.crushmobile.domain.hyper.HyperSignInState
import kotlinx.coroutines.delay

/** Charm Hyper device-code sign-in (D37): big code with copy, the verification page, a countdown and cancel. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HyperSignInSheet(signIn: HyperSignIn, onClose: () -> Unit) {
    val state by signIn.state.collectAsState()
    // Closing while the credential is being stored would leave the chat half set up.
    val closable = state !is HyperSignInState.Saving
    androidx.lifecycle.compose.LifecycleResumeEffect(signIn) {
        signIn.onResume()
        onPauseOrDispose { }
    }
    LaunchedEffect(state) {
        if (state is HyperSignInState.Done) { delay(800); onClose() }
    }
    ModalBottomSheet(onDismissRequest = { if (closable) onClose() }) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Sign in to Charm Hyper", style = MaterialTheme.typography.titleLarge)
            when (val s = state) {
                HyperSignInState.Starting -> Progress("Contacting Hyper")
                is HyperSignInState.Waiting -> Waiting(s, onCancel = { signIn.cancel(); onClose() })
                HyperSignInState.Saving -> Progress("Saving the sign-in and starting Crush")
                HyperSignInState.Done -> Text("Signed in. Prism is ready.", style = MaterialTheme.typography.bodyLarge)
                is HyperSignInState.Failed -> {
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
private fun Progress(label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        Text(label)
    }
}

@Composable
private fun Waiting(s: HyperSignInState.Waiting, onCancel: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var remaining by remember { mutableLongStateOf(secondsLeft(s)) }
    LaunchedEffect(s) {
        while (true) { remaining = secondsLeft(s); delay(1000) }
    }
    Text("Enter this code on the Hyper page, then approve the sign-in.", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(s.userCode, fontSize = 40.sp, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ clipboard.setText(AnnotatedString(s.userCode)) }) { Text("Copy code") }
        Button({
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.verificationUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }) { Text("Open browser") }
    }
    Text(s.verificationUrl, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.Center)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text((if (s.offline) "Waiting for network" else "Waiting for approval") + ", expires in ${remaining / 60}:${"%02d".format(remaining % 60)}", style = MaterialTheme.typography.bodyMedium)
    }
    TextButton(onCancel) { Text("Cancel") }
}

private fun secondsLeft(s: HyperSignInState.Waiting): Long =
    ((s.expiresAtMillis - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
