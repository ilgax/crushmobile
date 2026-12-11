package dev.ilgax.crushmobile.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import dev.ilgax.crushmobile.ui.components.pulse
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import dev.ilgax.crushmobile.ui.theme.MonoLabel
import dev.ilgax.crushmobile.ui.theme.crush

@Composable
fun UserBubble(item: ChatItem.User) {
    Row(Modifier.fillMaxWidth().padding(start = 48.dp), horizontalArrangement = Arrangement.End) {
        MessageMenu(item.text) { Surface(
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                val imageNames = item.images.map { it.name }.toSet()
                item.attachments.filter { it !in imageNames }.forEach {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (item.images.isNotEmpty()) {
                    Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item.images.forEach { UserImageThumb(it) }
                    }
                }
                if (item.text.isNotBlank()) Text(item.text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        } }
    }
}

/** Whether the completion timestamp shows under replies: false when `options.tui.timestamps` is `off` (D63). */
internal val LocalReplyTimestamps = androidx.compose.runtime.compositionLocalOf { true }

@Composable
fun AssistantView(item: ChatItem.Assistant) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item.blocks.forEach { b ->
            when (b) {
                is Block.Text -> MessageMenu(b.text) { ChatMarkdown(b.text) }
                is Block.Reasoning -> ReasoningBlock(b)
                is Block.Plan -> MessageMenu(b.text) { PlanCard(b) }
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
        item.notice?.let { ReplyNoticeCard(it) }
        item.footer?.let { f ->
            val show = LocalReplyTimestamps.current
            val is24 = android.text.format.DateFormat.is24HourFormat(androidx.compose.ui.platform.LocalContext.current)
            val stamp = if (show) f.finishedAtSec?.let {
                dev.ilgax.crushmobile.domain.chat.ReplyTimestamps.format(it, java.time.Instant.now(), java.time.ZoneId.systemDefault(), is24)
            } else null
            Text(f.line(stamp), style = MonoLabel.copy(letterSpacing = 0.sp), color = MaterialTheme.colorScheme.outline)
        }
        if (item.streaming && item.blocks.none { it is Block.Text || it is Block.Tool || it is Block.Reasoning }) TypingDots()
    }
}

/**
 * A Plan mode reply as a card (D63): the plan's markdown inside a rounded border in the Crush plan colour, as the TUI's
 * `PlanBox` draws it. While the plan streams the card is open (a "Plan" label with a pulsing dot); once the ready marker
 * arrived it shows "Plan ready". Crush saves a ready plan under `.crush/plans/` but only logs the file's path, so no event
 * or message field tells a client where; the card does not name a path it cannot know.
 */
@Composable
internal fun PlanCard(plan: Block.Plan) {
    val accent = Color(MaterialTheme.crush.palette.plan)
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.5.dp, accent, shape).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!plan.ready) {
                Box(Modifier.size(8.dp).pulse(true).background(accent, CircleShape))
                Spacer(Modifier.width(8.dp))
            } else {
                Icon(Icons.Filled.Check, null, Modifier.size(14.dp), tint = accent)
                Spacer(Modifier.width(6.dp))
            }
            Text(if (plan.ready) "PLAN READY" else "PLAN", style = MonoLabel, color = accent, modifier = Modifier.weight(1f))
        }
        ChatMarkdown(plan.text)
    }
}

/** Reasoning is collapsed by default; it expands in place and shows its duration once finished. */
@Composable
fun ReasoningBlock(b: Block.Reasoning) {
    var open by rememberSaveable(b.text.take(24)) { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Column {
            Row(Modifier.clickable { open = !open }.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!b.finished) Box(Modifier.size(14.dp).padding(3.dp).pulse(true).background(MaterialTheme.crush.busy, CircleShape))
                else Icon(Icons.Filled.Check, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.width(10.dp))
                Text(
                    if (b.finished) "Thought" + (b.durationMs?.let { " for ${it / 1000}s" } ?: "") else "Thinking…",
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).pulse(!b.finished),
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

/** The checklist a `todos` call set, as a card (D52). */
@Composable
internal fun TodosCard(todos: List<dev.ilgax.crushmobile.api.model.Todo>) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("To-Do ${todos.count { it.status == TodoStatus.COMPLETED }}/${todos.size}", style = MaterialTheme.typography.labelLarge)
            TodoList(todos)
        }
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

/** What a detached sub-agent or a finished background job reported back (D53). */
@Composable
fun ReportCard(item: ChatItem.Report) {
    var open by rememberSaveable(item.key) { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Column {
            Row(Modifier.clickable { open = !open }.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (item.failed) Icons.Filled.Close else Icons.Filled.Check, null, Modifier.size(16.dp), tint = if (item.failed) MaterialTheme.colorScheme.error else MaterialTheme.crush.success)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (item.job) "Job report" else "Sub-agent report", style = MaterialTheme.typography.labelLarge)
                    Text(
                        listOfNotNull(item.label.ifBlank { null }, item.model).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, if (open) "Collapse" else "Expand", tint = MaterialTheme.colorScheme.outline)
            }
            if (open && item.output.isNotBlank()) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                    if (item.job) CodeBox(item.output.trimEnd(), maxHeight = 260.dp) else ChatMarkdown(item.output)
                }
            }
        }
    }
}

/** An image the user attached, as a thumbnail; a tap opens it large (D53). */
@Composable
private fun UserImageThumb(img: dev.ilgax.crushmobile.domain.chat.UserImage) {
    val thumb = androidx.compose.runtime.remember(img.data.length, img.name) { decodeImage(img.data, 256) }
    var big by rememberSaveable(img.name, img.data.length) { mutableStateOf(false) }
    if (thumb == null) {
        Text(img.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    androidx.compose.foundation.Image(
        thumb, img.name, Modifier.size(88.dp).clip(RoundedCornerShape(10.dp)).clickable { big = true },
        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
    )
    if (big) ImageDialog(img.data, img.name) { big = false }
}

/** An image on the whole screen. */
@Composable
internal fun ImageDialog(base64: String, name: String, onClose: () -> Unit) {
    val full = androidx.compose.runtime.remember(base64.length, name) { decodeImage(base64, 2048) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().clickable { onClose() }, color = Color.Black.copy(alpha = 0.9f), shape = RoundedCornerShape(12.dp)) {
            if (full != null) androidx.compose.foundation.Image(full, name, Modifier.fillMaxWidth().padding(8.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
            else Text("This image cannot be shown", Modifier.padding(24.dp), color = Color.White)
        }
    }
}

/** A reply that stopped abnormally: refused by the provider or cut off at the token limit (D53). */
@Composable
private fun ReplyNoticeCard(n: dev.ilgax.crushmobile.domain.chat.ReplyNotice) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(n.tag, style = MonoLabel, color = MaterialTheme.colorScheme.onError,
                    modifier = Modifier.background(MaterialTheme.colorScheme.error, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
                Spacer(Modifier.width(8.dp))
                Text(n.title, style = MaterialTheme.typography.titleSmall)
            }
            Text(n.details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
