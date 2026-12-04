package dev.ilgax.crushmobile.feature.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.domain.connection.ConnectionFailure
import dev.ilgax.crushmobile.domain.connection.ConnectionState
import dev.ilgax.crushmobile.feature.chat.ChatScreen
import dev.ilgax.crushmobile.feature.terminal.TerminalScreen
import dev.ilgax.crushmobile.ui.components.EmptyState
import dev.ilgax.crushmobile.ui.components.ErrorState
import dev.ilgax.crushmobile.ui.components.LoadingState
import kotlinx.coroutines.launch

/** Chat / terminal area with the navigation drawer (D27). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: AppViewModel) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val profile by vm.selectedProfile.collectAsStateWithLifecycle()
    val connState by vm.connectionState.collectAsStateWithLifecycle()
    val workspace by vm.workspace.collectAsStateWithLifecycle()
    val chat by vm.chat.collectAsStateWithLifecycle()
    val sessionId by vm.sessionId.collectAsStateWithLifecycle()
    val tab by vm.tab.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()

    val pendingFolder by vm.pendingFolder.collectAsStateWithLifecycle()
    pendingFolder?.let { f ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = vm::cancelCreateFolder,
            title = { Text("Create folder?") },
            text = { Text("Create ${f.absolute} on ${f.serverName}?") },
            confirmButton = { androidx.compose.material3.TextButton(vm::confirmCreateFolder) { Text("Create") } },
            dismissButton = { androidx.compose.material3.TextButton(vm::cancelCreateFolder) { Text("Cancel") } },
        )
    }

    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = { AppDrawer(vm, closeDrawer = { scope.launch { drawer.close() } }) },
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            // The chat composer handles the navigation bar and keyboard insets itself.
            contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0),
            topBar = {
                val ws = workspace
                val sessionTitle = (ws as? WorkspaceUi.Open)?.session?.sessions?.collectAsStateWithLifecycle()?.value
                    ?.firstOrNull { it.id == sessionId }?.title?.ifBlank { null }
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    navigationIcon = {
                        IconButton({ scope.launch { drawer.open() } }) { Icon(Icons.Filled.Menu, "Open menu") }
                    },
                    title = {
                        Column {
                            Text(
                                when {
                                    ws != null -> ws.path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
                                    profile != null -> profile!!.name
                                    else -> "Crush"
                                },
                                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            val sub = listOfNotNull(profile?.name.takeIf { ws != null }, sessionTitle).joinToString(" · ")
                            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    actions = {
                        if (profile != null && connState is ConnectionState.Connected) {
                            SingleChoiceSegmentedButtonRow(Modifier.padding(end = 12.dp).width(168.dp)) {
                                SegmentedButton(tab == Tab.Chat, { vm.selectTab(Tab.Chat) }, SegmentedButtonDefaults.itemShape(0, 2), icon = {}, label = { SegmentLabel("Chat") })
                                SegmentedButton(tab == Tab.Terminal, { vm.selectTab(Tab.Terminal) }, SegmentedButtonDefaults.itemShape(1, 2), icon = {}, label = { SegmentLabel("Terminal") })
                            }
                        }
                    },
                )
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                when {
                    profiles.isEmpty() -> EmptyState(
                        Icons.Filled.Add, "Connect Crush to a machine",
                        "Add an SSH server that runs Crush, or set up Crush inside Termux on this phone.",
                        primaryLabel = "Add SSH server", onPrimary = { vm.navigate(Screen.EditConnection(null)) },
                        secondaryLabel = "Set up Termux on this phone", onSecondary = { vm.navigate(Screen.TermuxSetup) },
                    )
                    profile == null -> EmptyState(
                        Icons.Filled.Menu, "Pick a connection", "Open the menu and choose where Crush runs.",
                        primaryLabel = "Open menu", onPrimary = { scope.launch { drawer.open() } },
                    )
                    else -> when (val cs = connState) {
                        is ConnectionState.Connecting -> LoadingState(notice ?: cs.step)
                        ConnectionState.Disconnected -> if (notice != null) LoadingState(notice!!) else EmptyState(
                            Icons.Filled.Settings, profile!!.name, "Not connected.",
                            primaryLabel = "Connect", onPrimary = { vm.connect(profile!!.id) },
                        )
                        is ConnectionState.Failed -> FailureView(vm, profile!!.id, cs.failure, profile!!.kind == dev.ilgax.crushmobile.domain.profile.ProfileKind.LocalTermux)
                        is ConnectionState.Connected -> when (tab) {
                            Tab.Terminal -> vm.liveConnections.collectAsStateWithLifecycle().value[profile!!.id]?.let { conn ->
                                key(profile!!.id, workspace?.path) { TerminalScreen(conn, workspace?.path) }
                            }
                            Tab.Chat -> ConnectedChat(vm, cs, workspace, chat, sessionId)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FailureView(vm: AppViewModel, profileId: String, f: ConnectionFailure, isTermux: Boolean) {
    when (f) {
        is ConnectionFailure.HostKeyChanged -> ErrorState(
            f.title, f.detail, primaryLabel = "Forget old key and reconnect", onPrimary = { vm.forgetHostKeyAndRetry(f) },
            secondaryLabel = "Back", onSecondary = { vm.disconnect(profileId) },
        )
        is ConnectionFailure.AuthFailed -> ErrorState(
            f.title, f.detail + "\n\nIf this server should accept the app's key, add its public key to ~/.ssh/authorized_keys " +
                "(Settings shows it).",
            onPrimary = { vm.connect(profileId) }, secondaryLabel = "Open settings", onSecondary = { vm.navigate(Screen.Settings) },
        )
        else -> ErrorState(
            f.title, f.detail, onPrimary = { vm.connect(profileId) },
            secondaryLabel = if (isTermux) "Repair Termux setup" else "Edit connection",
            onSecondary = { vm.navigate(if (isTermux) Screen.TermuxSetup else Screen.EditConnection(profileId)) },
        )
    }
}

@Composable
private fun ConnectedChat(
    vm: AppViewModel,
    cs: ConnectionState.Connected,
    workspace: WorkspaceUi?,
    chat: dev.ilgax.crushmobile.domain.chat.ChatController?,
    sessionId: String?,
) {
    val sessionLoading by vm.sessionLoading.collectAsStateWithLifecycle()
    val hyperSignIn by vm.hyperSignIn.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        cs.versionWarning?.let {
            dev.ilgax.crushmobile.ui.components.Banner(
                it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), kind = dev.ilgax.crushmobile.ui.components.BannerKind.Warning,
            )
        }
        when (workspace) {
            null -> WorkspaceChooser(vm)
            is WorkspaceUi.Opening -> LoadingState("Opening ${workspace.path}")
            is WorkspaceUi.Failed -> ErrorState(
                "Could not open the folder", workspace.message, onPrimary = { vm.openWorkspace(workspace.path) },
                secondaryLabel = "Choose another folder", onSecondary = vm::closeWorkspace,
            )
            is WorkspaceUi.Open -> when {
                sessionLoading -> LoadingState("Loading the session")
                chat == null -> EmptyState(
                    Icons.Filled.Add, "No session yet", "Start one to talk to Crush about this folder.",
                    primaryLabel = "New session", onPrimary = vm::newSession,
                )
                else -> ChatScreen(
                    chat = chat, workspace = workspace.session,
                    onOpenTerminal = { vm.selectTab(Tab.Terminal) }, onRetryAgent = vm::retryAgent,
                    hyperSignIn = hyperSignIn, onUsePrism = vm::startHyperSignIn, onCloseSignIn = vm::closeHyperSignIn,
                )
            }
        }
    }
}

/** Label of a Chat/Terminal segment: selection shows by colour only (D38), so no tick and no icon slot. */
@Composable
private fun SegmentLabel(text: String) {
    Text(text, maxLines = 1, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
}
