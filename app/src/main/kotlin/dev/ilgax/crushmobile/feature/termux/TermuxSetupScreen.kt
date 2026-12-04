package dev.ilgax.crushmobile.feature.termux

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.ProfileRepository
import dev.ilgax.crushmobile.domain.termux.OnboardingState
import dev.ilgax.crushmobile.domain.termux.OnboardingStep
import dev.ilgax.crushmobile.domain.termux.StepStatus
import dev.ilgax.crushmobile.domain.termux.TermuxProvisioner
import dev.ilgax.crushmobile.domain.termux.TermuxScripts
import dev.ilgax.crushmobile.session.Connections
import dev.ilgax.crushmobile.session.TermuxRunCommand
import dev.ilgax.crushmobile.session.TermuxStatus
import dev.ilgax.crushmobile.transport.KnownHostsStore
import dev.ilgax.crushmobile.ui.components.Banner
import dev.ilgax.crushmobile.ui.components.BannerKind
import dev.ilgax.crushmobile.ui.components.SectionLabel
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import dev.ilgax.crushmobile.ui.theme.crush
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TermuxSetupViewModel @Inject constructor(
    private val runner: TermuxRunCommand,
    private val appKey: AppKey,
    private val knownHosts: KnownHostsStore,
    private val repo: ProfileRepository,
    private val connections: Connections,
) : ViewModel() {
    private val _status = MutableStateFlow(runner.status())
    val status: StateFlow<TermuxStatus> = _status.asStateFlow()
    private val _onboarding = MutableStateFlow(OnboardingState())
    val onboarding: StateFlow<OnboardingState> = _onboarding.asStateFlow()
    private var job: Job? = null

    fun refresh() { _status.value = runner.status() }

    fun start(onReady: (ConnectionProfile) -> Unit) {
        if (job?.isActive == true) return
        val provisioner = TermuxProvisioner(runner, appKey, knownHosts, connectCheck = { p ->
            repo.upsert(p)
            connections.connectionFor(p).connect()
        })
        job = viewModelScope.launch {
            val collect = launch { provisioner.state.collect { _onboarding.value = it } }
            val profile = provisioner.run()
            collect.cancel()
            _onboarding.value = provisioner.state.value
            if (profile != null) onReady(profile)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TermuxSetupScreen(onBack: () -> Unit, onReady: (ConnectionProfile) -> Unit, vm: TermuxSetupViewModel = hiltViewModel()) {
    val status by vm.status.collectAsStateWithLifecycle()
    val onboarding by vm.onboarding.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.refresh() }
    // The user leaves for Termux to edit its properties: re-check on return.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) vm.refresh() }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { TopAppBar(title = { Text("Set up Termux") }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Crush runs inside Termux on this phone. The app installs OpenSSH and Crush ${TermuxScripts.CRUSH_VERSION} there, " +
                    "starts them, and connects over a private SSH link on 127.0.0.1.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SectionLabel("Before you start")
            Check(status.installed, "Termux is installed" + (status.versionName?.let { " ($it)" } ?: ""), "Install Termux from F-Droid or GitHub first.")
            if (status.fromPlayStore) Banner("This Termux comes from Google Play, which is outdated and unsupported. Install the F-Droid or GitHub build.", kind = BannerKind.Warning)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("In Termux, allow other apps to run commands, then open the app once:", style = MaterialTheme.typography.bodyMedium)
                Text(TermuxScripts.ALLOW_EXTERNAL_APPS_COMMAND, style = CodeStyle)
                OutlinedButton({ clipboard.setText(AnnotatedString(TermuxScripts.ALLOW_EXTERNAL_APPS_COMMAND)) }) { Text("Copy command") }
            }
            Check(status.permissionGranted, "This app may run Termux commands", "Grant the Termux permission.")
            if (!status.permissionGranted) OutlinedButton({ permission.launch(TermuxRunCommand.PERMISSION) }) { Text("Grant permission") }

            SectionLabel("Setup")
            OnboardingStep.entries.forEach { step ->
                StepRow(step, onboarding.steps.getValue(step))
            }
            if (onboarding.failed) Banner("Setup stopped. Fix the problem above and run it again; finished steps are skipped quickly.", kind = BannerKind.Error)
            if (onboarding.done) Banner("Crush is running in Termux and connected.", kind = BannerKind.Info)
            Button(
                { vm.start(onReady) }, Modifier.fillMaxWidth(),
                enabled = status.installed && status.permissionGranted && !onboarding.running,
            ) { Text(if (onboarding.failed) "Try again" else if (onboarding.done) "Run again" else "Install and connect") }
        }
    }
}

@Composable
private fun Check(ok: Boolean, text: String, hint: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Filled.Check else Icons.Filled.Close, null, Modifier.size(18.dp), tint = if (ok) MaterialTheme.crush.success else MaterialTheme.colorScheme.error)
        Spacer(Modifier.width(10.dp))
        Text(if (ok) text else hint, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StepRow(step: OnboardingStep, status: StepStatus) {
    var showLog by remember { mutableStateOf(false) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (status) {
                StepStatus.Pending -> Spacer(Modifier.size(18.dp))
                StepStatus.Running -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                is StepStatus.Done, is StepStatus.Skipped -> Icon(Icons.Filled.Check, null, Modifier.size(18.dp), tint = MaterialTheme.crush.success)
                is StepStatus.Failed -> Icon(Icons.Filled.Close, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(step.title, style = MaterialTheme.typography.bodyMedium)
                val detail = when (status) {
                    is StepStatus.Done -> status.detail
                    is StepStatus.Skipped -> status.reason
                    is StepStatus.Failed -> status.message
                    else -> null
                }
                detail?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = if (status is StepStatus.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (status is StepStatus.Failed && status.log.isNotBlank()) {
                androidx.compose.material3.TextButton({ showLog = !showLog }) { Text(if (showLog) "Hide log" else "Log") }
            }
        }
        if (showLog && status is StepStatus.Failed) Text(status.log, Modifier.padding(start = 28.dp, top = 4.dp), style = CodeStyle)
    }
}
