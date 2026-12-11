package dev.ilgax.crushmobile.feature.terminal

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.ui.theme.MonoLabel

/** The keys a phone keyboard lacks, Termux-style; [keyName] is the terminal tool's name for it. */
enum class ExtraKey(val label: String, val keyName: String, val androidCode: Int) {
    Esc("Esc", "esc", KeyEvent.KEYCODE_ESCAPE),
    Tab("Tab", "tab", KeyEvent.KEYCODE_TAB),
    Left("←", "left", KeyEvent.KEYCODE_DPAD_LEFT),
    Down("↓", "down", KeyEvent.KEYCODE_DPAD_DOWN),
    Up("↑", "up", KeyEvent.KEYCODE_DPAD_UP),
    Right("→", "right", KeyEvent.KEYCODE_DPAD_RIGHT),
    Home("Home", "home", KeyEvent.KEYCODE_MOVE_HOME),
    End("End", "end", KeyEvent.KEYCODE_MOVE_END),
    PageUp("PgUp", "pageup", KeyEvent.KEYCODE_PAGE_UP),
    PageDown("PgDn", "pagedown", KeyEvent.KEYCODE_PAGE_DOWN),
}

/**
 * The extra-keys row above the soft keyboard (D66), shared by the Terminal tab and the agent-terminal panel: Esc, Ctrl and
 * Alt (sticky: they apply to the next key), Tab, the arrows, Home/End and PgUp/PgDn. The row scrolls on narrow screens.
 */
@Composable
fun ExtraKeysRow(
    ctrl: Boolean, alt: Boolean,
    onToggleCtrl: () -> Unit, onToggleAlt: () -> Unit,
    onKey: (ExtraKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
            .horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        ExtraKeyChip(ExtraKey.Esc, onKey)
        FilterChip(ctrl, onToggleCtrl, { Text("Ctrl") })
        FilterChip(alt, onToggleAlt, { Text("Alt") })
        ExtraKeyChip(ExtraKey.Tab, onKey)
        ExtraKeyChip(ExtraKey.Left, onKey)
        ExtraKeyChip(ExtraKey.Down, onKey)
        ExtraKeyChip(ExtraKey.Up, onKey)
        ExtraKeyChip(ExtraKey.Right, onKey)
        ExtraKeyChip(ExtraKey.Home, onKey)
        ExtraKeyChip(ExtraKey.End, onKey)
        ExtraKeyChip(ExtraKey.PageUp, onKey)
        ExtraKeyChip(ExtraKey.PageDown, onKey)
    }
}

@Composable
private fun ExtraKeyChip(key: ExtraKey, onKey: (ExtraKey) -> Unit) {
    AssistChip(
        { onKey(key) }, { Text(key.label, style = MonoLabel.copy(letterSpacing = TextUnit.Unspecified)) },
        shape = RoundedCornerShape(12.dp),
    )
}
