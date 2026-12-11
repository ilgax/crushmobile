package dev.ilgax.crushmobile.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import android.content.Intent
import android.net.Uri
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.ilgax.crushmobile.domain.connection.ServerConnection
import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.FolderDefaults
import dev.ilgax.crushmobile.domain.profile.AppearanceSettings
import dev.ilgax.crushmobile.domain.profile.PromptSettings
import dev.ilgax.crushmobile.domain.chat.BusyPromptMode
import dev.ilgax.crushmobile.domain.profile.FolderSettings
import dev.ilgax.crushmobile.domain.profile.ProfileRepository
import dev.ilgax.crushmobile.domain.profile.SecretStore
import dev.ilgax.crushmobile.domain.termux.RishInstallResult
import dev.ilgax.crushmobile.domain.termux.ShizukuSkill
import dev.ilgax.crushmobile.domain.termux.TermuxUnavailableException
import dev.ilgax.crushmobile.session.TermuxRunCommand
import dev.ilgax.crushmobile.transport.KnownHostsStore
import dev.ilgax.crushmobile.ui.components.CodeBox
import dev.ilgax.crushmobile.ui.components.GroupDivider
import dev.ilgax.crushmobile.ui.components.SettingsGroup
import dev.ilgax.crushmobile.ui.components.SettingsRow
import dev.ilgax.crushmobile.ui.components.StatusChip
import dev.ilgax.crushmobile.ui.components.SwitchRow
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import dev.ilgax.crushmobile.ui.theme.MonoLabel
import dev.ilgax.crushmobile.ui.theme.crush
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class KnownHostRow(val spec: String, val keyType: String, val fingerprint: String)
data class SettingsState(
    val publicKey: String = "",
    val fingerprint: String = "",
    val hosts: List<KnownHostRow> = emptyList(),
    /** Profiles with a remembered password. */
    val passwords: List<ConnectionProfile> = emptyList(),
    val shizuku: ShizukuUiState = ShizukuUiState(),
)

