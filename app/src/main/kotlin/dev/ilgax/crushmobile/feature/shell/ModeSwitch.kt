package dev.ilgax.crushmobile.feature.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role

private fun icon(name: String, path: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
        PathParser().parsePathString(path).toNodes(), PathFillType.EvenOdd, fill = SolidColor(Color.Black),
    ).build()

/** A speech bubble (the extended icon set is not a dependency). */
private val ChatIcon = icon("Chat", "M4 2h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6l-4 4V4a2 2 0 0 1 2-2zM4 4v13.17L5.17 16H20V4H4z")

/** A terminal window with a prompt. */
private val TerminalIcon = icon("Terminal", "M4 4h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2zM4 6v12h16V6H4zM6.5 8.5l4 3.5-4 3.5-1-1.2L8 12 5.5 9.7zM12 15h6v1.5h-6z")

/** Chat / Terminal as two round icon buttons, 48dp each; the selected one has a tonal background (D49, supersedes D38). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModeSwitch(tab: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    Row(
        modifier.padding(horizontal = 4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(3.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        listOf(Tab.Chat to ChatIcon, Tab.Terminal to TerminalIcon).forEach { (t, vec) ->
            val label = if (t == Tab.Chat) "Chat" else "Terminal"
            val selected = tab == t
            TooltipBox(
                TooltipDefaults.rememberPlainTooltipPositionProvider(),
                tooltip = { PlainTooltip { Text(label) } },
                state = rememberTooltipState(),
            ) {
                IconButton({ if (!selected) haptics.tap(); onSelect(t) }, Modifier.size(40.dp)) {
                    val bg by animateColorAsState(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, label = "modeBg")
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(bg),
                        contentAlignment = androidx.compose.ui.Alignment.Center,
                    ) {
                        Icon(vec, label, Modifier.size(20.dp), tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
