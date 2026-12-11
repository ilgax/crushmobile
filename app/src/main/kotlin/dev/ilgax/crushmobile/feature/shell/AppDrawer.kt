package dev.ilgax.crushmobile.feature.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.api.model.Session
import dev.ilgax.crushmobile.domain.connection.ConnectionState
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.FolderLabels
import dev.ilgax.crushmobile.domain.profile.ProfileKind
import dev.ilgax.crushmobile.ui.components.CrushWordmark
import dev.ilgax.crushmobile.ui.components.GroupDivider
import dev.ilgax.crushmobile.ui.components.GroupHeader
import dev.ilgax.crushmobile.ui.components.SettingsGroup
import dev.ilgax.crushmobile.ui.components.StatusChip
import dev.ilgax.crushmobile.ui.components.StripeDivider
import dev.ilgax.crushmobile.ui.components.StatusDot
import dev.ilgax.crushmobile.ui.components.pulse
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import dev.ilgax.crushmobile.ui.theme.MonoLabel
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.filled.Phone
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.ui.theme.crush

/** Connections -> workspaces -> sessions, new session and settings (D27). */
@Composable
fun AppDrawer(vm: AppViewModel, drawerOpen: Boolean, closeDrawer: () -> Unit) {
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val selected by vm.selectedProfileId.collectAsStateWithLifecycle()
    val live by vm.liveConnections.collectAsStateWithLifecycle()
    val workspace by vm.workspace.collectAsStateWithLifecycle()
    val sessionId by vm.sessionId.collectAsStateWithLifecycle()
    var openFolderDialog by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ConnectionProfile?>(null) }
    var connectOffer by remember { mutableStateOf<ConnectionProfile?>(null) }
    // Long-press multi-select of sessions (D50): the ids picked, and the confirmation / failure dialogs.
    var picked by remember { mutableStateOf(setOf<String>()) }
    var confirmMany by remember { mutableStateOf(false) }
    var failures by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(workspace?.path) { picked = emptySet() }
    androidx.activity.compose.BackHandler(enabled = picked.isNotEmpty()) { picked = emptySet() }
    val haptics = rememberHaptics()

    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxSize()) {
            if (picked.isEmpty()) Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 14.dp)) {
                CrushWordmark(compact = true)
                Text("MOBILE CLIENT", Modifier.padding(top = 2.dp), style = MonoLabel, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(top = 20.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ picked = emptySet() }) { Icon(Icons.Filled.Close, "Exit selection") }
                Text("${picked.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton({ confirmMany = true }) { Icon(Icons.Filled.Delete, "Delete selected sessions", tint = MaterialTheme.colorScheme.error) }
            }
            if (picked.isNotEmpty()) StripeDivider(Modifier.padding(horizontal = 20.dp))
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f)) {
                item { GroupHeader("Connections", Modifier.padding(horizontal = 4.dp)) }
                if (profiles.isEmpty()) {
                    item {
                        Text(
                            "No connections", Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(profiles, key = { it.id }) { p ->
                    val conn = live[p.id]
                    val state = conn?.state?.collectAsStateWithLifecycle()?.value ?: ConnectionState.Disconnected
                    val online by vm.online.collectAsStateWithLifecycle()
                    val reconnecting = conn?.reconnecting?.collectAsStateWithLifecycle()?.value ?: false
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer)) {
                    ConnectionRow(
                        p, state, selected = p.id == selected, online = online, reconnecting = reconnecting,
                        onClick = { vm.selectProfile(p.id); closeDrawer() },
                        onEdit = { vm.navigate(Screen.EditConnection(p.id)); closeDrawer() },
                        onTermuxSetup = { vm.navigate(Screen.TermuxSetup); closeDrawer() },
                        onDisconnect = { vm.disconnect(p.id) },
                        onDelete = { deleting = p },
                        onCrushSettings = { if (state is ConnectionState.Connected) { vm.openCrushSettings(p.id); closeDrawer() } else connectOffer = p },
                    )
                    }
                    AnimatedVisibility(p.id == selected && state is ConnectionState.Connected) {
                        Column {
                            WorkspaceList(
                                p, workspace, vm, closeDrawer, onOpenFolder = { openFolderDialog = true },
                            )
                            val open = workspace as? WorkspaceUi.Open
                            if (open != null) SessionList(open, sessionId, vm, drawerOpen, closeDrawer, picked) { picked = it }
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(8.dp))
                    DrawerAction("Add SSH server", Icons.Filled.Add) { vm.navigate(Screen.EditConnection(null)); closeDrawer() }
                    if (profiles.none { it.kind == ProfileKind.LocalTermux }) {
                        DrawerAction("Set up Termux on this device", Icons.Filled.Add) { vm.navigate(Screen.TermuxSetup); closeDrawer() }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            DrawerAction("Settings", Icons.Filled.Settings) { vm.navigate(Screen.Settings); closeDrawer() }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (openFolderDialog) {
        OpenFolderDialog(initial = vm.defaultFolder.value, onDismiss = { openFolderDialog = false }, onOpen = { vm.openWorkspace(it); openFolderDialog = false; closeDrawer() })
    }
    if (confirmMany) AlertDialog(
        onDismissRequest = { confirmMany = false }, title = { Text("Delete ${picked.size} sessions?") },
        text = { Text("Can't be undone.") },
        confirmButton = {
            TextButton({
                haptics.confirm()
                confirmMany = false
                val ids = picked.toList(); picked = emptySet()
                vm.deleteSessions(ids) { failures = it }
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton({ confirmMany = false }) { Text("Cancel") } },
    )
    if (failures.isNotEmpty()) AlertDialog(
        onDismissRequest = { failures = emptyList() }, title = { Text("Some sessions were not deleted") },
        text = { Text(failures.joinToString("\n")) },
        confirmButton = { TextButton({ failures = emptyList() }) { Text("OK") } },
    )
    connectOffer?.let { p ->
        AlertDialog(
            onDismissRequest = { connectOffer = null },
            title = { Text("Connect to ${p.name}?") },
            confirmButton = { TextButton({ connectOffer = null; vm.openCrushSettings(p.id); closeDrawer() }) { Text("Connect") } },
            dismissButton = { TextButton({ connectOffer = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete connection ${p.name}?") },
            text = { Text("Can't be undone.") },
            confirmButton = { TextButton({ haptics.confirm(); vm.deleteProfile(p); deleting = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun DrawerAction(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun ConnectionRow(
    p: ConnectionProfile,
    state: ConnectionState,
    selected: Boolean,
    online: Boolean,
    reconnecting: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onTermuxSetup: () -> Unit,
    onDisconnect: () -> Unit,
    onDelete: () -> Unit,
    onCrushSettings: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val (label, color) = when (state) {
        is ConnectionState.Connected -> when {
            !online -> "offline" to MaterialTheme.colorScheme.outline
            reconnecting -> "reconnecting" to MaterialTheme.crush.warning
            else -> "connected" to MaterialTheme.crush.success
        }
        is ConnectionState.Connecting -> "connecting" to MaterialTheme.crush.warning
        is ConnectionState.Failed -> "offline" to MaterialTheme.colorScheme.error
        ConnectionState.Disconnected -> "offline" to MaterialTheme.colorScheme.outline
    }
    Row(
        Modifier.fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f) else Color.Transparent)
            .clickable(onClick = onClick).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (p.kind == ProfileKind.LocalTermux) Icons.Filled.Phone else dev.ilgax.crushmobile.feature.chat.ChatIcons.Server, null, Modifier.size(24.dp),
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (p.kind == ProfileKind.LocalTermux) "Termux on this device" else "${p.user}@${p.host}" + if (p.port != 22) ":${p.port}" else "",
                style = MonoLabel.copy(letterSpacing = 0.sp, fontSize = 11.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            StatusChip(label, color, Modifier.padding(top = 4.dp), pulsing = state is ConnectionState.Connecting || (state is ConnectionState.Connected && online && reconnecting))
        }
        IconButton(onClick = { menu = true }) {
            Icon(Icons.Filled.MoreVert, "More")
            DropdownMenu(menu, { menu = false }) {
                if (p.kind == ProfileKind.LocalTermux) DropdownMenuItem({ Text("Termux setup") }, { menu = false; onTermuxSetup() })
                DropdownMenuItem({ Text("Crush settings") }, { menu = false; onCrushSettings() })
                DropdownMenuItem({ Text("Edit") }, { menu = false; onEdit() })
                if (state is ConnectionState.Connected) DropdownMenuItem({ Text("Disconnect") }, { menu = false; onDisconnect() })
                DropdownMenuItem({ Text("Delete", color = MaterialTheme.colorScheme.error) }, { menu = false; onDelete() })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkspaceList(p: ConnectionProfile, workspace: WorkspaceUi?, vm: AppViewModel, closeDrawer: () -> Unit, onOpenFolder: () -> Unit) {
    val recents = vm.profiles.collectAsStateWithLifecycle().value.firstOrNull { it.id == p.id }?.recentWorkspaces.orEmpty()
    SettingsGroup("Folders", Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        val labels = remember(recents) { FolderLabels.of(recents) }
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        val current = workspace?.path
        if (current != null) {
            var menu by remember { mutableStateOf(false) }
            var switch by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .combinedClickable(onClick = {}, onLongClick = { menu = true })
                    .padding(start = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    Text(
                        labels[current] ?: current, Modifier.padding(vertical = 12.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Project settings") }, { menu = false; vm.openProjectSettings(current); closeDrawer() })
                        DropdownMenuItem({ Text("Copy path") }, { menu = false; clipboard.setText(androidx.compose.ui.text.AnnotatedString(current)) })
                    }
                }
                IconButton({ switch = true }, Modifier.size(36.dp)) {
                    Icon(Icons.Filled.KeyboardArrowDown, "Change folder", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
                    DropdownMenu(switch, { switch = false }) {
                        recents.forEach { path ->
                            DropdownMenuItem(
                                { Text(labels[path] ?: path, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                { switch = false; vm.openWorkspace(path); closeDrawer() },
                                trailingIcon = if (path == current) ({ Icon(Icons.Filled.Check, null) }) else null,
                            )
                        }
                        if (recents.isNotEmpty()) HorizontalDivider()
                        DropdownMenuItem({ Text("Open folder…") }, { switch = false; onOpenFolder() })
                    }
                }
            }
        } else {
                TextButton(onOpenFolder, Modifier.padding(horizontal = 4.dp)) { Text("Open folder…") }
        }
    }
}

@Composable
private fun SessionList(open: WorkspaceUi.Open, selectedId: String?, vm: AppViewModel, drawerOpen: Boolean, closeDrawer: () -> Unit, picked: Set<String>, setPicked: (Set<String>) -> Unit) {
    val sessions by open.session.sessions.collectAsStateWithLifecycle()
    val status by open.session.status.collectAsStateWithLifecycle()
    // Prompts and busy flags of other sessions are not pushed (D59): look again while the drawer is open.
    LaunchedEffect(open.session, drawerOpen) {
        while (drawerOpen) {
            runCatching { open.session.refreshSessions() }
            kotlinx.coroutines.delay(5_000)
        }
    }
    SettingsGroup("Sessions", Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        var confirm by remember { mutableStateOf<Session?>(null) }
        // Filter by title, fuzzy like Crush's session picker (D54).
        var query by rememberSaveable { mutableStateOf("") }
        // Not focusable until tapped, so opening the drawer does not move focus here and pop up the keyboard.
        var searchActive by remember { mutableStateOf(false) }
        val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
        val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        LaunchedEffect(drawerOpen) { if (!drawerOpen) { searchActive = false; focusManager.clearFocus() } }
        LaunchedEffect(searchActive) { if (searchActive) { searchFocus.requestFocus(); keyboard?.show() } }
        if (sessions.isNotEmpty()) Box {
            androidx.compose.material3.OutlinedTextField(
                query, { query = it },
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                    .focusProperties { canFocus = searchActive }
                    .focusRequester(searchFocus),
                singleLine = true,
                placeholder = { Text("Search sessions") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = if (query.isNotEmpty()) ({ IconButton({ query = "" }) { Icon(Icons.Filled.Close, "Clear the search") } }) else null,
                shape = RoundedCornerShape(24.dp),
            )
            if (!searchActive) Box(
                Modifier.matchParentSize().padding(end = if (query.isNotEmpty()) 60.dp else 0.dp)
                    .clickable(onClickLabel = "Search sessions") { searchActive = true },
            )
        }
        val shown = remember(sessions, query) { dev.ilgax.crushmobile.domain.chat.Fuzzy.filter(sessions, query) { it.title.ifBlank { "New session" } } }
        if (sessions.isNotEmpty() && shown.isEmpty()) {
            Text("No matches", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        shown.forEachIndexed { i, s -> if (i > 0) GroupDivider(16.dp); SessionRow(
            s, status.dot(s.id), s.id == selectedId, picked = if (picked.isEmpty()) null else s.id in picked,
            onClick = { if (picked.isEmpty()) { vm.selectSession(s.id); closeDrawer() } else setPicked(if (s.id in picked) picked - s.id else picked + s.id) },
            onLongClick = { setPicked(if (s.id in picked) picked - s.id else picked + s.id) }, onSettings = { vm.openSessionSettings(s.id); closeDrawer() }, onDelete = { confirm = s }) }
        confirm?.let { s ->
            ConfirmDeleteSessionDialog(s.title, onConfirm = { vm.deleteSession(s.id); confirm = null }, onDismiss = { confirm = null })
        }
        if (sessions.isEmpty()) {
            Text("No sessions", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (sessions.isNotEmpty()) GroupDivider(16.dp)
        TextButton({ vm.newSession(); closeDrawer() }, Modifier.padding(horizontal = 4.dp)) {
            Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("New session")
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun SessionRow(
    s: Session, dot: dev.ilgax.crushmobile.domain.session.SessionDot?, selected: Boolean, picked: Boolean?, onClick: () -> Unit, onLongClick: () -> Unit, onSettings: () -> Unit, onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Row(
        Modifier.fillMaxWidth()
            .background(if (picked == true) MaterialTheme.colorScheme.secondaryContainer else if (selected) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onLongClick() })
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (picked != null) { androidx.compose.material3.Checkbox(picked, null, Modifier.size(24.dp)); Spacer(Modifier.width(10.dp)) }
        if (dot != null) { SessionDotView(dot); Spacer(Modifier.width(10.dp)) }
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Text(s.title.ifBlank { "New session" }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            relativeTime(s.updatedAt)?.let {
                Text(it, style = MonoLabel.copy(letterSpacing = 0.sp, fontSize = 10.sp), color = MaterialTheme.colorScheme.outline, maxLines = 1)
            }
        }
        if (picked == null) IconButton({ menu = true }, Modifier.size(36.dp)) {
            Icon(Icons.Filled.MoreVert, "Session menu", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Session settings") }, { menu = false; onSettings() })
                DropdownMenuItem({ Text("Delete", color = MaterialTheme.colorScheme.error) }, { menu = false; onDelete() })
            }
        }
    }
}

@Composable
private fun OpenFolderDialog(initial: String, onDismiss: () -> Unit, onOpen: (String) -> Unit) {
    var path by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open folder") },
        text = {
            Column {
                OutlinedTextField(path, { path = it }, singleLine = true, label = { Text("Path") }, placeholder = { Text("/path") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton({ onOpen(path) }, enabled = path.isNotBlank()) { Text("Open") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** The "Are you sure?" before a session is deleted (D47), shared by the drawer menu and the session settings. */
@Composable
fun ConfirmDeleteSessionDialog(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val haptics = rememberHaptics()
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Delete \"${title.ifBlank { "New session" }}\"?") },
        text = { Text("Can't be undone.") },
        confirmButton = { TextButton({ haptics.confirm(); onConfirm() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** "5m ago" style label of an epoch timestamp (seconds, or milliseconds when large); null when unknown. */
private fun relativeTime(epoch: Long, now: Long = System.currentTimeMillis()): String? {
    if (epoch <= 0) return null
    val ms = if (epoch < 100_000_000_000L) epoch * 1000 else epoch
    val m = ((now - ms) / 60_000).coerceAtLeast(0)
    return when {
        m < 1 -> "just now"
        m < 60 -> "${m}m ago"
        m < 60 * 24 -> "${m / 60}h ago"
        m < 60 * 24 * 30 -> "${m / (60 * 24)}d ago"
        else -> "${m / (60 * 24 * 30)}mo ago"
    }
}
