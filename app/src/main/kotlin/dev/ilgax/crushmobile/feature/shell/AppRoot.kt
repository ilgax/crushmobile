package dev.ilgax.crushmobile.feature.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.feature.connections.ConnectionEditScreen
import dev.ilgax.crushmobile.feature.crushsettings.CrushSettingsHost
import dev.ilgax.crushmobile.feature.prompts.PromptDialogs
import dev.ilgax.crushmobile.feature.settings.SettingsScreen
import dev.ilgax.crushmobile.feature.termux.TermuxSetupScreen
import dev.ilgax.crushmobile.ui.components.LocalLogoOptions
import dev.ilgax.crushmobile.ui.components.LogoOptions
import dev.ilgax.crushmobile.ui.theme.CrushTheme

/** The whole UI: themed with the open workspace's Crush palette (D26), one full screen at a time. */
@Composable
fun AppRoot(vm: AppViewModel = hiltViewModel()) {
    val palette by vm.palette.collectAsStateWithLifecycle()
    val screen by vm.screen.collectAsStateWithLifecycle()
    val amoled by vm.amoled.collectAsStateWithLifecycle()
    val stretchLogo by vm.stretchLogo.collectAsStateWithLifecycle()
    val crushVersion by vm.crushVersion.collectAsStateWithLifecycle()
    CrushTheme(palette, amoled) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalLogoOptions provides LogoOptions(stretch = stretchLogo, version = crushVersion),
        ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
                when (val s = screen) {
                    Screen.Main -> MainScreen(vm)
                    Screen.Settings -> {
                        BackHandler(onBack = vm::back)
                        SettingsScreen(onBack = vm::back)
                    }
                    is Screen.EditConnection -> {
                        BackHandler(onBack = vm::back)
                        ConnectionEditScreen(profileId = s.profileId, onBack = vm::back, onSaved = { id -> vm.selectProfile(id) }, onDeleted = vm::deleteProfile)
                    }
                    Screen.CrushSettings -> {
                        BackHandler(onBack = vm::back)
                        when (val t = vm.crushSettings.collectAsStateWithLifecycle().value) {
                            null -> vm.back()
                            is CrushSettingsUi.Ready -> CrushSettingsHost(t.session, t.scope, t.title, onBack = vm::back)
                            is CrushSettingsUi.Loading -> SettingsStatus(t.title, vm::back) { androidx.compose.material3.CircularProgressIndicator() }
                            is CrushSettingsUi.Failed -> SettingsStatus(t.title, vm::back) {
                                androidx.compose.material3.Text(t.message, color = androidx.compose.material3.MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    is Screen.SessionSettings -> {
                        BackHandler(onBack = vm::back)
                        val ws = (vm.workspace.collectAsStateWithLifecycle().value as? WorkspaceUi.Open)?.session
                        if (ws == null) vm.back() else dev.ilgax.crushmobile.feature.session.SessionSettingsScreen(ws, s.sessionId, vm, onBack = vm::back)
                    }
                    Screen.TermuxSetup -> {
                        BackHandler(onBack = vm::back)
                        TermuxSetupScreen(onBack = vm::back, onReady = { p -> vm.selectProfile(p.id) })
                    }
                }
                PromptDialogs(vm.prompts)
                dev.ilgax.crushmobile.crash.CrashDialog()
            }
        }
        }
    }
}

/** A settings screen that is still loading or could not open. */
@androidx.compose.runtime.Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
private fun SettingsStatus(title: String, onBack: () -> Unit, content: @androidx.compose.runtime.Composable () -> Unit) {
    androidx.compose.material3.Scaffold(
        containerColor = androidx.compose.material3.MaterialTheme.colorScheme.background,
        topBar = {
            androidx.compose.material3.TopAppBar(
                title = { androidx.compose.material3.Text(title, maxLines = 1) },
                navigationIcon = { androidx.compose.material3.IconButton(onBack) { androidx.compose.material3.Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding -> androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(padding).padding(androidx.compose.ui.unit.Dp(16f))) { content() } }
}
