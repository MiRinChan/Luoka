package io.github.libreluoka.naruru.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.ui.theme.LuokaShapes
import io.github.libreluoka.naruru.ui.theme.MonoFontFamily
import io.github.libreluoka.naruru.ui.theme.MonoSizes
import io.github.libreluoka.naruru.ui.theme.NaruruCorners
import kotlinx.coroutines.delay

@Composable
fun settingsCanvasColor(): Color {
    val colors = MaterialTheme.colorScheme
    return if (colors.surface.luminance() > 0.5f) colors.surfaceContainer else colors.surface
}

@Composable
fun settingsCardColor(): Color {
    val colors = MaterialTheme.colorScheme
    return if (colors.surface.luminance() > 0.5f) colors.surfaceContainerLowest else colors.surfaceContainer
}

/** Material 3 Expressive segmented card matching Android 16/17 Settings rows. */
@Composable
fun SettingsItemCard(
    first: Boolean,
    last: Boolean,
    modifier: Modifier = Modifier,
    containerColor: Color = settingsCardColor(),
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = NaruruCorners.current.settingsGroup(first, last)
    val colors = CardDefaults.cardColors(
        containerColor = containerColor,
        disabledContainerColor = containerColor,
    )
    if (onClick != null) {
        Card(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            content = content,
        )
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            content = content,
        )
    }
}

/** Material 3 Expressive switch with full-size thumb and check/close glyphs. */
@Composable
fun LuokaSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    // Material draws the thumb and handles input. Its track has a fixed capsule shape.
    val colors = SwitchDefaults.colors()
    val track = when {
        enabled && checked -> colors.checkedTrackColor
        enabled -> colors.uncheckedTrackColor
        checked -> colors.disabledCheckedTrackColor
        else -> colors.disabledUncheckedTrackColor
    }
    val border = when {
        enabled && checked -> colors.checkedBorderColor
        enabled -> colors.uncheckedBorderColor
        checked -> colors.disabledCheckedBorderColor
        else -> colors.disabledUncheckedBorderColor
    }
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(52.dp, NaruruCorners.switchRadius * 2)
                .background(track, NaruruCorners.switchTrack)
                .border(2.dp, border, NaruruCorners.switchTrack),
        )
        Switch(
            modifier = modifier,
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = colors.copy(
                checkedTrackColor = Color.Transparent,
                uncheckedTrackColor = Color.Transparent,
                disabledCheckedTrackColor = Color.Transparent,
                disabledUncheckedTrackColor = Color.Transparent,
                checkedBorderColor = Color.Transparent,
                uncheckedBorderColor = Color.Transparent,
                disabledCheckedBorderColor = Color.Transparent,
                disabledUncheckedBorderColor = Color.Transparent,
            ),
            enabled = enabled,
            thumbContent = {
                Icon(
                    imageVector = if (checked) Icons.Rounded.Check else Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier.size(SwitchDefaults.IconSize),
                )
            },
        )
    }
}

@Composable
fun LuokaCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    shape: Shape = NaruruCorners.current.card,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = CardDefaults.cardColors(containerColor = containerColor)
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            content = content,
        )
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            content = content,
        )
    }
}

@Composable
fun ShapeBadge(
    icon: ImageVector,
    shape: Shape = LuokaShapes.running,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    iconSize: Dp = 22.dp,
) {
    Surface(
        modifier = modifier.size(size),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(iconSize))
        }
    }
}

/** Group label above a Settings card. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .padding(start = 14.dp, top = 8.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

/** Prefer breaks at package boundaries while keeping the original identifier for speech. */
@Composable
fun PackageName(name: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text = name.replace(".", ".\u200B"),
        style = MaterialTheme.typography.bodySmall,
        color = color,
        modifier = Modifier.clearAndSetSemantics { contentDescription = name },
    )
}

/** Selectable monospace block for commands and short snippets. */
@Composable
fun CodeBlock(
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    padding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = NaruruCorners.inset,
        color = containerColor,
    ) {
        SelectionContainer {
            Text(
                text = text,
                fontFamily = MonoFontFamily,
                fontSize = MonoSizes.body,
                lineHeight = MonoSizes.line,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(padding),
            )
        }
    }
}

/** Inline status message announced politely by screen readers when it updates. */
@Composable
fun StatusBanner(
    text: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    title: String? = null,
) {
    val container = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val content = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = NaruruCorners.inset,
        color = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = if (isError) Icons.Rounded.ErrorOutline else Icons.Rounded.Info,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (title != null) {
                    Text(text = title, style = MaterialTheme.typography.labelLarge)
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** Copies on tap, then shows a check mark and "Copied" for two seconds. */
@Composable
fun CopyButton(
    label: String,
    onCopy: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var copiedTick by remember { mutableIntStateOf(0) }
    var showCopied by remember { mutableStateOf(false) }
    LaunchedEffect(copiedTick) {
        if (copiedTick == 0) return@LaunchedEffect
        showCopied = true
        delay(COPIED_FEEDBACK_MS)
        showCopied = false
    }
    FilledTonalButton(
        shape = NaruruCorners.action,
        enabled = enabled,
        onClick = {
            onCopy()
            copiedTick++
        },
        modifier = modifier.heightIn(min = 48.dp),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    ) {
        AnimatedContent(
            targetState = enabled && showCopied,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "copy-feedback",
        ) { copied ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(if (copied) stringResource(R.string.copied) else label)
            }
        }
    }
}

/** Small inline spinner sized for buttons and action rows. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ButtonSpinner(color: Color = MaterialTheme.colorScheme.onPrimary) {
    LoadingIndicator(
        modifier = Modifier.size(22.dp),
        color = color,
    )
}

private const val COPIED_FEEDBACK_MS = 2_000L
