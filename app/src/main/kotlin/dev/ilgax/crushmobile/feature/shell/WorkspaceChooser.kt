package dev.ilgax.crushmobile.feature.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import dev.ilgax.crushmobile.ui.components.GradientButton
import dev.ilgax.crushmobile.ui.components.GroupDivider
import dev.ilgax.crushmobile.ui.components.SettingsGroup
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Shown on a connected server before a folder is chosen: recent folders and a path field. */
@Composable
fun WorkspaceChooser(vm: AppViewModel) {
    val profile by vm.selectedProfile.collectAsStateWithLifecycle()
    val default by vm.defaultFolder.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    var path by remember(profile?.id, default) { mutableStateOf(default) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Open a folder", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(
            path, { path = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Folder path") }, shape = MaterialTheme.shapes.medium,
            placeholder = { Text("~/projects or /home/me/project") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (path.isNotBlank()) vm.openWorkspace(path) }),
        )
        GradientButton("Open", { haptics.confirm(); vm.openWorkspace(path) }, enabled = path.isNotBlank())
        val recents = profile?.recentWorkspaces.orEmpty()
        if (recents.isNotEmpty()) {
            SettingsGroup("Recent", Modifier.padding(top = 8.dp)) {
                recents.forEachIndexed { i, r ->
                    if (i > 0) GroupDivider(16.dp)
                    Text(
                        r, Modifier.fillMaxWidth().clickable { vm.openWorkspace(r) }.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            }
        }
    }
}
