package dev.ilgax.crushmobile.feature.connections

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.domain.profile.AuthKind
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.ProfileRepository
import dev.ilgax.crushmobile.domain.profile.SecretStore
import dev.ilgax.crushmobile.domain.profile.StoredPrivateKey
import dev.ilgax.crushmobile.transport.ImportedKeyInfo
import dev.ilgax.crushmobile.transport.ImportedKeys
import dev.ilgax.crushmobile.transport.InvalidKeyException
import dev.ilgax.crushmobile.ui.components.Banner
import dev.ilgax.crushmobile.ui.components.BannerKind
import dev.ilgax.crushmobile.ui.components.LoadingState
import dev.ilgax.crushmobile.ui.components.PublicKeyCard
import dev.ilgax.crushmobile.ui.components.GradientButton
import dev.ilgax.crushmobile.ui.components.SettingsGroup
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.ui.theme.crush
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class ConnectionEditViewModel @Inject constructor(
    private val repo: ProfileRepository,
    private val secrets: SecretStore,
    private val appKey: AppKey,
    @ApplicationContext private val ctx: Context,
) : ViewModel() {
    var loaded by mutableStateOf(false); private set
    var id by mutableStateOf<String?>(null); private set
    var name by mutableStateOf("")
    var host by mutableStateOf("")
    var port by mutableStateOf("22")
    var user by mutableStateOf("")
    var auth by mutableStateOf(AuthKind.AppKey)
    var socketPath by mutableStateOf(ConnectionProfile.DEFAULT_SOCKET_PATH)
    var crushCommand by mutableStateOf(ConnectionProfile.DEFAULT_CRUSH_COMMAND)
    var passphrase by mutableStateOf("")
    var keyInfo by mutableStateOf<ImportedKeyInfo?>(null); private set
    var keyName by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var publicKey by mutableStateOf(""); private set
    private var keyBytes: ByteArray? = null
    private var hadKey = false
    private var original: ConnectionProfile? = null

    fun load(profileId: String?) {
        if (loaded) return
        viewModelScope.launch {
            val p = profileId?.let { repo.get(it) }
            original = p
            if (p != null) {
                id = p.id; name = p.name; host = p.host; port = p.port.toString(); user = p.user; auth = p.auth
                socketPath = p.socketPath; crushCommand = p.crushCommand
                hadKey = secrets.loadImportedKey(p.id) != null
            }
            publicKey = runCatching { appKey.publicKeyOpenSsh() }.getOrDefault("")
            loaded = true
        }
    }

    fun import(uri: Uri) {
        viewModelScope.launch {
            error = null
            val bytes = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            if (bytes == null || bytes.size > 64 * 1024) { error = "Could not read that file as a private key."; return@launch }
            keyBytes = bytes
            keyName = uri.lastPathSegment?.substringAfterLast('/')
            inspect()
        }
    }

    fun inspect() {
        val b = keyBytes ?: return
        try {
            keyInfo = ImportedKeys.inspect(b, passphrase.takeIf { it.isNotEmpty() }?.toByteArray())
            error = null
        } catch (e: InvalidKeyException) {
            keyInfo = null
            error = e.message
        }
    }

    val valid: Boolean
        get() = host.isNotBlank() && user.isNotBlank() && port.toIntOrNull()?.let { it in 1..65535 } == true &&
            (auth != AuthKind.ImportedKey || keyInfo != null || (hadKey && keyBytes == null))

    fun save(onSaved: (String) -> Unit) {
        viewModelScope.launch {
            val pid = id ?: UUID.randomUUID().toString()
            val p = (original ?: ConnectionProfile(pid, name, host = host, user = user)).copy(
                id = pid, name = name.ifBlank { "$user@$host" }, host = host.trim(), port = port.toInt(), user = user.trim(),
                auth = auth, socketPath = socketPath.ifBlank { ConnectionProfile.DEFAULT_SOCKET_PATH },
                crushCommand = crushCommand.ifBlank { ConnectionProfile.DEFAULT_CRUSH_COMMAND },
            )
            val kb = keyBytes
            if (auth == AuthKind.ImportedKey && kb != null) {
                secrets.saveImportedKey(pid, StoredPrivateKey(kb, passphrase.takeIf { it.isNotEmpty() }?.toByteArray()))
            } else if (auth != AuthKind.ImportedKey) {
                secrets.deleteImportedKey(pid)
            }
            repo.upsert(p)
            onSaved(pid)
        }
    }

    fun delete(onDeleted: (ConnectionProfile) -> Unit) {
        val p = original ?: return
        onDeleted(p)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionEditScreen(
    profileId: String?,
    onBack: () -> Unit,
    onSaved: (String) -> Unit,
    onDeleted: (ConnectionProfile) -> Unit,
    vm: ConnectionEditViewModel = hiltViewModel(),
) {
    LaunchedEffect(profileId) { vm.load(profileId) }
    val haptics = rememberHaptics()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::import) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(if (profileId == null) "Add SSH server" else "Edit connection") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (profileId != null) IconButton({ vm.delete(onDeleted) }) { Icon(Icons.Filled.Delete, "Delete connection") } },
            )
        },
    ) { padding ->
        if (!vm.loaded) { LoadingState("Loading"); return@Scaffold }
        val field = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsGroup("Server") {
                Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(vm.name, { vm.name = it }, field, label = { Text("Name (optional)") }, singleLine = true)
                    OutlinedTextField(vm.host, { vm.host = it }, field, label = { Text("Host") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(vm.port, { vm.port = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("Port") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        OutlinedTextField(vm.user, { vm.user = it }, Modifier.weight(2f), label = { Text("User") }, singleLine = true)
                    }
                }
            }
            SettingsGroup("Sign in with") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(vm.auth == AuthKind.AppKey, { vm.auth = AuthKind.AppKey }, { Text("App key") })
                        FilterChip(vm.auth == AuthKind.ImportedKey, { vm.auth = AuthKind.ImportedKey }, { Text("Imported key") })
                        FilterChip(vm.auth == AuthKind.Password, { vm.auth = AuthKind.Password }, { Text("Password") })
                    }
                    when (vm.auth) {
                        AuthKind.AppKey -> PublicKeyCard(vm.publicKey)
                        AuthKind.ImportedKey -> {
                            OutlinedButton({ picker.launch(arrayOf("*/*")) }, shape = MaterialTheme.shapes.medium) { Text(if (vm.keyName != null) "Choose another key file" else "Choose private key file") }
                            OutlinedTextField(
                                vm.passphrase, { vm.passphrase = it; vm.inspect() }, Modifier.fillMaxWidth(), label = { Text("Passphrase (if the key has one)") },
                                singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            )
                            vm.keyInfo?.let { Text("${vm.keyName ?: "Key"}: ${it.algorithm}, ${it.fingerprint}", style = CodeStyle.copy(fontSize = 12.sp), color = MaterialTheme.crush.success) }
                        }
                        AuthKind.Password -> Unit
                    }
                }
            }
            vm.error?.let { Banner(it, kind = BannerKind.Error) }
            SettingsGroup("Advanced") {
                Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(vm.socketPath, { vm.socketPath = it }, field, label = { Text("Crush socket path on the server") }, singleLine = true, textStyle = CodeStyle)
                    OutlinedTextField(vm.crushCommand, { vm.crushCommand = it }, field, label = { Text("Crush command") }, singleLine = true, textStyle = CodeStyle)
                }
            }
            GradientButton("Save and connect", { haptics.confirm(); vm.save(onSaved) }, Modifier.fillMaxWidth(), enabled = vm.valid)
        }
    }
}
