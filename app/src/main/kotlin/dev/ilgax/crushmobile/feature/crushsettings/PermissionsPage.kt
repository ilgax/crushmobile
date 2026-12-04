package dev.ilgax.crushmobile.feature.crushsettings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.domain.settings.SettingsCatalog
import kotlinx.coroutines.launch

/** Permissions (D41-2): the live permission mode, then the config lists; tool options and safe commands sit behind Show more. */
@Composable
fun PermissionsPage(env: SettingsEnv) {
    val ws = env.session.workspace.value
    var mode by remember { mutableStateOf(ws?.permissionMode ?: "normal") }
    var modeError by remember { mutableStateOf<String?>(null) }
    Text("Permission mode now", style = MaterialTheme.typography.titleSmall)
    Text(
        "Applies to this running workspace immediately. normal asks before non-safe commands, yolo approves ordinary requests and blocks dangerous commands, sysadmin never asks and blocks nothing.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("normal", "yolo", "sysadmin").forEach { m ->
            FilterChip(mode == m, {
                env.scope.launch {
                    runCatching { env.session.withApi { a, id -> a.setPermissionMode(id, m) } }
                        .onSuccess { mode = m; modeError = null }
                        .onFailure { modeError = it.message }
                }
            }, { Text(m) })
        }
    }
    modeError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    TieredBody(listOf(SettingsCatalog.permissions, SettingsCatalog.toolOptions), emptyList(), env, "area/Permissions")
}
