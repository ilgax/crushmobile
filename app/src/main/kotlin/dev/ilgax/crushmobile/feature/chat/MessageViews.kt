package dev.ilgax.crushmobile.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.domain.chat.Block
import dev.ilgax.crushmobile.domain.chat.ChatItem
import dev.ilgax.crushmobile.domain.chat.ToolItem
import dev.ilgax.crushmobile.domain.chat.ToolStatus
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import dev.ilgax.crushmobile.ui.theme.crush

@Composable
fun UserBubble(item: ChatItem.User) {
    Row(Modifier.fillMaxWidth().padding(start = 48.dp), horizontalArrangement = Arrangement.End) {
        MessageMenu(item.text) { Surface(
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                item.attachments.forEach {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (item.text.isNotBlank()) Text(item.text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        } }
    }
}

@Composable
fun AssistantView(item: ChatItem.Assistant) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item.blocks.forEach { b ->
            when (b) {
                is Block.Text -> MessageMenu(b.text) { ChatMarkdown(b.text) }
                is Block.Reasoning -> ReasoningBlock(b)
                is Block.Tool -> ToolCard(b.tool)
            }
        }
        item.problem?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, null, Modifier.size(16.dp), tint = if (it.startsWith("Failed")) MaterialTheme.colorScheme.error else MaterialTheme.crush.warning)
                Spacer(Modifier.width(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (item.streaming && item.blocks.none { it is Block.Text || it is Block.Tool || it is Block.Reasoning }) TypingDots()
    }
}

/** Reasoning is collapsed by default; it expands in place and shows its duration once finished. */
@Composable
fun ReasoningBlock(b: Block.Reasoning) {
    var open by rememberSaveable(b.text.take(24)) { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Column {
            Row(Modifier.clickable { open = !open }.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!b.finished) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = MaterialTheme.crush.busy)
                else Icon(Icons.Filled.Check, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.width(10.dp))
                Text(
                    if (b.finished) "Thought" + (b.durationMs?.let { " for ${it / 1000}s" } ?: "") else "Thinking…",
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                )
                Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, if (open) "Collapse" else "Expand", tint = MaterialTheme.colorScheme.outline)
            }
            if (open) {
                Text(
                    b.text.trim(), Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun toolTitle(name: String) = when (name) {
    "bash" -> "Bash"; "view" -> "View"; "edit" -> "Edit"; "multiedit" -> "Edit"; "write" -> "Write"
    "ls" -> "List"; "grep" -> "Grep"; "glob" -> "Glob"; "fetch", "web_fetch" -> "Fetch"; "agent" -> "Agent"
    "todos" -> "Todos"; "download" -> "Download"
    else -> name.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

/** A tool call: one line (status, name, what) that expands to input, output and, for edits, a diff. */
@Composable
fun ToolCard(tool: ToolItem) {
    if (tool.name == "todos") {
        val todos = remember(tool.input) { parseTodosInput(tool.input) }
        if (todos.isNotEmpty()) { TodosCard(todos); return }
    }
    var open by rememberSaveable(tool.callId) { mutableStateOf(false) }
    val c = MaterialTheme.crush
    val running = tool.status == ToolStatus.Running || tool.status == ToolStatus.Streaming
    Surface(
        shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().animateContentSize(),
    ) {
        Column {
            Row(Modifier.clickable { open = !open }.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusIcon(tool.status)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(toolTitle(tool.name), style = MaterialTheme.typography.labelLarge)
                    if (tool.summary.isNotEmpty()) {
                        Text(
                            tool.summary, style = CodeStyle.copy(fontSize = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                tool.diff?.let {
                    Text("+${it.additions}", style = CodeStyle, color = c.diffAddFg); Spacer(Modifier.width(6.dp))
                    Text("-${it.removals}", style = CodeStyle, color = c.diffDelFg); Spacer(Modifier.width(6.dp))
                }
                Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, if (open) "Collapse" else "Expand", tint = MaterialTheme.colorScheme.outline)
            }
            // A running command shows its live tail even while collapsed.
            if (!open && running && !tool.output.isNullOrBlank()) {
                Text(
                    tool.output!!.trimEnd().lines().takeLast(3).joinToString("\n"),
                    Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp), style = CodeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
            }
            if (open) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (tool.diff != null) {
                        DiffView(tool.diff!!)
                    } else if (tool.input.isNotBlank() && tool.input != "{}") {
                        CodeBox(tool.input, maxHeight = 160.dp)
                    }
                    if (!tool.output.isNullOrBlank() && tool.diff == null) CodeBox(tool.output!!.trimEnd(), maxHeight = 260.dp)
                    else if (!tool.output.isNullOrBlank() && tool.status == ToolStatus.Failed) CodeBox(tool.output!!.trimEnd(), maxHeight = 160.dp)
                }
            }
        }
    }
}


/** The checklist a `todos` call set, as a card (D52). */
@Composable
private fun TodosCard(todos: List<dev.ilgax.crushmobile.api.model.Todo>) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("To-Do ${todos.count { it.status == TodoStatus.COMPLETED }}/${todos.size}", style = MaterialTheme.typography.labelLarge)
            TodoList(todos)
        }
    }
}

@Composable
private fun CodeBox(text: String, maxHeight: androidx.compose.ui.unit.Dp) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.crush.codeBg)) {
        Box(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 44.dp)) {
            Text(text, style = CodeStyle, softWrap = false)
        }
        CopyButton(text, Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun StatusIcon(s: ToolStatus) {
    val c = MaterialTheme.crush
    when (s) {
        ToolStatus.Streaming, ToolStatus.Running -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = c.busy)
        ToolStatus.AwaitingPermission -> Icon(Icons.Filled.Lock, "Waiting for permission", Modifier.size(16.dp), tint = c.warning)
        ToolStatus.Done -> Icon(Icons.Filled.Check, "Done", Modifier.size(16.dp), tint = c.success)
        ToolStatus.Failed -> Icon(Icons.Filled.Close, "Failed", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
        ToolStatus.Cancelled -> Icon(Icons.Filled.Close, "Cancelled", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
    }
}

@Composable
fun TypingDots() {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "typing")
    Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(3) { i ->
            val a by t.animateFloat(
                0.25f, 1f,
                androidx.compose.animation.core.infiniteRepeatable(
                    androidx.compose.animation.core.tween(600, delayMillis = i * 150),
                    androidx.compose.animation.core.RepeatMode.Reverse,
                ),
                label = "dot$i",
            )
            Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = a), CircleShape))
        }
    }
}
