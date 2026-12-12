package dev.ilgax.crushmobile.feature.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.domain.chat.UpdateNotice
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import dev.ilgax.crushmobile.ui.components.Banner
import dev.ilgax.crushmobile.ui.components.BannerKind
import dev.ilgax.crushmobile.ui.components.GradientButton
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Crush's "Would you like to initialize this project?" (D54, `onboarding.go`), asked once when a folder opens and needs it. */
@Composable
internal fun InitProjectDialog(ws: WorkspaceSession, onYes: () -> Unit, onNo: () -> Unit) {
    val needs by ws.needsInit.collectAsStateWithLifecycle()
    val config by ws.config.collectAsStateWithLifecycle()
    var answered by remember(ws) { mutableStateOf(false) }
    val haptics = rememberHaptics()
    if (!needs || answered) return
    val initFile = (((config as? JsonObject)?.get("options") as? JsonObject)?.get("initialize_as") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: "AGENTS.md"
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Would you like to initialize this project?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(ws.path, style = CodeStyle, color = MaterialTheme.colorScheme.primary)
                Text("When I initialize your codebase I examine the project and put the result into an $initFile file which serves as general context.")
                Text("You can also initialize anytime by typing / in the message box.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Would you like to initialize now?")
            }
        },
        confirmButton = { GradientButton("Yep!", { haptics.confirm(); answered = true; onYes() }) },
        dismissButton = { TextButton({ answered = true; onNo() }, Modifier.heightIn(min = 48.dp)) { Text("Nope") } },
    )
}

/** Crush's `update_available` notice with the TUI's wording; dismissible, and apart from the pinned-version banner (D54). */
@Composable
internal fun UpdateBanner(ws: WorkspaceSession) {
    val update by ws.update.collectAsStateWithLifecycle()
    update?.let {
        Banner(UpdateNotice.text(it), Modifier.padding(horizontal = 12.dp, vertical = 4.dp), kind = BannerKind.Info, onDismiss = ws::dismissUpdate)
    }
}

/**
 * `notify.TypeReAuthenticate` (D76): Crush's credential for a provider was refused, and the TUI opens that provider's sign-in
 * (`handleReAuthenticate`). The banner offers the same sign-in; a provider without an account flow here only gets the notice.
 */
@Composable
internal fun ReAuthBanner(ws: WorkspaceSession, onSignIn: (String) -> Boolean) {
    val id by ws.reAuthenticate.collectAsStateWithLifecycle()
    id?.let { provider ->
        val name = if (provider == "hyper") "Charm Hyper" else dev.ilgax.crushmobile.domain.oauth.AccountProvider.byId(provider)?.displayName ?: provider
        val canSignIn = provider == "hyper" || dev.ilgax.crushmobile.domain.oauth.AccountProvider.byId(provider) != null
        Banner(
            "Your $name sign-in was refused. Sign in again to continue.", Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            kind = BannerKind.Warning, actionLabel = if (canSignIn) "Sign in" else null, onAction = if (canSignIn) ({ onSignIn(provider) }) else null,
            onDismiss = ws::dismissReAuthenticate,
        )
    }
}
