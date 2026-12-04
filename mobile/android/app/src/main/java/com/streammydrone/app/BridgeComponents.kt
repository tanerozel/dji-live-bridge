package com.streammydrone.app

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.BoxWithConstraints

@Composable
internal fun BridgeCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(20.dp),
    verticalSpacing: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = BridgeTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.card,
        contentColor = colors.text,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(verticalSpacing),
            content = content,
        )
    }
}

@Composable
internal fun PulsingDot(color: Color, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    val alpha = rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900), RepeatMode.Reverse),
        label = "pulseAlpha",
    )
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer { this.alpha = alpha.value }
            .background(color, CircleShape),
    )
}

@Composable
internal fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
            text = title,
            style = MaterialTheme.typography.titleSmall,
        )
        trailing?.invoke()
    }
}

/** Soft accent box for short explanations (desktop .callout). */
@Composable
internal fun TipBox(text: String, modifier: Modifier = Modifier, icon: ImageVector = Icons.Rounded.Lightbulb) {
    val colors = BridgeTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = colors.accentSoft,
        contentColor = colors.onAccentSoft,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun AlertBanner(title: String, modifier: Modifier = Modifier, message: String? = null) {
    val colors = BridgeTheme.colors
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
        shape = MaterialTheme.shapes.small,
        color = colors.dangerSoft,
        contentColor = colors.dangerText,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, modifier = Modifier.size(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                message?.let { Text(text = it, style = MaterialTheme.typography.bodyMedium, color = colors.text) }
            }
        }
    }
}

@Composable
internal fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    containerColor: Color? = null,
    contentColor: Color = Color.White,
) {
    val colors = BridgeTheme.colors
    Button(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp),
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor ?: colors.action,
            contentColor = contentColor,
            disabledContainerColor = colors.fieldStrong,
            disabledContentColor = colors.muted,
        ),
    ) {
        icon?.let {
            Icon(it, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text = text, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
internal fun DetailRow(label: String, value: String) {
    val colors = BridgeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            modifier = Modifier.weight(1f),
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.muted,
        )
        Text(
            modifier = Modifier.weight(1f),
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
        )
    }
}

/** One choice in a list of them, with an optional line under its name saying what it means. */
@Composable
internal fun ChoiceRow(label: String, hint: String?, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val colors = BridgeTheme.colors
    val shape = MaterialTheme.shapes.small
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) colors.accentSoft else colors.field)
            .border(1.dp, if (selected) colors.accent else colors.border, shape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            colors = RadioButtonDefaults.colors(selectedColor = colors.accent, unselectedColor = colors.faint),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = colors.text)
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.muted) }
        }
    }
}

/** The colour a platform's settings screen marks its choices and its Save button with. */
internal data class PlatformAccent(val fill: Color, val onFill: Color)

@Composable
internal fun platformAccent(kind: DestinationKind): PlatformAccent {
    val colors = BridgeTheme.colors
    return when (kind) {
        DestinationKind.FACEBOOK -> PlatformAccent(Color(0xFF0866FF), Color.White)
        // YouTube's own controls are near-black on light and near-white on dark.
        else -> PlatformAccent(colors.text, colors.background)
    }
}

/**
 * A few short choices side by side in one pill, so a settings screen fits without scrolling.
 * Nothing is chosen while [selected] is null. The labels stay on one line: on a narrow phone the
 * icons go first, then the text shrinks a little, and only a label that still does not fit wraps.
 */
