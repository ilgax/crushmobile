package dev.ilgax.crushmobile.feature.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxThemes

/** Syntax colouring for code shown outside Markdown: file views and diffs (D53). Plain text when the language is unknown. */
internal object Highlighting {
    private const val MAX_CHARS = 40_000

    fun languageOf(fileName: String?): SyntaxLanguage? {
        val ext = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return when (ext) {
            "kt", "kts" -> SyntaxLanguage.KOTLIN
            "java" -> SyntaxLanguage.JAVA
            "py" -> SyntaxLanguage.PYTHON
            "js", "jsx", "mjs", "cjs" -> SyntaxLanguage.JAVASCRIPT
            "ts", "tsx" -> SyntaxLanguage.TYPESCRIPT
            "go" -> SyntaxLanguage.GO
            "rs" -> SyntaxLanguage.RUST
            "c", "h" -> SyntaxLanguage.C
            "cpp", "cc", "cxx", "hpp", "hh" -> SyntaxLanguage.CPP
            "cs" -> SyntaxLanguage.CSHARP
            "sh", "bash", "zsh" -> SyntaxLanguage.SHELL
            "rb" -> SyntaxLanguage.RUBY
            "php" -> SyntaxLanguage.PHP
            "swift" -> SyntaxLanguage.SWIFT
            "dart" -> SyntaxLanguage.DART
            "pl" -> SyntaxLanguage.PERL
            "coffee" -> SyntaxLanguage.COFFEESCRIPT
            else -> null
        }
    }

    /** [code] with token colours over [base]; never throws (a failing highlighter gives plain text). */
    fun annotate(code: String, language: SyntaxLanguage?, dark: Boolean, base: Color = Color.Unspecified): AnnotatedString {
        if (language == null || code.length > MAX_CHARS) return AnnotatedString(code, spanStyles = listOf(AnnotatedString.Range(SpanStyle(color = base), 0, code.length)))
        return try {
            val hl = Highlights.Builder().code(code).language(language).theme(SyntaxThemes.atom(darkMode = dark)).build().getHighlights()
            buildAnnotatedString {
                append(code)
                if (base != Color.Unspecified) addStyle(SpanStyle(color = base), 0, code.length)
                for (h in hl) {
                    val s = h.location.start.coerceIn(0, code.length)
                    val e = h.location.end.coerceIn(s, code.length)
                    when (h) {
                        is ColorHighlight -> addStyle(SpanStyle(color = Color(0xFF000000.toInt() or h.rgb)), s, e)
                        is BoldHighlight -> addStyle(SpanStyle(fontWeight = FontWeight.Bold), s, e)
                        else -> {}
                    }
                }
            }
        } catch (_: Exception) {
            AnnotatedString(code)
        }
    }
}
