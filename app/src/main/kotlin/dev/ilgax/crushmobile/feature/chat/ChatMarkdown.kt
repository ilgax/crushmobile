package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownHighlightedCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownHighlightedCodeFence
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import dev.ilgax.crushmobile.ui.theme.crush
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.SyntaxThemes

/**
 * Chat Markdown (D31): mikepenz renderer, colored from the Crush palette, with syntax-highlighted
 * code blocks (highlight theme follows the palette's light/dark).
 */
@Composable
fun ChatMarkdown(text: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val crush = MaterialTheme.crush
    val type = MaterialTheme.typography
    val colors = markdownColor(
        text = scheme.onSurface,
        codeBackground = crush.codeBg,
        inlineCodeBackground = crush.codeBg,
        dividerColor = scheme.outlineVariant,
        tableBackground = scheme.surfaceContainerLow,
    )
    val mono = FontFamily.Monospace
    val typography = markdownTypography(
        h1 = type.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        h2 = type.titleLarge,
        h3 = type.titleMedium,
        h4 = type.titleSmall,
        h5 = type.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
        h6 = type.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
        text = type.bodyLarge,
        paragraph = type.bodyLarge,
        code = TextStyle(fontFamily = mono, fontSize = 13.sp, lineHeight = 18.sp),
        inlineCode = type.bodyMedium.copy(fontFamily = mono, fontSize = 14.sp),
        quote = type.bodyLarge.copy(color = scheme.onSurfaceVariant),
        textLink = androidx.compose.ui.text.TextLinkStyles(
            style = androidx.compose.ui.text.SpanStyle(color = scheme.primary, textDecoration = TextDecoration.Underline),
        ),
    )
    val highlightsBuilder = remember(crush.dark) {
        Highlights.Builder().theme(SyntaxThemes.atom(darkMode = crush.dark))
    }
    Markdown(
        content = text,
        colors = colors,
        typography = typography,
        modifier = modifier,
        components = markdownComponents(
            codeBlock = {
                Box(Modifier.clip(RoundedCornerShape(12.dp))) {
                    MarkdownHighlightedCodeBlock(it.content, it.node, highlightsBuilder = highlightsBuilder, showHeader = false)
                    CopyButton(codeOf(it.content, it.node.startOffset, it.node.endOffset), Modifier.align(Alignment.TopEnd))
                }
            },
            codeFence = {
                Box(Modifier.clip(RoundedCornerShape(12.dp))) {
                    MarkdownHighlightedCodeFence(it.content, it.node, highlightsBuilder = highlightsBuilder, showHeader = false)
                    CopyButton(codeOf(it.content, it.node.startOffset, it.node.endOffset), Modifier.align(Alignment.TopEnd))
                }
            },
        ),
    )
}

/** The code inside a fenced or indented block: the block's source without its fence lines or indentation. */
private fun codeOf(content: String, start: Int, end: Int): String {
    val lines = content.substring(start, end).lines().toMutableList()
    if (lines.firstOrNull()?.trimStart()?.let { it.startsWith("```") || it.startsWith("~~~") } == true) {
        lines.removeAt(0)
        if (lines.lastOrNull()?.trim()?.let { it.startsWith("```") || it.startsWith("~~~") } == true) lines.removeAt(lines.lastIndex)
        return lines.joinToString("\n")
    }
    return lines.joinToString("\n") { it.removePrefix("    ").removePrefix("\t") }
}