data class ShizukuUiState(
    /** False until Termux is installed and the app may run commands in it. */
    val termuxReady: Boolean = false,
    val skillInstalled: Boolean = false,
    val rishPath: String? = null,
    val probed: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    /** Output of the last "Check rish". */
    val checkResult: String? = null,
    /** Non-error hint after "Install rish from Downloads" (e.g. grant storage, then tap again). */
    val notice: String? = null,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val appKey: AppKey,
    private val knownHosts: KnownHostsStore,
    private val secrets: SecretStore,
    private val repo: ProfileRepository,
    private val folders: FolderSettings,
    private val appearance: AppearanceSettings,
    private val prompts: PromptSettings,
    private val terminalSettings: dev.ilgax.crushmobile.domain.profile.TerminalSettings,
    private val termux: TermuxRunCommand,
) : ViewModel() {
    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    init { refresh() }

    /** Current default folders, for the text fields (loaded once). */
    val folderDefaults: StateFlow<FolderDefaults?> = folders.defaults
        .let { f -> kotlinx.coroutines.flow.flow { emit(f.first()) } }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)

    val amoled: StateFlow<Boolean> = appearance.amoled.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)
    fun setAmoled(on: Boolean) { viewModelScope.launch { appearance.setAmoled(on) } }
    val stretchLogo: StateFlow<Boolean> = appearance.stretchLogo.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, true)
    fun setStretchLogo(on: Boolean) { viewModelScope.launch { appearance.setStretchLogo(on) } }

    val busyPromptMode: StateFlow<BusyPromptMode> = prompts.busyPromptMode.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, BusyPromptMode.Steer)
    fun setBusyPromptMode(mode: BusyPromptMode) { viewModelScope.launch { prompts.setBusyPromptMode(mode) } }
    val terminalOnDevice: StateFlow<Boolean> = terminalSettings.onDevice.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, true)
    fun setTerminalOnDevice(on: Boolean) { viewModelScope.launch { terminalSettings.setOnDevice(on) } }

    fun setTermuxFolder(path: String) { viewModelScope.launch { folders.setTermux(path) } }
    fun setSshFolder(path: String) { viewModelScope.launch { folders.setSsh(path) } }

    fun refresh() {
        viewModelScope.launch {
            val ids = secrets.profilesWithPassword()
            val profiles = repo.profiles.first().filter { it.id in ids }
            _state.value = SettingsState(
                publicKey = runCatching { appKey.publicKeyOpenSsh() }.getOrDefault(""),
                fingerprint = runCatching { appKey.fingerprint() }.getOrDefault(""),
                hosts = knownHosts.all().flatMap { (spec, keys) -> keys.map { KnownHostRow(spec, it.keyType, it.fingerprintSha256) } },
                passwords = profiles,
                shizuku = _state.value.shizuku,
            )
            probeShizuku()
        }
    }

    private fun updateShizuku(f: (ShizukuUiState) -> ShizukuUiState) { _state.value = _state.value.copy(shizuku = f(_state.value.shizuku)) }

    private fun probeShizuku() {
        val st = termux.status()
        if (!st.installed || !st.permissionGranted) {
            updateShizuku { ShizukuUiState(termuxReady = false) }
            return
        }
        viewModelScope.launch {
            updateShizuku { it.copy(termuxReady = true, busy = true, error = null) }
            try {
                val p = ShizukuSkill.parseProbe(termux.run(ShizukuSkill.probe, SHIZUKU_TIMEOUT_MS).stdout)
                updateShizuku { it.copy(skillInstalled = p.skillInstalled, rishPath = p.rishPath, probed = true, busy = false) }
            } catch (e: TermuxUnavailableException) {
                updateShizuku { it.copy(busy = false, error = e.message) }
            }
        }
    }

    fun setShizukuSkill(on: Boolean) {
        viewModelScope.launch {
            updateShizuku { it.copy(busy = true, error = null) }
            try {
                val r = termux.run(if (on) ShizukuSkill.install else ShizukuSkill.remove, SHIZUKU_TIMEOUT_MS)
                updateShizuku {
                    if (r.exitCode != 0) it.copy(busy = false, error = r.stderr.ifBlank { r.stdout }.trim().ifEmpty { "The script failed (exit ${r.exitCode})." })
                    else it.copy(busy = false, skillInstalled = on && r.stdout.contains("skill ok"))
                }
            } catch (e: TermuxUnavailableException) {
                updateShizuku { it.copy(busy = false, error = e.message) }
            }
        }
    }

    fun checkRish() {
        viewModelScope.launch {
            updateShizuku { it.copy(busy = true, error = null, checkResult = null) }
            try {
                val r = termux.run(ShizukuSkill.check, SHIZUKU_TIMEOUT_MS)
                val text = r.stdout.trim().ifEmpty { r.stderr.trim() }.ifEmpty { "No output (exit ${r.exitCode})." }
                updateShizuku { it.copy(busy = false, checkResult = text) }
            } catch (e: TermuxUnavailableException) {
                updateShizuku { it.copy(busy = false, error = e.message) }
            }
        }
    }

    fun installRish() {
        viewModelScope.launch {
            updateShizuku { it.copy(busy = true, error = null, notice = null, checkResult = null) }
            try {
                val r = termux.run(ShizukuSkill.installRish, SHIZUKU_TIMEOUT_MS)
                when (val res = ShizukuSkill.parseInstallRish(r.exitCode, r.stdout, r.stderr)) {
                    RishInstallResult.NeedsStorage -> updateShizuku {
                        it.copy(busy = false, notice = "Termux needs storage access to read Downloads. Grant the permission Android just asked for, then tap Install rish from Downloads again.")
                    }
                    RishInstallResult.FilesMissing -> updateShizuku {
                        it.copy(busy = false, error = "rish and rish_shizuku.dex were not found in Downloads. In Shizuku open \"Use Shizuku in terminal apps\" \u203a Export files and export them into a folder named \"rish\" inside Downloads (Download/rish), then try again.")
                    }
                    is RishInstallResult.Failed -> updateShizuku { it.copy(busy = false, error = res.message) }
                    RishInstallResult.Installed -> {
                        val p = ShizukuSkill.parseProbe(termux.run(ShizukuSkill.probe, SHIZUKU_TIMEOUT_MS).stdout)
                        updateShizuku { it.copy(rishPath = p.rishPath, probed = true) }
                        val c = termux.run(ShizukuSkill.check, SHIZUKU_TIMEOUT_MS)
                        val text = c.stdout.trim().ifEmpty { c.stderr.trim() }.ifEmpty { "No output (exit ${c.exitCode})." }
                        updateShizuku { it.copy(busy = false, checkResult = text) }
                    }
                }
            } catch (e: TermuxUnavailableException) {
                updateShizuku { it.copy(busy = false, error = e.message) }
            }
        }
    }

    private companion object {
        const val SHIZUKU_TIMEOUT_MS = 40_000L
    }

    fun forgetHost(spec: String) { knownHosts.remove(spec); refresh() }
    fun forgetPassword(id: String) { viewModelScope.launch { secrets.forgetPassword(id); refresh() } }
    fun regenerate() { viewModelScope.launch { appKey.regenerate(); refresh() } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    var confirmRegen by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val haptics = rememberHaptics()
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(title = { Text("Settings") }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SettingsGroup("App SSH key") {
                SettingsRow(
                    "Public key", subtitle = s.fingerprint.ifEmpty { null }, icon = Icons.Filled.Lock, monoSubtitle = true,
                    onClick = { haptics.tap(); clipboard.setText(AnnotatedString(s.publicKey)) }, enabled = s.publicKey.isNotEmpty(),
                    trailing = { Text("Copy", style = MonoLabel, color = MaterialTheme.colorScheme.primary) },
                )
                GroupDivider()
                SettingsRow("Generate a new key", icon = Icons.Filled.Refresh, onClick = { confirmRegen = true })
            }
            if (s.publicKey.isNotEmpty()) CodeBox(s.publicKey)

            if (s.hosts.isNotEmpty()) SettingsGroup("Known hosts") {
                s.hosts.forEachIndexed { i, h ->
                    if (i > 0) GroupDivider()
                    SettingsRow(
                        h.spec, subtitle = "${h.keyType} ${h.fingerprint}", icon = Icons.Filled.Lock, monoSubtitle = true,
                        trailing = { TextButton({ vm.forgetHost(h.spec) }) { Text("Forget") } },
                    )
                }
            }

            if (s.passwords.isNotEmpty()) SettingsGroup("Remembered passwords") {
                s.passwords.forEachIndexed { i, p ->
                    if (i > 0) GroupDivider()
                    SettingsRow(
                        "${p.user}@${p.host}", icon = Icons.Filled.Person, monoSubtitle = true,
                        trailing = { TextButton({ vm.forgetPassword(p.id) }) { Text("Forget") } },
                    )
                }
            }

            SettingsGroup("Default folders") {
                val fd by vm.folderDefaults.collectAsStateWithLifecycle()
                fd?.let { d ->
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        FolderField("Termux default folder", d.termux, FolderDefaults.DEFAULT_TERMUX, vm::setTermuxFolder)
                        FolderField("SSH default folder", d.ssh, FolderDefaults.DEFAULT_SSH, vm::setSshFolder)
                    }
                }
            }

            SettingsGroup("Appearance") {
                SettingsRow("Theme", icon = Icons.Filled.Settings)
                GroupDivider()
                val amoled by vm.amoled.collectAsStateWithLifecycle()
                SwitchRow(
                    "AMOLED black", checked = amoled, onCheckedChange = vm::setAmoled, icon = Icons.Filled.Settings,
                )
                GroupDivider()
                val stretchLogo by vm.stretchLogo.collectAsStateWithLifecycle()
                SwitchRow(
                    "Stretch a letter in the CRUSH logo", checked = stretchLogo, onCheckedChange = vm::setStretchLogo,
                    subtitle = "One letter of the logo is drawn wider, picked at random each time the app starts.",
                    icon = Icons.Filled.Settings,
                )
            }

            SettingsGroup("While the agent is working") {
                val mode by vm.busyPromptMode.collectAsStateWithLifecycle()
                listOf(
                    BusyPromptMode.Steer to ("Steer (add to the current turn)" to "The agent reads it at its next step, as in the Crush terminal app."),
                    BusyPromptMode.Queue to ("Queue (run after it)" to "It waits and runs as its own turn when the current one ends."),
                ).forEachIndexed { i, (m, text) ->
                    if (i > 0) GroupDivider()
                    SettingsRow(
                        text.first, subtitle = text.second, onClick = { vm.setBusyPromptMode(m) },
                        trailing = { androidx.compose.material3.RadioButton(mode == m, { vm.setBusyPromptMode(m) }) },
                    )
                }
            }

            SettingsGroup("Agent terminals") {
                val onDevice by vm.terminalOnDevice.collectAsStateWithLifecycle()
                SwitchRow(
                    "Run the agent's terminals on this device", checked = onDevice, onCheckedChange = vm::setTerminalOnDevice,
                    icon = Icons.Filled.Settings,
                )
                Text(
                    "Shows the commands the agent runs in a panel above the chat. Applies the next time a folder is opened.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            SettingsGroup("Crush version") {
                SettingsRow(
                    "Pinned server version", icon = Icons.Filled.Info,
                    trailing = { StatusChip(ServerConnection.PINNED_CRUSH_VERSION, MaterialTheme.colorScheme.primary) },
                )
            }

            ShizukuSection(s.shizuku, vm::setShizukuSkill, vm::checkRish, vm::installRish)
        }
    }
    if (confirmRegen) {
        AlertDialog(
            onDismissRequest = { confirmRegen = false },
            title = { Text("Generate a new key?") },
            confirmButton = { TextButton({ vm.regenerate(); confirmRegen = false }) { Text("Generate") } },
            dismissButton = { TextButton({ confirmRegen = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun FolderField(label: String, initial: String, default: String, onChange: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    androidx.compose.material3.OutlinedTextField(
        text, { text = it; onChange(it) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(label) }, placeholder = { Text(default, style = CodeStyle) },
        textStyle = CodeStyle,
    )
}

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

@Composable
private fun ShizukuSection(z: ShizukuUiState, onToggle: (Boolean) -> Unit, onCheck: () -> Unit, onInstallRish: () -> Unit) {
    val ctx = LocalContext.current
    val shizukuInstalled = remember { ctx.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE) != null }
    val haptics = rememberHaptics()
    SettingsGroup("Shizuku") {
        SwitchRow(
            "Skill for Crush in Termux", checked = z.skillInstalled, onCheckedChange = onToggle,
            icon = Icons.Filled.Build, enabled = z.termuxReady && !z.busy,
        )
        GroupDivider()
        SettingsRow(
            "rish", icon = Icons.Filled.Check, subtitle = z.rishPath, monoSubtitle = true,
            trailing = {
                val ok = MaterialTheme.crush.success
                when {
                    !z.termuxReady -> StatusChip("unavailable", MaterialTheme.colorScheme.outline)
                    !z.probed || z.busy -> StatusChip("checking", MaterialTheme.crush.busy, pulsing = true)
                    z.rishPath != null -> StatusChip("\u2713 ready", ok)
                    else -> StatusChip("not found", MaterialTheme.crush.warning)
                }
            },
        )
        GroupDivider()
        SettingsRow("Check rish", icon = Icons.Filled.Refresh, onClick = { haptics.tap(); onCheck() }, enabled = z.termuxReady && !z.busy)
        if (z.termuxReady && z.probed && z.rishPath == null) {
            GroupDivider()
            SettingsRow("Install rish from Downloads", icon = Icons.Filled.Build, onClick = { haptics.tap(); onInstallRish() }, enabled = !z.busy)
        }
        if (!shizukuInstalled) {
            GroupDivider()
            SettingsRow(
                "Get Shizuku", icon = Icons.Filled.Share,
                onClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/"))
                    runCatching { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                },
            )
        }
        AnimatedVisibility(z.error != null || z.checkResult != null || z.notice != null) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                z.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                z.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                z.checkResult?.let { CodeBox(it) }
            }
        }
    }
}
