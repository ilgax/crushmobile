package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.domain.chat.InputMode
import dev.ilgax.crushmobile.domain.chat.ModeBadge
import dev.ilgax.crushmobile.domain.chat.ModeRules
import dev.ilgax.crushmobile.domain.chat.ModeState
import dev.ilgax.crushmobile.domain.chat.PermissionMode
import dev.ilgax.crushmobile.domain.workspace.DefaultMode
import dev.ilgax.crushmobile.domain.workspace.ModeAction
import dev.ilgax.crushmobile.ui.theme.MonoLabel
import dev.ilgax.crushmobile.ui.theme.crush
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.ui.components.GradientButton
import dev.ilgax.crushmobile.ui.components.rememberHaptics

private fun ink(bg: Color) = if (bg.luminance() > 0.5f) Color(0xFF111114) else Color.White

/**
 * The mode near the composer (D54): the TUI's badge (PLAN MODE, YOLO MODE, SYSADMIN MODE in the TUI's colours) or a quiet
 * "Code" in plain coding. Tapping opens the quick switch; the same switches the TUI offers, with the same banners.
 * The menu tags the mode new sessions start in (`options.default_mode`) and offers "Set default" on the others, as the
 * TUI's mode menu does with a right-click; Sysadmin as the default asks for a deliberate second confirmation (D63).
 */
@Composable
internal fun ModeChip(modes: ModeState, defaultMode: ModeAction, onPick: (ModeAction) -> Unit, onSetDefault: (ModeAction) -> Unit) {
    val c = MaterialTheme.crush
    val badge = modes.badge
    val bg = when (badge) {
        ModeBadge.Plan -> Color(c.palette.plan)
        ModeBadge.Yolo -> c.yolo
        ModeBadge.Sysadmin -> c.danger
        null -> Color.Transparent
    }
    var open by remember { mutableStateOf(false) }
    var confirmSysadmin by remember { mutableStateOf(false) }
    if (confirmSysadmin) AlertDialog(
        onDismissRequest = { confirmSysadmin = false },
        title = { Text("Start every session in Sysadmin?") },
        text = { Text(DefaultMode.SYSADMIN_CONFIRM.substringBeforeLast(" Do that again"), style = MaterialTheme.typography.bodyMedium) },
        shape = MaterialTheme.shapes.extraLarge,
        confirmButton = { TextButton({ confirmSysadmin = false; onSetDefault(ModeAction.Sysadmin) }) { Text("Make default", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ confirmSysadmin = false }) { Text("Cancel") } },
    )
    Box {
        Surface(
            { open = true }, shape = RoundedCornerShape(50),
            color = if (badge == null) MaterialTheme.colorScheme.surfaceContainerHigh else bg,
            modifier = Modifier.heightIn(min = 32.dp),
        ) {
            Text(
                badge?.label ?: "Code", Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                style = MonoLabel.copy(letterSpacing = 0.4.sp), fontWeight = FontWeight.Bold,
                color = if (badge == null) MaterialTheme.colorScheme.onSurfaceVariant else ink(bg),
            )
        }
        DropdownMenu(open, { open = false }) {
            val current = when {
                modes.input == InputMode.Plan -> ModeAction.Plan
                modes.permission == PermissionMode.Sysadmin -> ModeAction.Sysadmin
                modes.permission == PermissionMode.Yolo -> ModeAction.Yolo
                else -> ModeAction.Code
            }
            listOf(
                Triple(ModeAction.Code, "Code", ModeRules.CODE_BANNER),
                Triple(ModeAction.Plan, "Plan", ModeRules.PLAN_BANNER),
                Triple(ModeAction.Yolo, "Yolo", ModeRules.YOLO_BANNER),
                Triple(ModeAction.Sysadmin, "Sysadmin", ModeRules.SYSADMIN_BANNER),
            ).forEach { (a, title, desc) ->
                DropdownMenuItem(
                    text = {
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Text(title, style = MaterialTheme.typography.bodyLarge)
                            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    onClick = { open = false; if (a != current) onPick(a) },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (a == current) Icon(Icons.Filled.Check, "Current mode", Modifier.size(20.dp))
                            if (a == defaultMode) {
                                Text(
                                    "DEFAULT", Modifier.padding(start = 8.dp), style = MonoLabel.copy(letterSpacing = 0.4.sp),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                TextButton(
                                    { open = false; if (DefaultMode.needsConfirm(a, defaultMode)) confirmSysadmin = true else onSetDefault(a) },
                                    Modifier.heightIn(min = 48.dp),
                                ) { Text("Set default", style = MaterialTheme.typography.labelMedium) }
                            }
                        }
                    },
                    modifier = Modifier.heightIn(min = 56.dp),
                )
            }
        }
    }
}

/**
 * The plan handoff (D54, `plan_handoff_inline.go`): "Ready to start coding?" with Start coding, Yolo coding and Revise plan.
 * Revise asks "What should change?" and sends the answer as an ordinary message. The close button keeps the pending plan.
 */
@Composable
internal fun PlanHandoffCard(onStart: () -> Unit, onYolo: () -> Unit, onRevise: (String) -> Unit, onDismiss: () -> Unit) {
    val haptics = rememberHaptics()
    var revising by rememberSaveable { mutableStateOf(false) }
    var feedback by rememberSaveable { mutableStateOf("") }
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (revising) "What should change?" else "Ready to start coding?", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                IconButton(onDismiss, Modifier.size(48.dp)) { Icon(Icons.Filled.Close, "Close, keep the plan") }
            }
            if (revising) {
                OutlinedTextField(
                    feedback, { feedback = it }, Modifier.fillMaxWidth().padding(end = 12.dp), placeholder = { Text("Describe the changes...") },
                    minLines = 2, maxLines = 6,
                )
                Row(Modifier.padding(end = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ onRevise(feedback.trim()); feedback = ""; revising = false }, enabled = feedback.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) { Text("Send") }
                    TextButton({ revising = false }, Modifier.heightIn(min = 48.dp)) { Text("Back") }
                }
            } else {
                val pad = PaddingValues(horizontal = 8.dp)
                Row(Modifier.padding(end = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GradientButton("Start coding", { haptics.confirm(); onStart() }, Modifier.weight(1f))
                    FilledTonalButton(
                        onYolo, Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = pad,
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.crush.yolo, contentColor = ink(MaterialTheme.crush.yolo)),
                    ) { Text("Yolo coding", maxLines = 1) }
                    OutlinedButton({ revising = true }, Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = pad) { Text("Revise plan", maxLines = 1) }
                }
            }
        }
    }
}
