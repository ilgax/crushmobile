package dev.ilgax.crushmobile.feature.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import dev.ilgax.crushmobile.domain.profile.FolderLabels
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import dev.ilgax.crushmobile.domain.chat.SessionFiles
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.domain.connection.ConnectionFailure
import dev.ilgax.crushmobile.domain.connection.ConnectionState
import dev.ilgax.crushmobile.ui.theme.crush
import dev.ilgax.crushmobile.feature.chat.ChatScreen
import dev.ilgax.crushmobile.feature.terminal.TerminalScreen
import dev.ilgax.crushmobile.ui.components.EmptyState
import dev.ilgax.crushmobile.ui.components.ErrorState
import dev.ilgax.crushmobile.ui.components.LoadingState
import dev.ilgax.crushmobile.ui.theme.MonoLabel
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** Chat / terminal area with the navigation drawer (D27). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: AppViewModel) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val details = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val profile by vm.selectedProfile.collectAsStateWithLifecycle()
    val connState by vm.connectionState.collectAsStateWithLifecycle()
    val workspace by vm.workspace.collectAsStateWithLifecycle()
    val chat by vm.chat.collectAsStateWithLifecycle()
    val sessionId by vm.sessionId.collectAsStateWithLifecycle()
    val tab by vm.tab.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val offline by vm.offlineView.collectAsStateWithLifecycle()

    val pendingFolder by vm.pendingFolder.collectAsStateWithLifecycle()
    pendingFolder?.let { f ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = vm::cancelCreateFolder,
            title = { Text("Create ${f.absolute}?") },
            shape = MaterialTheme.shapes.extraLarge,
            confirmButton = { androidx.compose.material3.TextButton(vm::confirmCreateFolder) { Text("Create") } },
            dismissButton = { androidx.compose.material3.TextButton(vm::cancelCreateFolder) { Text("Cancel") } },
        )
    }

    // The files the session changed (D53): the sheet opens from the session menu and from the pill above the composer.
    var showFiles by remember { mutableStateOf(false) }
    val chatState = chat?.state?.collectAsStateWithLifecycle()?.value
    val changedFiles = remember(chatState?.files) { SessionFiles.changed(chatState?.files.orEmpty()) }
    if (showFiles && chat != null) dev.ilgax.crushmobile.feature.chat.ChangedFilesSheet(
        changedFiles, (workspace as? WorkspaceUi.Open)?.session?.path, onDismiss = { showFiles = false },
    )

    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    BackHandler(enabled = details.isOpen) { scope.launch { details.close() } }

    val openWs = (workspace as? WorkspaceUi.Open)?.session
    val hasDetails = openWs != null && sessionId != null && chat != null && connState is ConnectionState.Connected
    // The details drawer (D73) is the left drawer mirrored: a right-to-left layout around it, content and sheet put back to left-to-right.
    val ltr = androidx.compose.ui.unit.LayoutDirection.Ltr
    val detailsTitle = openWs?.sessions?.collectAsStateWithLifecycle()?.value?.firstOrNull { it.id == sessionId }?.title?.ifBlank { null } ?: "New session"
    val workspaceDetails = openWs?.details?.collectAsStateWithLifecycle()?.value

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = { AppDrawer(vm, drawerOpen = drawer.currentValue != DrawerValue.Closed || drawer.targetValue != DrawerValue.Closed, closeDrawer = { scope.launch { drawer.close() } }) },
    ) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl) {
        ModalNavigationDrawer(
            drawerState = details,
            // Swiping from the right edge only where it cannot clash with the terminal's own gestures.
            gesturesEnabled = hasDetails && tab == Tab.Chat || details.isOpen,
            drawerContent = {
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides ltr) {
                    if (openWs != null && sessionId != null) {
                        val folder = FolderLabels.of((profile?.recentWorkspaces.orEmpty() + openWs.path).distinct())[openWs.path] ?: openWs.path
                        SessionDetailsDrawer(
                            openWs, sessionId!!, detailsTitle, folder, chatState,
                            open = details.currentValue != DrawerValue.Closed || details.targetValue != DrawerValue.Closed,
                            onSettings = { vm.openSessionSettings(sessionId!!) }, onFiles = { scope.launch { details.close() }; showFiles = true },
                            onRefreshModel = { scope.launch { chat?.refreshModel() } },
                            close = { scope.launch { details.close() } },
                        )
                    }
                }
            },
        ) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides ltr) {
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
                        // D59: a dot when another session of this folder needs you (yellow) or has news (blue).
                        val other = (ws as? WorkspaceUi.Open)?.session?.status?.collectAsStateWithLifecycle()?.value?.others
                        IconButton({ scope.launch { drawer.open() } }) {
                            Box {
                                Icon(Icons.Filled.Menu, "Open menu")
                                if (other != null) SessionDotView(other, Modifier.align(Alignment.TopEnd), size = 8.dp)
                            }
                        }
                    },
                    title = {
                        // D49: the session's title (live, so auto-titles and renames show at once), then folder and connection.
                        Column {
                            if (ws != null) {
                                val folder = FolderLabels.of((profile?.recentWorkspaces.orEmpty() + ws.path).distinct())[ws.path] ?: ws.path
                                Text(sessionTitle ?: "New session", style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                // D73: "folder · branch · connection" as the TUI header, then the LSP diagnostics in red when there are any.
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        listOfNotNull(folder, workspaceDetails?.gitBranch?.ifEmpty { null }, profile?.name).joinToString(" \u00b7 "),
                                        Modifier.weight(1f, fill = false),
                                        style = MonoLabel.copy(letterSpacing = 0.sp, fontSize = 11.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    val lspErrors = workspaceDetails?.lspErrorCount ?: 0
                                    if (lspErrors > 0) Text(
                                        " \u00b7 E$lspErrors", style = MonoLabel.copy(letterSpacing = 0.sp, fontSize = 11.sp), color = MaterialTheme.colorScheme.error, maxLines = 1,
                                    )
                                }
                            } else {
                                Text(profile?.name ?: "Crush", style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    },
                    actions = {
                        if (profile != null && connState is ConnectionState.Connected) {
                            ModeSwitch(tab, vm::selectTab)
                        }
                        val open = ws as? WorkspaceUi.Open
                        if (open != null && sessionId != null) {
                            val (percent, estimated) = rememberContextPercent(open.session, sessionId!!, chatState)
                            SessionMenuButton(percent, estimated, onClick = { scope.launch { details.open() } })
                        }
                    },
                )
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                when {
                    profiles.isEmpty() -> EmptyState(
                        null, "No connections",
                        primaryLabel = "Add SSH server", onPrimary = { vm.navigate(Screen.EditConnection(null)) },
                        secondaryLabel = "Set up Termux on this device", onSecondary = { vm.navigate(Screen.TermuxSetup) },
                    )
                    profile == null -> EmptyState(
                        Icons.Filled.Menu, "No connection",
                        primaryLabel = "Open menu", onPrimary = { scope.launch { drawer.open() } },
                    )
                    else -> when (val cs = connState) {
                        is ConnectionState.Connecting -> offline?.takeIf { it.state != null }?.let { SnapshotChat(vm, it) } ?: LoadingState(notice ?: cs.step)
                        ConnectionState.Disconnected -> if (notice != null) LoadingState(notice!!) else EmptyState(
                            Icons.Filled.Settings, profile!!.name, "Not connected",
                            primaryLabel = "Connect", onPrimary = { vm.connect(profile!!.id) },
                        )
                        is ConnectionState.Failed -> {
                            val saved = offline?.takeIf { it.state != null }
                            val f = cs.failure
                            if (saved != null && (f is ConnectionFailure.Network || f is ConnectionFailure.ServerUnreachable)) {
                                SnapshotChat(vm, saved) {
                                    dev.ilgax.crushmobile.ui.components.Banner(
                                        f.title, Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                        kind = dev.ilgax.crushmobile.ui.components.BannerKind.Error,
                                        actionLabel = "Retry", onAction = { vm.connect(profile!!.id) },
                                    )
                                }
                            } else FailureView(vm, profile!!.id, f, profile!!.kind == dev.ilgax.crushmobile.domain.profile.ProfileKind.LocalTermux)
                        }
                        is ConnectionState.Connected -> when (tab) {
                            Tab.Terminal -> vm.liveConnections.collectAsStateWithLifecycle().value[profile!!.id]?.let { conn ->
                                key(profile!!.id, workspace?.path) { TerminalScreen(conn, workspace?.path) }
                            }
                            Tab.Chat -> ConnectedChat(vm, cs, workspace, chat, sessionId, changedFiles.size) { showFiles = true }
                        }
                    }
                }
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
            f.title, f.detail,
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
    changedFiles: Int,
    onOpenFiles: () -> Unit,
) {
    val sessionLoading by vm.sessionLoading.collectAsStateWithLifecycle()
    val hyperSignIn by vm.hyperSignIn.collectAsStateWithLifecycle()
    val accountSignIn by vm.providerSignIn.collectAsStateWithLifecycle()
    accountSignIn?.let { dev.ilgax.crushmobile.feature.chat.ProviderSignInSheet(it, onClose = vm::closeProviderSignIn) }
    val offline by vm.offlineView.collectAsStateWithLifecycle()
    val online by vm.online.collectAsStateWithLifecycle()
    val reconnecting by vm.reconnecting.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        LinkChip(online, reconnecting, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        val update = vm.selectedConnection.collectAsStateWithLifecycle().value?.termuxUpdate?.collectAsStateWithLifecycle()?.value
        update?.let { u ->
            val text = when {
                u.working != null -> u.working!! + (u.progress?.let { " (${(it * 100).toInt()}%)" } ?: "")
                u.error != null -> u.error!!
                else -> "Crush ${u.pinned} is available for Termux (now ${u.current})"
            }
            dev.ilgax.crushmobile.ui.components.Banner(
                text, Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                kind = if (u.error != null) dev.ilgax.crushmobile.ui.components.BannerKind.Error else dev.ilgax.crushmobile.ui.components.BannerKind.Info,
                actionLabel = if (u.working == null) (if (u.error != null) "Retry" else "Update") else null,
                onAction = vm::updateTermuxCrush,
            )
        }
        cs.versionWarning?.let {
            dev.ilgax.crushmobile.ui.components.Banner(
                it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), kind = dev.ilgax.crushmobile.ui.components.BannerKind.Warning,
            )
        }
        (workspace as? WorkspaceUi.Open)?.let { UpdateBanner(it.session); ReAuthBanner(it.session, vm::startReSignIn) }
        when (workspace) {
            null -> WorkspaceChooser(vm)
            is WorkspaceUi.Opening ->
                offline?.takeIf { it.state != null && it.workspace == workspace.path }?.let { SnapshotChat(vm, it) } ?: LoadingState("Opening ${workspace.path}")
            is WorkspaceUi.Failed -> ErrorState(
                "Could not open the folder", workspace.message, onPrimary = { vm.openWorkspace(workspace.path) },
                secondaryLabel = "Choose another folder", onSecondary = vm::closeWorkspace,
            )
            is WorkspaceUi.Open -> when {
                sessionLoading ->
                    offline?.takeIf { it.state != null && it.sessionId == sessionId }?.let { SnapshotChat(vm, it) } ?: LoadingState("Loading the session")
                chat == null -> EmptyState(
                    Icons.Filled.Add, "No sessions",
                    primaryLabel = "New session", onPrimary = vm::newSession,
                )
                else -> ChatScreen(
                    chat = chat, workspace = workspace.session, changedFiles = changedFiles, onOpenFiles = onOpenFiles,
                    onOpenTerminal = { vm.selectTab(Tab.Terminal) }, onRetryAgent = vm::retryAgent,
                    hyperSignIn = hyperSignIn, onUsePrism = vm::startHyperSignIn, onCloseSignIn = vm::closeHyperSignIn,
                    onNewSession = vm::newSession, onSessionSettings = { sessionId?.let(vm::openSessionSettings) },
                    onInitialize = vm::initializeProject, onSignIn = vm::startProviderSignIn,
                )
            }
        }
        (workspace as? WorkspaceUi.Open)?.let {
            dev.ilgax.crushmobile.feature.chat.CredentialHost(it.session)
            InitProjectDialog(it.session, onYes = vm::initializeProject, onNo = vm::skipInitialize)
        }
    }
}

/** The saved copy of a session, read-only (D58); prompts typed on it go to the outbox. */
@Composable
private fun SnapshotChat(vm: AppViewModel, view: OfflineView, top: @Composable () -> Unit = {}) {
    val all by vm.outboxItems.collectAsStateWithLifecycle()
    val mine = remember(all, view) { all.filter { it.connectionId == view.profileId && it.workspace == view.workspace && it.sessionId == view.sessionId } }
    val drafts = remember(view.profileId, view.workspace, view.sessionId) { vm.draftsFor(view) }
    dev.ilgax.crushmobile.feature.chat.OfflineChat(
        view.state!!, mine, drafts, view.workspace, { t, a -> vm.sendOffline(view, t, a) }, vm::cancelOutbox, vm::retryOutbox, top,
    )
}

/** "offline" while the device has no network, a pulsing "reconnecting" while the event stream is being re-established (D58). */
@Composable
internal fun LinkChip(online: Boolean, reconnecting: Boolean, modifier: Modifier = Modifier) {
    when {
        !online -> dev.ilgax.crushmobile.ui.components.StatusChip("offline", MaterialTheme.colorScheme.outline, modifier)
        reconnecting -> dev.ilgax.crushmobile.ui.components.StatusChip("reconnecting", MaterialTheme.crush.warning, modifier, pulsing = true)
    }
}

/** Label of a Chat/Terminal segment: selection shows by colour only (D38), so no tick and no icon slot. */
@Composable
private fun SegmentLabel(text: String) {
    Text(text, maxLines = 1, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
}
