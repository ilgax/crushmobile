package dev.ilgax.crushmobile.feature.chat

import dev.ilgax.crushmobile.domain.terminal.TerminalCardText
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.domain.chat.DiffEngine
import dev.ilgax.crushmobile.domain.chat.ToolItem
import dev.ilgax.crushmobile.domain.chat.ToolStatus
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import dev.ilgax.crushmobile.ui.components.pulse
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import dev.ilgax.crushmobile.ui.theme.MonoLabel
import dev.ilgax.crushmobile.ui.theme.crush
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Opens the page of a sub-agent's own transcript (D53); the argument is the child session id. */
internal val LocalOpenSubAgent = compositionLocalOf<(String) -> Unit> { {} }

/** The folder the workspace is open on, for the bash card's cwd hint. */
internal val LocalWorkspaceRoot = compositionLocalOf<String?> { null }

private val NESTING = setOf("agent", "agent_dispatch", "agentic_fetch")

private fun JsonObject?.str(k: String): String? = (this?.get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
private fun JsonObject?.num(k: String): Long? = (this?.get(k) as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong()?.takeIf { it != 0L }
private fun JsonObject?.bool(k: String): Boolean = (this?.get(k) as? JsonPrimitive)?.contentOrNull == "true"

internal fun toolTitle(name: String): String = when (name) {
    "bash" -> "Bash"; "terminal" -> "Terminal"; "view" -> "View"; "edit", "multiedit" -> "Edit"; "write" -> "Write"
    "ls" -> "List"; "grep" -> "Grep"; "glob" -> "Glob"; "fetch" -> "Fetch"; "web_fetch" -> "Web fetch"
    "web_search" -> "Web search"; "agentic_fetch" -> "Agentic fetch"; "download" -> "Download"
    "agent" -> "Agent"; "agent_dispatch" -> "Dispatch"; "agent_send" -> "Agent send"; "agent_stop" -> "Agent stop"; "agent_status" -> "Agent status"
    "todos" -> "Todos"; "question" -> "Question"; "sourcegraph" -> "Sourcegraph"
    "job_output" -> "Job output"; "job_kill" -> "Job kill"; "job_list" -> "Jobs"
    "lsp_diagnostics" -> "Diagnostics"; "lsp_definition" -> "Definition"; "lsp_references" -> "References"; "lsp_symbols" -> "Symbols"
    "lsp_rename" -> "Rename"; "lsp_replace_symbol" -> "Replace symbol"; "lsp_call_hierarchy" -> "Call hierarchy"; "lsp_restart" -> "LSP restart"
    else -> mcpTitle(name) ?: name.replace('_', ' ').replace('-', ' ').replaceFirstChar { it.uppercase() }
}

/** `mcp__server__tool` (optionally with a hash suffix) shown as "Server → Tool", as the TUI does. */
private fun mcpTitle(name: String): String? {
    if (!name.startsWith("mcp__")) return null
    val parts = name.removePrefix("mcp__").split("__")
    if (parts.size < 2) return null
    fun h(s: String) = s.replace('_', ' ').replace('-', ' ').replaceFirstChar { it.uppercase() }
    return h(parts[0]) + " → " + h(parts[1])
}

/** The line under a tool's name: what it works on, plus the options the TUI shows (D53). */
private fun subtitle(tool: ToolItem, root: String?): String {
    val p = tool.params
    val parts = ArrayList<String>()
    when (tool.name) {
        "bash" -> {
            val dir = tool.meta.str("working_directory") ?: p.str("working_dir")
            cwdHint(root, dir, p.str("command").orEmpty())?.let { parts += "cwd $it" }
            if (p.bool("run_in_background") || tool.meta.bool("background")) parts += "background"
            p.num("auto_background_after")?.let { parts += "auto-background ${it}s" }
        }
        "terminal" -> {
            val m = tool.meta
            val action = m.str("action") ?: p.str("action")
            action?.let { parts += TerminalCardText.actionLabel(it) }
            (m.str("session_id") ?: p.str("session_id"))?.let { parts += "ID $it" }
            TerminalCardText.detail(p, m).takeIf { it.isNotEmpty() }?.let { parts += it }
        }
        "view" -> { p.num("offset")?.let { parts += "offset $it" }; p.num("limit")?.let { parts += "limit $it" } }
        "fetch", "web_fetch", "agentic_fetch", "download" -> { p.str("format")?.let { parts += it }; p.num("timeout")?.let { parts += "timeout ${it}s" } }
        "sourcegraph" -> { p.num("count")?.let { parts += "count $it" }; p.num("timeout")?.let { parts += "timeout ${it}s" } }
        "grep" -> { p.str("path")?.let { parts += "in $it" }; p.str("include")?.let { parts += it } }
        "glob", "ls" -> p.str("path")?.let { parts += "in $it" }
        "job_output", "job_kill" -> (tool.meta.str("shell_id") ?: p.str("shell_id"))?.let { parts += "job $it" }
    }
    return parts.joinToString(" · ")
}

/** The TUI's `cwdHint`: the directory relative to the workspace, nothing when it is the workspace or the command `cd`s. */
internal fun cwdHint(root: String?, dir: String?, command: String): String? {
    if (dir.isNullOrBlank() || root.isNullOrBlank()) return null
    if (command.trim().removePrefix(root).trim().startsWith("cd ")) return null
    val r = root.trimEnd('/')
    val abs = (if (dir.startsWith("/")) dir else "$r/$dir").trimEnd('/')
    return when {
        abs == r -> null
        abs.startsWith("$r/") -> abs.removePrefix("$r/")
        else -> abs
    }
}

/** Seconds as the TUI's `FormatDuration`: "5s", "2m 3s". */
internal fun formatDuration(ms: Long): String = dev.ilgax.crushmobile.domain.chat.ReplyFooter.duration(ms)

/** Elapsed time of a call: ticks while it runs, then shows how long it took; blank under a second. */
@Composable
private fun Elapsed(tool: ToolItem, running: Boolean) {
    val start = tool.startedAtMs ?: return
    val now by produceState(System.currentTimeMillis(), running) {
        while (running) { value = System.currentTimeMillis(); delay(1000) }
    }
    val end = if (running) now else tool.finishedAtMs ?: return
    val ms = end - start
    if (ms < 1000) return
    Text(formatDuration(ms), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
}

/** A tool call: one line (status, name, what) that expands to what the TUI shows for that tool. */
@Composable
fun ToolCard(tool: ToolItem) {
    if (tool.name == "todos") {
        val todos = remember(tool.input) { parseTodosInput(tool.input) }
        if (todos.isNotEmpty()) { TodosCard(todos); return }
    }
    if (tool.name in NESTING) { AgentCard(tool); return }
    var open by rememberSaveable(tool.callId) { mutableStateOf(false) }
    val c = MaterialTheme.crush
    val running = tool.status == ToolStatus.Running || tool.status == ToolStatus.Streaming
    val root = LocalWorkspaceRoot.current
    val sub = remember(tool.callId, tool.status, tool.meta) { subtitle(tool, root) }
    Surface(
        shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().animateContentSize(),
    ) {
        Column {
            Row(Modifier.clickable { open = !open }.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusIcon(tool.status)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(toolTitle(tool.name), style = MonoLabel.copy(fontSize = 13.sp, letterSpacing = 0.2.sp, fontWeight = FontWeight.SemiBold))
                    if (tool.summary.isNotEmpty()) {
                        Text(
                            tool.summary, style = CodeStyle.copy(fontSize = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (sub.isNotEmpty()) {
                        Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    tool.outcome?.let { WarnLine(it) }
                }
                tool.diff?.let {
                    Text("+${it.additions}", style = CodeStyle, color = c.diffAddFg); Spacer(Modifier.width(6.dp))
                    Text("-${it.removals}", style = CodeStyle, color = c.diffDelFg); Spacer(Modifier.width(6.dp))
                }
                if (tool.hooks.isNotEmpty()) {
                    Text("hook", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                    Spacer(Modifier.width(8.dp))
                }
                Elapsed(tool, running)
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
                    HookLines(tool)
                    ToolBody(tool, root)
                    tool.image?.let { ToolImageView(it.data, tool.summary.ifBlank { toolTitle(tool.name) }) }
                }
            }
        }
    }
}

@Composable
private fun HookLines(tool: ToolItem) {
    tool.hooks.forEach { h ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Hook", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
            Spacer(Modifier.width(6.dp))
            Text(
                listOfNotNull(h.name.replace("\n", "¶"), h.matcher).joinToString(" ") + " → " + h.decision.ifBlank { "ran" } + (h.reason?.let { ": $it" } ?: ""),
                style = CodeStyle.copy(fontSize = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---- bodies ---------------------------------------------------------------

@Composable
private fun ToolBody(tool: ToolItem, root: String?) {
    // A denied, cancelled or interrupted call shows its short warning line in the header instead of the server's prose.
    val out = if (tool.outcome != null) "" else tool.output?.trimEnd().orEmpty()
    val p = tool.params
    when (tool.name) {
        "view" -> {
            val meta = tool.meta
            val content = meta.str("content") ?: out
            if (meta.str("resource_type") == "skill") {
                Text(meta.str("resource_name").orEmpty(), style = MaterialTheme.typography.titleSmall)
                meta.str("resource_description")?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else if (content.isNotBlank() && tool.image == null) {
                val numbered = meta.str("content") != null
                LineCode(content, p.str("file_path"), start = if (numbered) (p.num("offset") ?: 0L).toInt() + 1 else null, maxHeight = 360.dp)
            }
        }
        "grep" -> GrepResult(out)
        "glob" -> PathList(out, root, tool.meta.num("number_of_files"))
        "ls" -> if (out.isNotBlank()) CodeBox(out, 320.dp)
        "sourcegraph", "web_fetch", "agentic_fetch", "fetch" -> {
            FetchParams(tool)
            if (out.isNotBlank()) TextResult(out)
        }
        "web_search", "download" -> {
            FetchParams(tool)
            if (out.isNotBlank()) CodeBox(out, 280.dp)
        }
        "bash" -> {
            val cmd = p.str("command").orEmpty()
            if (cmd.isNotEmpty()) LineCode(cmd, "cmd.sh", start = null, maxHeight = 160.dp)
            val output = tool.meta.str("output") ?: out
            if (output.isNotBlank() && output != "no output") CodeBox(output.trimEnd(), 280.dp)
            tool.meta.str("shell_id")?.let { Text("Job $it", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        "terminal" -> if (out.isNotBlank()) CodeBox(out.trimEnd(), 280.dp)
        "job_output", "job_kill", "job_list" -> {
            (tool.meta.str("command") ?: p.str("command"))?.let { Text(it, style = CodeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            if (out.isNotBlank()) CodeBox(out, 280.dp)
        }
        "question" -> QuestionResult(tool)
        "edit", "multiedit", "write" -> {
            tool.diff?.let { ToolDiff(it, tool.file ?: toolTitle(tool.name)) }
            if (tool.isError && out.isNotBlank()) CodeBox(out, 160.dp)
        }
        else -> {
            // LSP tools, MCP tools and anything new: the call's parameters, then the result as the TUI renders generic content.
            val shown = p?.filter { it.value !is JsonPrimitive || (it.value as JsonPrimitive).contentOrNull != "" }
            if (!shown.isNullOrEmpty()) CodeBox(tool.input, 160.dp)
            if (out.isNotBlank()) TextResult(out)
        }
    }
    if (tool.name in setOf("view", "grep", "glob", "ls", "bash") && tool.isError && out.isNotBlank() && tool.output != null && tool.name != "bash") CodeBox(out, 160.dp)
}

@Composable
private fun ToolDiff(diff: dev.ilgax.crushmobile.domain.chat.Diff, file: String) {
    var full by remember { mutableStateOf(false) }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(file, Modifier.weight(1f), style = CodeStyle.copy(fontSize = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton({ full = true }, Modifier.size(48.dp)) { Icon(ChatIcons.Fullscreen, "Open the diff full screen") }
        }
        DiffView(diff, fileName = file)
    }
    if (full) FullscreenDiff(file, diff, fileName = file, onClose = { full = false })
}

@Composable
private fun FetchParams(tool: ToolItem) {
    val p = tool.params
    (p.str("url") ?: p.str("query"))?.let { Text(it, style = CodeStyle.copy(fontSize = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
    p.str("file_path")?.let { Text("Save to $it", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    p.str("prompt")?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis) }
}

private val QUESTION_NOTE = "_question"

/** The question tool: what was asked and what was answered (the result text carries the answers). */
@Composable
private fun QuestionResult(tool: ToolItem) {
    val qs = (tool.params?.get("questions") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    qs.forEach { q ->
        Text(q.str("question").orEmpty(), style = MaterialTheme.typography.titleSmall)
    }
    val out = tool.output?.trim().orEmpty()
    if (out.isNotBlank()) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.crush.codeBg) {
            Text(out, Modifier.fillMaxWidth().padding(10.dp), style = MaterialTheme.typography.bodyMedium)
        }
    } else if (tool.status == ToolStatus.Running || tool.status == ToolStatus.Streaming || tool.status == ToolStatus.AwaitingPermission) {
        Text("Waiting for your answer", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Generic result text, as the TUI's `renderToolResultTextContent`: JSON pretty, a diff as a diff, markdown as markdown, else plain. */
@Composable
internal fun TextResult(content: String) {
    val trimmed = content.trim()
    when {
        (trimmed.startsWith("{") || trimmed.startsWith("[")) && runCatching { kotlinx.serialization.json.Json.parseToJsonElement(trimmed) }.isSuccess -> {
            val pretty = remember(trimmed) {
                runCatching {
                    kotlinx.serialization.json.Json { prettyPrint = true }.encodeToString(
                        kotlinx.serialization.json.JsonElement.serializer(), kotlinx.serialization.json.Json.parseToJsonElement(trimmed),
                    )
                }.getOrDefault(trimmed)
            }
            LineCode(pretty, "result.json", start = null, maxHeight = 320.dp)
        }
        trimmed.lines().any { it.startsWith("@@") } && trimmed.lines().any { it.startsWith("+") || it.startsWith("-") } ->
            ToolDiff(DiffEngine.parseUnified(trimmed), "diff")
        looksLikeMarkdown(trimmed) -> Box(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState())) { ChatMarkdown(trimmed) }
        else -> CodeBox(trimmed, 320.dp)
    }
}

private fun looksLikeMarkdown(s: String) = listOf("# ", "## ", "**", "```", "- ", "1. ", "> ", "---").any { it in s }

// ---- result lists ---------------------------------------------------------

/** Grep's "Found N matches", then files each with their `Line N: text` rows (D53: a list, not a text dump). */
@Composable
private fun GrepResult(out: String) {
    val groups = remember(out) { parseGrep(out) }
    if (groups == null) { if (out.isNotBlank()) CodeBox(out, 280.dp); return }
    var all by rememberSaveable(out.length) { mutableStateOf(false) }
    val shownGroups = if (all) groups.files else groups.files.take(8)
    Text(groups.header, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    shownGroups.forEach { (file, rows) ->
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.crush.codeBg).padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(file, style = CodeStyle.copy(fontSize = 12.sp), color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            rows.take(if (all) rows.size else 6).forEach { r ->
                Row {
                    Text(r.first.padStart(4), style = CodeStyle, color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.width(8.dp))
                    Text(r.second, style = CodeStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!all && rows.size > 6) Text("+${rows.size - 6} more", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        }
    }
    if (!all && (groups.files.size > 8 || groups.files.any { it.second.size > 6 })) TextButton({ all = true }, Modifier.heightIn(min = 48.dp)) { Text("Show all") }
    groups.footer?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline) }
}

internal data class GrepParse(val header: String, val files: List<Pair<String, List<Pair<String, String>>>>, val footer: String?)

internal fun parseGrep(out: String): GrepParse? {
    val lines = out.lines()
    val head = lines.firstOrNull() ?: return null
    if (!head.startsWith("Found ")) return null
    val files = ArrayList<Pair<String, MutableList<Pair<String, String>>>>()
    var footer: String? = null
    for (l in lines.drop(1)) {
        when {
            l.isBlank() -> {}
            l.startsWith("(") -> footer = l.trim('(', ')')
            l.startsWith("  Line ") -> {
                val m = Regex("""^ {2}Line (\d+)(?:, Char \d+)?: ?(.*)$""").find(l)
                if (m != null) files.lastOrNull()?.second?.add(m.groupValues[1] to m.groupValues[2])
            }
            l.startsWith("  ") -> files.lastOrNull()?.second?.add("" to l.trim())
            l.endsWith(":") -> files += l.dropLast(1) to mutableListOf()
        }
    }
    return GrepParse(head, files, footer)
}

/** Glob's paths, one per row, relative to the workspace. */
@Composable
private fun PathList(out: String, root: String?, count: Long?) {
    val paths = remember(out) { out.lines().filter { it.isNotBlank() && !it.startsWith("(") } }
    val notes = remember(out) { out.lines().filter { it.startsWith("(") } }
    if (paths.isEmpty()) { if (out.isNotBlank()) CodeBox(out, 160.dp); return }
    var all by rememberSaveable(out.length) { mutableStateOf(false) }
    Text("${count ?: paths.size} files", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.crush.codeBg).padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        (if (all) paths else paths.take(20)).forEach { Text(dev.ilgax.crushmobile.domain.chat.SessionFiles.pretty(it, root), style = CodeStyle, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    if (!all && paths.size > 20) TextButton({ all = true }, Modifier.heightIn(min = 48.dp)) { Text("Show all ${paths.size}") }
    notes.forEach { Text(it.trim('(', ')'), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline) }
}

// ---- code -----------------------------------------------------------------

/** Code with an optional line-number gutter ([start] is the first line number), syntax colours by file name, and a copy button. */
@Composable
internal fun LineCode(code: String, fileName: String?, start: Int?, maxHeight: Dp) {
    val dark = MaterialTheme.crush.dark
    val base = MaterialTheme.colorScheme.onSurface
    val lang = remember(fileName) { Highlighting.languageOf(fileName) }
    val text: AnnotatedString = remember(code, lang, dark, base) { Highlighting.annotate(code.replace("\t", "    "), lang, dark, base) }
    val gutter = remember(code, start) {
        if (start == null) null else (0 until code.lines().size).joinToString("\n") { (start + it).toString() }
    }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.crush.codeBg)) {
        Row(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 44.dp)) {
            if (gutter != null) {
                Text(gutter, style = CodeStyle, color = MaterialTheme.colorScheme.outline, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                Spacer(Modifier.width(12.dp))
            }
            Text(text, style = CodeStyle, softWrap = false)
        }
        CopyButton(code, Modifier.align(Alignment.TopEnd))
    }
}

@Composable
internal fun CodeBox(text: String, maxHeight: Dp) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.crush.codeBg)) {
        Box(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 44.dp)) {
            Text(text, style = CodeStyle, softWrap = false)
        }
        CopyButton(text, Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun ToolImageView(data: String, name: String) {
    val bmp = remember(data.length) { decodeImage(data, 1280) } ?: return
    var big by remember { mutableStateOf(false) }
    Image(bmp, name, Modifier.fillMaxWidth().heightIn(max = 320.dp).clip(RoundedCornerShape(12.dp)).clickable { big = true }, contentScale = ContentScale.Fit)
    if (big) ImageDialog(data, name) { big = false }
}

// ---- agents ---------------------------------------------------------------

/** An agent, dispatch or agentic-fetch call with the tools its sub-agent ran, live; a tap opens the sub-agent's own page (D53). */
@Composable
private fun AgentCard(tool: ToolItem) {
    val open = LocalOpenSubAgent.current
    val running = tool.status == ToolStatus.Running || tool.status == ToolStatus.Streaming || tool.dispatchRunning
    var all by rememberSaveable(tool.callId) { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Column {
            Row(
                Modifier.fillMaxWidth().let { m -> if (tool.childSessionId != null) m.clickable { open(tool.childSessionId!!) } else m }.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (tool.dispatchLabel != null && !tool.dispatchRunning && tool.status == ToolStatus.Done) Icon(Icons.Filled.Check, "Reported", Modifier.size(16.dp), tint = MaterialTheme.crush.success)
                else StatusIcon(if (tool.dispatchRunning && tool.status == ToolStatus.Done) ToolStatus.Running else tool.status)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(toolTitle(tool.name) + (tool.dispatchLabel?.let { " · $it" } ?: ""), style = MaterialTheme.typography.labelLarge)
                    if (tool.summary.isNotEmpty()) Text(tool.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Elapsed(tool, running)
                if (tool.childSessionId != null) Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 8.dp))
            }
            if (tool.nested.isNotEmpty()) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val shown = if (all) tool.nested else tool.nested.takeLast(4)
                    if (!all && tool.nested.size > 4) {
                        TextButton({ all = true }, Modifier.heightIn(min = 48.dp)) { Text("Show ${tool.nested.size - 4} earlier") }
                    }
                    shown.forEach { ToolCard(it) }
                }
            }
            tool.outcome?.let { Box(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) { WarnLine(it) } }
            val out = if (tool.outcome != null) "" else tool.output?.trim().orEmpty()
            if (out.isNotEmpty() && !running && tool.status != ToolStatus.Streaming) {
                Text(
                    out, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), style = MaterialTheme.typography.bodySmall,
                    color = if (tool.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun StatusIcon(s: ToolStatus) {
    val c = MaterialTheme.crush
    when (s) {
        ToolStatus.Streaming, ToolStatus.Running -> Box(Modifier.size(16.dp).padding(4.dp).pulse(true).background(c.busy, androidx.compose.foundation.shape.CircleShape))
        ToolStatus.AwaitingPermission -> Icon(Icons.Filled.Lock, "Waiting for permission", Modifier.size(16.dp), tint = c.warning)
        ToolStatus.Done -> Icon(Icons.Filled.Check, "Done", Modifier.size(16.dp), tint = c.success)
        ToolStatus.Failed -> Icon(Icons.Filled.Close, "Failed", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
        ToolStatus.Cancelled -> Icon(Icons.Filled.Close, "Cancelled", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
        ToolStatus.Warned -> Icon(Icons.Filled.Warning, "Not run", Modifier.size(16.dp), tint = c.warning)
    }
}

/** A call the user denied, cancelled or interrupted: the TUI's WARN tag and short text in the palette's warning colour (D63). */
@Composable
internal fun WarnLine(outcome: dev.ilgax.crushmobile.domain.chat.ToolOutcome) {
    val c = MaterialTheme.crush
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "WARN", style = MonoLabel, fontWeight = FontWeight.Bold, color = Color(c.palette.bgBase),
            modifier = Modifier.background(c.warning, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(outcome.text, style = MaterialTheme.typography.bodySmall, color = c.warning)
    }
}