@Composable
internal fun <T> SegmentedChoice(
    options: List<T>,
    selected: T?,
    enabled: Boolean,
    accent: PlatformAccent,
    label: @Composable (T) -> String,
    icon: ((T) -> ImageVector)? = null,
    onSelect: (T) -> Unit,
) {
    val colors = BridgeTheme.colors
    val pill = RoundedCornerShape(percent = 50)
    val labels = options.map { label(it) }
    val measurer = rememberTextMeasurer()
    val baseStyle = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Room for one label: the row less its own padding and the gaps, shared equally.
        val segment = (maxWidth - 8.dp - 4.dp * (options.size - 1)) / options.size - 12.dp
        fun fits(size: TextUnit, room: Dp) = labels.all { text ->
            val width = measurer.measure(text, baseStyle.copy(fontSize = size), maxLines = 1, softWrap = false).size.width
            with(density) { width.toDp() } <= room
        }
        val sizes = listOf(baseStyle.fontSize, baseStyle.fontSize * 0.93f, baseStyle.fontSize * 0.86f)
        val withIcons = icon != null && sizes.firstOrNull { fits(it, segment - 22.dp) } != null
        val room = if (withIcons) segment - 22.dp else segment
        val fontSize = sizes.firstOrNull { fits(it, room) } ?: sizes.last()
        val oneLine = fits(fontSize, room)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .clip(pill)
                .background(colors.field)
                .border(1.dp, colors.border, pill)
                .padding(4.dp)
                .selectableGroup()
                .alpha(if (enabled) 1f else 0.5f),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEachIndexed { index, option ->
                val chosen = option == selected
                val content = if (chosen) accent.onFill else colors.text
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .heightIn(min = 44.dp)
                        .clip(pill)
                        .background(if (chosen) accent.fill else Color.Transparent)
                        .selectable(selected = chosen, enabled = enabled, role = Role.RadioButton) { onSelect(option) }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (withIcons) {
                        Icon(icon!!(option), contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = labels[index],
                        style = baseStyle.copy(fontSize = fontSize),
                        color = content,
                        textAlign = TextAlign.Center,
                        maxLines = if (oneLine) 1 else 2,
                        softWrap = !oneLine,
                    )
                }
            }
        }
    }
}

/** One group of settings: an icon, a title and a line saying what it does, then the control. */
@Composable
internal fun SettingsBlock(icon: ImageVector, title: String, subtitle: String? = null, content: @Composable () -> Unit) {
    val colors = BridgeTheme.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier.size(40.dp).background(colors.field, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = colors.text, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = colors.text, modifier = Modifier.semantics { heading() })
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.muted) }
            }
        }
        content()
    }
}

/** The thin line between two [SettingsBlock]s. */
@Composable
internal fun SectionDivider() {
    HorizontalDivider(color = BridgeTheme.colors.border)
}

/**
 * A platform screen's heading. Before an account is connected it explains what connecting does;
 * after that it is one row, the platform's tile beside its name, over a soft wave.
 */
@Composable
internal fun PlatformHeader(kind: DestinationKind, name: String, help: String, subtitle: String, compact: Boolean) {
    val colors = BridgeTheme.colors
    if (compact) {
        val wave = Brush.verticalGradient(listOf(colors.border.copy(alpha = 0.55f), colors.border.copy(alpha = 0f)))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    // A soft band that rises to the right and fades out downwards, under the name.
                    val path = Path().apply {
                        moveTo(0f, size.height * 0.62f)
                        cubicTo(size.width * 0.35f, size.height * 1.05f, size.width * 0.62f, size.height * 0.05f, size.width, size.height * 0.18f)
                        lineTo(size.width, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                    drawPath(path, wave)
                }
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlatformTile(kind, size = 48.dp)
            Spacer(Modifier.width(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = MaterialTheme.typography.headlineSmall, color = colors.text, modifier = Modifier.semantics { heading() })
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.muted)
            }
        }
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            PlatformTile(kind, size = 64.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, style = MaterialTheme.typography.headlineSmall, color = colors.text, modifier = Modifier.semantics { heading() })
                Text(help, style = MaterialTheme.typography.bodyMedium, color = colors.muted, textAlign = TextAlign.Center)
            }
        }
    }
}

/** Steps in order, each after a round number. */
@Composable
internal fun NumberedSteps(steps: List<String>, modifier: Modifier = Modifier) {
    val colors = BridgeTheme.colors
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        steps.forEachIndexed { index, step ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .background(colors.accentSoft, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("${index + 1}", style = MaterialTheme.typography.labelMedium, color = colors.onAccentSoft)
                }
                Text(
                    text = step,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.text,
                    modifier = Modifier
                        .weight(1f)
                        .padding(top = 2.dp),
                )
            }
        }
    }
}

/** Splits a translated "1. …\n2. …" text into its steps, without their numbers. */
internal fun numberedLines(text: String): List<String> =
    text.split('\n').map { it.replace(STEP_NUMBER, "").trim() }.filter { it.isNotEmpty() }

private val STEP_NUMBER = Regex("""^\s*[\p{Nd}]+\s*[.)、．]\s*""")
