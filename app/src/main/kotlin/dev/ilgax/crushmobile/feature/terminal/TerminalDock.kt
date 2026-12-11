package dev.ilgax.crushmobile.feature.terminal

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ilgax.crushmobile.domain.terminal.TerminalHost
import dev.ilgax.crushmobile.domain.terminal.TerminalKey
import dev.ilgax.crushmobile.domain.terminal.TerminalSession
import dev.ilgax.crushmobile.ui.components.StatusChip
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import dev.ilgax.crushmobile.ui.theme.crush

/**
 * The agent's terminals of the open chat, docked above the composer like the TUI's terminal panel (D66): a header with the
 * command, its state and who holds the keyboard; the screen; and, while the user holds the keyboard, the extra keys. Tap the
 * header to go fullscreen. One terminal shows at a time, a row of chips switches between several.
 */
@Composable
fun TerminalDock(host: TerminalHost, chatId: String) {
    val ctx = LocalContext.current
    val all by host.sessions.collectAsStateWithLifecycle()
    val mine = all.filter { it.owner == chatId }
    var picked by remember(chatId) { mutableStateOf<String?>(null) }
    var fullscreen by remember(chatId) { mutableStateOf(false) }
    LaunchedEffect(host, chatId) {
        host.notices.collect { if (it.chat == chatId) Toast.makeText(ctx, it.message, Toast.LENGTH_SHORT).show() }
    }
    val current = mine.firstOrNull { it.id == picked } ?: mine.lastOrNull { !it.exited } ?: mine.lastOrNull()
    if (current == null) return
    if (fullscreen) {
        Dialog(onDismissRequest = { fullscreen = false }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                    DockBody(host, mine, current, onPick = { picked = it }, fullscreen = true, onToggleFullscreen = { fullscreen = false }, Modifier.weight(1f))
                }
            }
        }
        // The header stays in the chat while the terminal is fullscreen, so closing the dialog returns to it.
        DockHeader(host, mine, current, onPick = { picked = it }, fullscreen = true, onToggleFullscreen = { fullscreen = false })
    } else {
        Column { DockBody(host, mine, current, onPick = { picked = it }, fullscreen = false, onToggleFullscreen = { fullscreen = true }, Modifier) }
    }
}

@Composable
private fun DockBody(
    host: TerminalHost, mine: List<TerminalSession>, s: TerminalSession, onPick: (String) -> Unit,
    fullscreen: Boolean, onToggleFullscreen: () -> Unit, modifier: Modifier,
) {
    val state by s.state.collectAsStateWithLifecycle()
    val userTyping = !state.agentDriven && !state.exited
    var ctrl by remember(s.id) { mutableStateOf(false) }
    var alt by remember(s.id) { mutableStateOf(false) }
    val c = MaterialTheme.crush
    val change by s.changes.collectAsStateWithLifecycle()
    var view by remember(s.id) { mutableStateOf<HostTerminalView?>(null) }
    LaunchedEffect(change, state) { view?.refresh() }
    DisposableEffect(s.id) { onDispose { view?.unbind() } }
    Column(modifier) {
        if (!fullscreen) DockHeader(host, mine, s, onPick, fullscreen = false, onToggleFullscreen = onToggleFullscreen)
        AndroidView(
            factory = { ctx -> HostTerminalView(ctx).also { view = it } },
            update = { v ->
                v.colors(c.palette.fgBase.toInt(), c.palette.bgBase.toInt(), c.palette.primary.toInt())
                v.inputEnabled = userTyping
                v.ctrl = { ctrl }; v.alt = { alt }; v.consumeMods = { ctrl = false; alt = false }
                v.bind(s)
            },
            modifier = (if (fullscreen) Modifier.weight(1f) else Modifier.height(DOCK_HEIGHT)).fillMaxWidth(),
        )
        if (userTyping) {
            ExtraKeysRow(
                ctrl, alt, { ctrl = !ctrl }, { alt = !alt },
                onKey = { k ->
                    val mods = (if (ctrl) TerminalKey.CTRL else 0) or (if (alt) TerminalKey.ALT else 0)
                    ctrl = false; alt = false
                    val name = (if (mods and TerminalKey.CTRL != 0) "ctrl+" else "") + (if (mods and TerminalKey.ALT != 0) "alt+" else "") + k.keyName
                    TerminalKey.parse(name).getOrNull()?.let { key ->
                        s.typeFromUser(TerminalKey.encode(key, s.screen.cursorKeysApplication))
                    }
                },
            )
        }
    }
}

@Composable
private fun DockHeader(
    host: TerminalHost, mine: List<TerminalSession>, s: TerminalSession, onPick: (String) -> Unit,
    fullscreen: Boolean, onToggleFullscreen: () -> Unit,
) {
    val state by s.state.collectAsStateWithLifecycle()
    val change by s.changes.collectAsStateWithLifecycle()
    val c = MaterialTheme.crush
    val label = remember(change) { s.title ?: ("$ " + s.command.ifEmpty { "shell" }) }
    val tui = remember(change) { s.inAltScreen }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)) {
        if (mine.size > 1) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                mine.forEach { t -> FilterChip(t.id == s.id, { onPick(t.id) }, { Text(t.id, style = CodeStyle) }) }
            }
        }
        Row(
            Modifier.fillMaxWidth().clickable { onToggleFullscreen() }.padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(label, Modifier.weight(1f), style = CodeStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (tui) StatusChip("TUI", MaterialTheme.colorScheme.onSurfaceVariant)
            StatusChip(if (state.agentDriven) "agent" else "you", if (state.agentDriven) c.busy else MaterialTheme.colorScheme.primary)
            StatusChip(if (state.exited) "exited ${s.exitCode}" else "running", if (state.exited) (if (s.exitCode == 0) Color(0xFF3FA55B) else MaterialTheme.colorScheme.error) else c.busy, pulsing = !state.exited)
            if (!state.exited) {
                TextButton({ host.handKeyboard(s, toAgent = !state.agentDriven) }) { Text(if (state.agentDriven) "Take keyboard" else "Give to agent") }
            }
            TextButton({ host.close(s) }) { Text(if (state.exited) "Dismiss" else "End") }
        }
    }
}

private val DOCK_HEIGHT = 200.dp
