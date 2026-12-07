package dev.ilgax.crushmobile.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ilgax.crushmobile.ui.theme.CodeStyle
import dev.ilgax.crushmobile.ui.theme.MonoLabel

/** The Crush gradient: palette primary to secondary (charple to pink in the default theme). */
@Composable
fun crushGradient(): Brush = Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary))

/** Haptic helpers: [tap] for toggles and selections, [confirm] for send, delete confirm and long-press. */
class Haptics(private val feedback: androidx.compose.ui.hapticfeedback.HapticFeedback) {
    fun tap() = feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    fun confirm() = feedback.performHapticFeedback(HapticFeedbackType.LongPress)
}

@Composable
fun rememberHaptics(): Haptics {
    val f = LocalHapticFeedback.current
    return remember(f) { Haptics(f) }
}

/** Gentle alpha pulse (1 to 0.45) while [active]; no animation otherwise. */
@Composable
fun Modifier.pulse(active: Boolean): Modifier {
    if (!active) return this
    val a by rememberInfiniteTransition(label = "pulse").animateFloat(
        1f, 0.45f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulseAlpha",
    )
    return this.alpha(a)
}

/** Monospace, uppercase group header that sits above a [SettingsGroup]. */
@Composable
fun GroupHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp),
        style = MonoLabel, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A rounded card of rows with an optional [header] above and [footer] note below. */
@Composable
fun SettingsGroup(
    header: String?,
    modifier: Modifier = Modifier,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (header != null) GroupHeader(header)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer), content = content)
        if (footer != null) {
            Text(
                footer, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Thin divider between rows; [inset] 56.dp when the rows have a leading icon, 16.dp otherwise. */
@Composable
fun GroupDivider(inset: Dp = 56.dp) {
    HorizontalDivider(Modifier.padding(start = inset), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
}

/** One row of a [SettingsGroup]: leading icon, title and subtitle, trailing slot (value, chevron, switch). */
@Composable
fun SettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    enabled: Boolean = true,
    monoSubtitle: Boolean = false,
    titleColor: Color = Color.Unspecified,
    iconTint: Color = Color.Unspecified,
) {
    val clickable = if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier
    val tint = if (iconTint != Color.Unspecified) iconTint else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.fillMaxWidth().then(clickable).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp)
            .alpha(if (enabled) 1f else 0.5f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(24.dp), tint = tint)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title, style = MaterialTheme.typography.bodyLarge,
                color = if (titleColor != Color.Unspecified) titleColor else MaterialTheme.colorScheme.onSurface,
            )
            if (subtitle != null) {
                Text(
                    subtitle, style = if (monoSubtitle) MonoLabel.copy(letterSpacing = 0.sp, fontSize = 12.sp) else MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

/** A [SettingsRow] with a switch; toggling gives a haptic tap. */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val haptics = rememberHaptics()
    val toggle = { v: Boolean -> haptics.tap(); onCheckedChange(v) }
    SettingsRow(
        title, modifier, subtitle, icon, onClick = { toggle(!checked) }, enabled = enabled,
        trailing = { Switch(checked, toggle, enabled = enabled) },
    )
}

/** Small mono pill with a tinted background and a dot; the dot pulses when [pulsing]. */
@Composable
fun StatusChip(text: String, color: Color, modifier: Modifier = Modifier, pulsing: Boolean = false) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.15f)).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color, 6.dp, Modifier.pulse(pulsing))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MonoLabel.copy(letterSpacing = 0.2.sp), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Primary action: Crush gradient background, onPrimary text. Disabled is a flat container colour. */
@Composable
fun GradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val shape = RoundedCornerShape(16.dp)
    val bg = if (enabled) Modifier.background(crushGradient(), shape) else Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, shape)
    val fg = if (enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Row(
        modifier.heightIn(min = 48.dp).clip(shape).then(bg).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = fg)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = fg)
    }
}

/** Crush's diagonal "//////" motif as a thin gradient strip. */
@Composable
fun StripeDivider(modifier: Modifier = Modifier, height: Dp = 6.dp) {
    val a = MaterialTheme.colorScheme.primary
    val b = MaterialTheme.colorScheme.secondary
    Canvas(modifier.fillMaxWidth().height(height)) {
        val brush = Brush.horizontalGradient(listOf(a.copy(alpha = 0.55f), b.copy(alpha = 0.55f)))
        val h = size.height
        val step = h * 1.6f
        val w = (h * 0.28f).coerceAtLeast(1.5f)
        var x = -h
        while (x < size.width + h) {
            drawLine(brush, Offset(x, h), Offset(x + h, 0f), strokeWidth = w, cap = StrokeCap.Butt)
            x += step
        }
    }
}

/** "CRUSH" in bold monospace with the Crush gradient, for empty states. */
@Composable
fun CrushWordmark(modifier: Modifier = Modifier) {
    Text(
        "CRUSH", modifier,
        style = TextStyle(
            brush = crushGradient(), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
            fontSize = 28.sp, letterSpacing = 6.sp,
        ),
    )
}

/** Monospace box for command output and similar. */
@Composable
fun CodeBox(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest).padding(12.dp),
        style = CodeStyle, color = MaterialTheme.colorScheme.onSurface,
    )
}
