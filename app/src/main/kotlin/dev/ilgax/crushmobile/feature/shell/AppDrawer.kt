package dev.ilgax.crushmobile.feature.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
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
import dev.ilgax.crushmobile.ui.components.SectionLabel
import dev.ilgax.crushmobile.ui.components.StatusDot
import dev.ilgax.crushmobile.ui.theme.crush

/** Connections -> workspaces -> sessions, new session and settings (D27). */
@Composable
fun AppDrawer(vm: AppViewModel, closeDrawer: () -> Unit) {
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
    val selectedName = vm.selectedProfile.collectAsStateWithLifecycle().value?.name.orEmpty()

    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxSize()) {
            if (picked.isEmpty()) Column(Modifier.padding(horizontal = 20.dp, vertical = 20.dp)) {
                Text("Crush", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                Text("Mobile client", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ picked = emptySet() }) { Icon(Icons.Filled.Close, "Exit selection") }
                Text("${picked.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton({ confirmMany = true }) { Icon(Icons.Filled.Delete, "Delete selected sessions", tint = MaterialTheme.colorScheme.error) }
            }
            LazyColumn(Modifier.weight(1f)) {
                item { SectionLabel("Connections") }
                if (profiles.isEmpty()) {
                    item {
                        Text(
                            "No connections yet.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(profiles, key = { it.id }) { p ->
                    val conn = live[p.id]
                    val state = conn?.state?.collectAsStateWithLifecycle()?.value ?: ConnectionState.Disconnected
                    ConnectionRow(
                        p, state, selected = p.id == selected,
                        onClick = { vm.selectProfile(p.id); closeDrawer() },
                        onEdit = { vm.navigate(Screen.EditConnection(p.id)); closeDrawer() },
                        onTermuxSetup = { vm.navigate(Screen.TermuxSetup); closeDrawer() },
                        onDisconnect = { vm.disconnect(p.id) },
                        onDelete = { deleting = p },
                        onCrushSettings = { if (state is ConnectionState.Connected) { vm.openCrushSettings(p.id); closeDrawer() } else connectOffer = p },
                    )
                    if (p.id == selected && state is ConnectionState.Connected) {
                        WorkspaceList(
                            p, workspace, vm, closeDrawer, onOpenFolder = { openFolderDialog = true },
                        )
                        val open = workspace as? WorkspaceUi.Open
                        if (open != null) SessionList(open, sessionId, vm, closeDrawer, picked) { picked = it }
                    }
                }
                item {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp, horizontal = 16.dp))
                    DrawerAction("Add SSH server", Icons.Filled.Add) { vm.navigate(Screen.EditConnection(null)); closeDrawer() }
                    if (profiles.none { it.kind == ProfileKind.LocalTermux }) {
                        DrawerAction("Set up Termux on this phone", Icons.Filled.Add) { vm.navigate(Screen.TermuxSetup); closeDrawer() }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            DrawerAction("Settings", Icons.Filled.Settings) { vm.navigate(Screen.Settings); closeDrawer() }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (openFolderDialog) {
        OpenFolderDialog(initial = vm.defaultFolder.value, onDismiss = { openFolderDialog = false }, onOpen = { vm.openWorkspace(it); openFolderDialog = false; closeDrawer() })
    }
    if (confirmMany) AlertDialog(
        onDismissRequest = { confirmMany = false }, title = { Text("Are you sure?") },
        text = { Text("Delete ${picked.size} sessions? Their messages are removed from Crush on $selectedName. This can't be undone.") },
        confirmButton = {
            TextButton({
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
            text = { Text("Crush settings need a connected server. Connect now and open them?") },
            confirmButton = { TextButton({ connectOffer = null; vm.openCrushSettings(p.id); closeDrawer() }) { Text("Connect") } },
            dismissButton = { TextButton({ connectOffer = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${p.name}?") },
            text = { Text("The saved connection, its imported key and remembered password are removed from this phone. The server and its sessions are not touched.") },
            confirmButton = { TextButton({ vm.deleteProfile(p); deleting = null }) { Text("Delete") } },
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
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onTermuxSetup: () -> Unit,
    onDisconnect: () -> Unit,
    onDelete: () -> Unit,
    onCrushSettings: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val dot = when (state) {
        is ConnectionState.Connected -> MaterialTheme.crush.success
        is ConnectionState.Connecting -> MaterialTheme.crush.warning
        is ConnectionState.Failed -> MaterialTheme.colorScheme.error
        ConnectionState.Disconnected -> MaterialTheme.colorScheme.outline
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).clip(RoundedCornerShape(14.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick).padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(dot)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (p.kind == ProfileKind.LocalTermux) "Termux on this phone" else "${p.user}@${p.host}" + if (p.port != 22) ":${p.port}" else "",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { menu = true }) {
            Icon(Icons.Filled.MoreVert, "More")
            DropdownMenu(menu, { menu = false }) {
                if (p.kind == ProfileKind.LocalTermux) DropdownMenuItem({ Text("Termux setup") }, { menu = false; onTermuxSetup() })
                DropdownMenuItem({ Text("Crush settings") }, { menu = false; onCrushSettings() })
                DropdownMenuItem({ Text("Edit") }, { menu = false; onEdit() })
                if (state is ConnectionState.Connected) DropdownMenuItem({ Text("Disconnect") }, { menu = false; onDisconnect() })
                DropdownMenuItem({ Text("Delete") }, { menu = false; onDelete() })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkspaceList(p: ConnectionProfile, workspace: WorkspaceUi?, vm: AppViewModel, closeDrawer: () -> Unit, onOpenFolder: () -> Unit) {
    val recents = vm.profiles.collectAsStateWithLifecycle().value.firstOrNull { it.id == p.id }?.recentWorkspaces.orEmpty()
    Column(Modifier.padding(start = 28.dp)) {
        SectionLabel("Folders")
        val labels = remember(recents) { FolderLabels.of(recents) }
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        recents.forEach { path ->
            val sel = workspace?.path == path
            var menu by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (sel) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent)
                    .combinedClickable(onClick = { vm.openWorkspace(path); closeDrawer() }, onLongClick = { menu = true })
                    .padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    labels[path] ?: path, Modifier.weight(1f).padding(vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                IconButton({ menu = true }, Modifier.size(36.dp)) {
                    Icon(Icons.Filled.MoreVert, "Folder menu", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Project settings") }, { menu = false; vm.openProjectSettings(path); closeDrawer() })
                        DropdownMenuItem({ Text("Copy path") }, { menu = false; clipboard.setText(androidx.compose.ui.text.AnnotatedString(path)) })
                    }
                }
            }
        }
        TextButton(onOpenFolder, Modifier.padding(horizontal = 4.dp)) { Text("Open folder…") }
    }
}

@Composable
private fun SessionList(open: WorkspaceUi.Open, selectedId: String?, vm: AppViewModel, closeDrawer: () -> Unit, picked: Set<String>, setPicked: (Set<String>) -> Unit) {
    val sessions by open.session.sessions.collectAsStateWithLifecycle()
    Column(Modifier.padding(start = 28.dp)) {
        SectionLabel("Sessions")
        var confirm by remember { mutableStateOf<Session?>(null) }
        val server = vm.selectedProfile.collectAsStateWithLifecycle().value?.name.orEmpty()
        // Filter by title, fuzzy like Crush's session picker (D54).
        var query by rememberSaveable { mutableStateOf("") }
        if (sessions.isNotEmpty()) androidx.compose.material3.OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), singleLine = true,
            placeholder = { Text("Search sessions") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = if (query.isNotEmpty()) ({ IconButton({ query = "" }) { Icon(Icons.Filled.Close, "Clear the search") } }) else null,
            shape = RoundedCornerShape(24.dp),
        )
        val shown = remember(sessions, query) { dev.ilgax.crushmobile.domain.chat.Fuzzy.filter(sessions, query) { it.title.ifBlank { "New session" } } }
        if (sessions.isNotEmpty() && shown.isEmpty()) {
            Text("No sessions match", Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        shown.forEach { s -> SessionRow(
            s, s.id == selectedId, picked = if (picked.isEmpty()) null else s.id in picked,
            onClick = { if (picked.isEmpty()) { vm.selectSession(s.id); closeDrawer() } else setPicked(if (s.id in picked) picked - s.id else picked + s.id) },
            onLongClick = { setPicked(if (s.id in picked) picked - s.id else picked + s.id) }, onSettings = { vm.openSessionSettings(s.id); closeDrawer() }, onDelete = { confirm = s }) }
        confirm?.let { s ->
            ConfirmDeleteSessionDialog(s.title, server, onConfirm = { vm.deleteSession(s.id); confirm = null }, onDismiss = { confirm = null })
        }
        if (sessions.isEmpty()) {
            Text("No sessions yet", Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton({ vm.newSession(); closeDrawer() }, Modifier.padding(horizontal = 4.dp)) {
            Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("New session")
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun SessionRow(
    s: Session, selected: Boolean, picked: Boolean?, onClick: () -> Unit, onLongClick: () -> Unit, onSettings: () -> Unit, onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).clip(RoundedCornerShape(10.dp))
            .background(if (picked == true) MaterialTheme.colorScheme.secondaryContainer else if (selected) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onLongClick() })
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (picked != null) { androidx.compose.material3.Checkbox(picked, null, Modifier.size(24.dp)); Spacer(Modifier.width(10.dp)) }
        if (s.isBusy) { StatusDot(MaterialTheme.crush.busy); Spacer(Modifier.width(10.dp)) }
        Text(
            s.title.ifBlank { "New session" }, Modifier.weight(1f).padding(vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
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
                Text("Absolute path on the server (or in Termux), e.g. /home/me/project. ~ is the home folder.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(path, { path = it }, singleLine = true, label = { Text("Path") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton({ onOpen(path) }, enabled = path.isNotBlank()) { Text("Open") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** The "Are you sure?" before a session is deleted (D47), shared by the drawer menu and the session settings. */
@Composable
fun ConfirmDeleteSessionDialog(title: String, server: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Are you sure?") },
        text = { Text("Delete session \"${title.ifBlank { "New session" }}\"? Its messages are removed from Crush on $server. This can't be undone.") },
        confirmButton = { TextButton(onConfirm) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}
