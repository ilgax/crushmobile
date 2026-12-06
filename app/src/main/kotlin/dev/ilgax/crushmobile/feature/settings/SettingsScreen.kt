package dev.ilgax.crushmobile.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import dev.ilgax.crushmobile.domain.profile.FolderSettings
import dev.ilgax.crushmobile.domain.profile.ProfileRepository
import dev.ilgax.crushmobile.domain.profile.SecretStore
import dev.ilgax.crushmobile.domain.termux.ShizukuSkill
import dev.ilgax.crushmobile.domain.termux.TermuxUnavailableException
import dev.ilgax.crushmobile.session.TermuxRunCommand
import dev.ilgax.crushmobile.transport.KnownHostsStore
import dev.ilgax.crushmobile.ui.components.PublicKeyCard
import dev.ilgax.crushmobile.ui.components.SectionLabel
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
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val appKey: AppKey,
    private val knownHosts: KnownHostsStore,
    private val secrets: SecretStore,
    private val repo: ProfileRepository,
    private val folders: FolderSettings,
    private val termux: TermuxRunCommand,
) : ViewModel() {
    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    init { refresh() }

    /** Current default folders, for the text fields (loaded once). */
    val folderDefaults: StateFlow<FolderDefaults?> = folders.defaults
        .let { f -> kotlinx.coroutines.flow.flow { emit(f.first()) } }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)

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
            SectionLabel("App SSH key")
            Text(
                "Add this public key to ~/.ssh/authorized_keys on servers that should accept the app. It is an ECDSA P-256 key held in the Android Keystore and cannot be exported.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PublicKeyCard(s.publicKey, fingerprint = s.fingerprint)
            OutlinedButton({ confirmRegen = true }) { Text("Generate a new key") }

            SectionLabel("Known hosts")
            if (s.hosts.isEmpty()) Muted("No servers trusted yet.")
            s.hosts.forEach { h ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(h.spec, style = MaterialTheme.typography.bodyMedium)
                        Text("${h.keyType} ${h.fingerprint}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton({ vm.forgetHost(h.spec) }) { Text("Forget") }
                }
            }

            SectionLabel("Remembered passwords")
            if (s.passwords.isEmpty()) Muted("None. Passwords are only kept when you tick Remember.")
            s.passwords.forEach { p ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${p.user}@${p.host}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton({ vm.forgetPassword(p.id) }) { Text("Forget") }
                }
            }

            SectionLabel("Default folders")
            Muted("Pre-filled when you open a folder. A missing folder is created without asking in Termux; on SSH servers you are asked first.")
            val fd by vm.folderDefaults.collectAsStateWithLifecycle()
            fd?.let { d ->
                FolderField("Termux default folder", d.termux, FolderDefaults.DEFAULT_TERMUX, vm::setTermuxFolder)
                FolderField("SSH default folder", d.ssh, FolderDefaults.DEFAULT_SSH, vm::setSshFolder)
            }

            SectionLabel("Appearance")
            Muted("The app follows the theme of the Crush workspace you have open (D26).")

            SectionLabel("Crush version")
            Muted("Pinned server version: ${ServerConnection.PINNED_CRUSH_VERSION}. Crush's own settings are under the connection's menu (Crush settings) and a folder's menu (Project settings) in the drawer.")

            SectionLabel("Shizuku")
            ShizukuSection(s.shizuku, vm::setShizukuSkill, vm::checkRish)
        }
    }
    if (confirmRegen) {
        AlertDialog(
            onDismissRequest = { confirmRegen = false },
            title = { Text("Generate a new key?") },
            text = { Text("The current key stops working. Every server (and the local Termux sshd) must be given the new public key.") },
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
        label = { Text(label) }, supportingText = { Text("Empty uses $default") },
    )
}

@Composable
private fun Muted(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

@Composable
private fun ShizukuSection(z: ShizukuUiState, onToggle: (Boolean) -> Unit, onCheck: () -> Unit) {
    val ctx = LocalContext.current
    val launch = remember { ctx.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE) }
    Muted("Lets Crush in Termux look at and control this phone through Shizuku's `rish`. Set up rish with the guide in Shizuku (Use Shizuku in terminal apps). Crush asks before each command.")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Shizuku skill for Crush in Termux", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(z.skillInstalled, onToggle, enabled = z.termuxReady && !z.busy)
    }
    when {
        !z.termuxReady -> Muted("Set up Termux first.")
        z.probed -> Muted(if (z.rishPath != null) "rish found at ${z.rishPath}" else "rish not found in Termux")
    }
    z.error?.let { Muted(it) }
    z.checkResult?.let { Muted(it) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onCheck, enabled = z.termuxReady && !z.busy) { Text("Check rish") }
        TextButton({
            val intent = launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/"))
            runCatching { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }) { Text(if (launch != null) "Open Shizuku" else "Get Shizuku") }
    }
    Muted("Folders opened after this pick it up; open ones need Restart Crush.")
}
