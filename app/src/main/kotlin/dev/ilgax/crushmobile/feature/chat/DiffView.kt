package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.domain.chat.Diff
import dev.ilgax.crushmobile.domain.chat.DiffLine
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import dev.ilgax.crushmobile.ui.theme.crush

/** Unified-style diff with a line-number gutter, colored from the Crush diff palette. */
@Composable
fun DiffView(diff: Diff, modifier: Modifier = Modifier, maxHeight: androidx.compose.ui.unit.Dp = 320.dp, fileName: String? = null) {
    val c = MaterialTheme.crush
    val h = rememberScrollState()
    val lang = remember(fileName) { Highlighting.languageOf(fileName) }
    val dark = c.dark
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.codeBg).heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState()).horizontalScroll(h),
    ) {
        diff.lines.forEachIndexed { idx, l ->
            val (bg, gutter, fg, mark) = when (l.kind) {
                DiffLine.Kind.Added -> Quad(c.diffAddBg, c.diffAddGutter, c.diffAddFg, "+")
                DiffLine.Kind.Removed -> Quad(c.diffDelBg, c.diffDelGutter, c.diffDelFg, "-")
                DiffLine.Kind.Hunk -> Quad(Color.Transparent, Color.Transparent, MaterialTheme.colorScheme.outline, " ")
                DiffLine.Kind.Context -> Quad(Color.Transparent, Color.Transparent, MaterialTheme.colorScheme.onSurfaceVariant, " ")
            }
            Row(Modifier.background(bg)) {
                Text(
                    ((l.newNo ?: l.oldNo)?.toString() ?: "").padStart(4), Modifier.background(gutter).padding(horizontal = 6.dp),
                    style = CodeStyle, color = fg.copy(alpha = 0.8f), maxLines = 1,
                )
                Text(mark, Modifier.padding(start = 6.dp), style = CodeStyle, color = fg)
                val base = if (l.kind == DiffLine.Kind.Hunk || l.kind == DiffLine.Kind.Context) MaterialTheme.colorScheme.onSurface else fg
                // Syntax colours per line, for the first lines only: a diff can be huge and the colours are a nicety (D53).
                val shown = if (lang != null && l.kind != DiffLine.Kind.Hunk && idx < 600) remember(l.text, lang, dark, base) { Highlighting.annotate(l.text.ifEmpty { " " }, lang, dark, base) } else null
                if (shown != null) Text(shown, Modifier.padding(start = 4.dp, end = 12.dp), style = CodeStyle, softWrap = false, overflow = TextOverflow.Clip)
                else Text(l.text.ifEmpty { " " }, Modifier.padding(start = 4.dp, end = 12.dp), style = CodeStyle, color = base, softWrap = false, overflow = TextOverflow.Clip)
            }
        }
    }
}

private data class Quad(val bg: Color, val gutter: Color, val fg: Color, val mark: String)

/** The diff on the whole screen (D52), for reading a large change before answering a permission prompt. */
@Composable
fun FullscreenDiff(title: String, diff: Diff, onClose: () -> Unit, fileName: String? = null) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.systemBarsPadding().padding(12.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    androidx.compose.material3.TextButton(onClose, Modifier.heightIn(min = 48.dp)) { Text("Close") }
                }
                DiffView(diff, Modifier.weight(1f), maxHeight = 100000.dp, fileName = fileName)
            }
        }
    }
}
