package io.github.libreluoka.naruru.ui

import android.text.TextUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.scripts.ScriptTriggers
import io.github.libreluoka.naruru.ui.components.ButtonSpinner
import io.github.libreluoka.naruru.ui.components.PackageName
import io.github.libreluoka.naruru.ui.components.ShapeBadge
import io.github.libreluoka.naruru.ui.components.StatusBanner
import io.github.libreluoka.naruru.ui.theme.LuokaShapes
import io.github.libreluoka.naruru.ui.theme.NaruruCorners

enum class PermissionPromptMode { AppAccess, ScriptImport }

enum class PermissionPromptPhase { Prompt, Resolving, Error }

@Immutable
data class PermissionDialogUiState(
    val packageName: String,
    val appLabel: String,
    val userId: Int,
    val phase: PermissionPromptPhase = PermissionPromptPhase.Prompt,
    val icon: ImageBitmap? = null,
    val mode: PermissionPromptMode = PermissionPromptMode.AppAccess,
    val isUpdate: Boolean = false,
    val existingVersion: String = "",
    val incomingVersion: String = "",
    val addedTriggers: List<String> = emptyList(),
)

@Composable
fun PermissionDialogCard(
    state: PermissionDialogUiState,
    onAllow: () -> Unit,
    onDeny: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val importing = state.mode == PermissionPromptMode.ScriptImport
    val colors = MaterialTheme.colorScheme

    Surface(
        modifier = modifier
            .widthIn(min = 280.dp, max = 420.dp)
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 12.dp),
        shape = NaruruCorners.current.prompt,
        color = colors.surfaceContainerHigh,
        tonalElevation = 6.dp,
    ) {
        Column {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                RequesterHeader(state)
                PermissionPromptBody(state)
            }
            if (state.phase != PermissionPromptPhase.Resolving) {
                val failed = state.phase == PermissionPromptPhase.Error
                PermissionActions(
                    failed = failed,
                    importing = importing,
                    replacing = importing && state.isUpdate,
                    onConfirm = if (failed) onRetry else onAllow,
                    onDismiss = if (failed) onCancel else onDeny,
                )
            }
        }
    }
}

@Composable
private fun RequesterHeader(state: PermissionDialogUiState) {
    val importing = state.mode == PermissionPromptMode.ScriptImport
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.padding(
            start = NaruruCorners.current.promptIconInset,
            top = NaruruCorners.current.promptIconInset,
            end = NaruruCorners.current.promptInset,
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.icon != null) {
            Image(
                bitmap = state.icon,
                contentDescription = null,
                modifier = Modifier.size(NaruruCorners.promptIconSize).clip(CircleShape),
            )
        } else {
            ShapeBadge(
                shape = if (importing) LuokaShapes.script else LuokaShapes.permission,
                icon = if (importing) Icons.Rounded.Code else Icons.Rounded.Android,
                containerColor = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                size = NaruruCorners.promptIconSize,
                iconSize = 24.dp,
            )
        }
        Column(Modifier.weight(1f)) {
            PackageName(state.packageName, colors.onSurface)
            if (!importing && state.userId != 0) {
                Text(
                    text = stringResource(R.string.app_user, state.userId),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PermissionPromptBody(state: PermissionDialogUiState) {
    val replacing = state.mode == PermissionPromptMode.ScriptImport && state.isUpdate
    val (titleId, warningId, durationId) = when {
        replacing -> Triple(R.string.script_replace_title, R.string.script_replace_warning, R.string.script_replace_duration)
        state.mode == PermissionPromptMode.ScriptImport ->
            Triple(R.string.script_import_title, R.string.script_import_warning, R.string.script_import_duration)
        else -> Triple(R.string.permission_access_title, R.string.permission_access_warning, R.string.permission_access_duration)
    }
    val importing = state.mode == PermissionPromptMode.ScriptImport
    val colors = MaterialTheme.colorScheme
    val label = state.appLabel.ifBlank { state.packageName }
    Column(
        modifier = Modifier
            .padding(horizontal = NaruruCorners.current.promptInset)
            .padding(top = NaruruCorners.current.promptInset, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = stringResource(titleId, label),
            style = MaterialTheme.typography.titleLarge,
            fontFamily = FontFamily.SansSerif,
            color = colors.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = AnnotatedString.fromHtml(
                stringResource(warningId, TextUtils.htmlEncode(label)),
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurface,
        )
        if (replacing && state.existingVersion.isNotBlank() && state.incomingVersion.isNotBlank()) {
            Text(stringResource(R.string.script_versions, state.existingVersion, state.incomingVersion))
        }
        if (replacing && state.addedTriggers.isNotEmpty()) {
            Text(stringResource(R.string.script_added_triggers))
            for (trigger in state.addedTriggers) {
                val label = addedTriggerLabel(trigger)
                Text(if (label == null) trigger else stringResource(label))
            }
        }
        Text(
            text = stringResource(durationId),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )

        when (state.phase) {
            PermissionPromptPhase.Resolving -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    ButtonSpinner(color = colors.primary)
                    Text(
                        text = stringResource(if (importing) R.string.script_importing else R.string.permission_status_applying),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            PermissionPromptPhase.Error -> {
                StatusBanner(
                    title = stringResource(if (importing) R.string.script_import_failed else R.string.app_status_failed),
                    text = stringResource(if (importing) R.string.script_store_error else R.string.permission_status_failed),
                    isError = true,
                )
            }
            PermissionPromptPhase.Prompt -> Unit
        }
    }
}

@Composable
private fun PermissionActions(importing: Boolean, replacing: Boolean, failed: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val confirmLabel = when {
        failed -> R.string.permission_action_retry
        replacing -> R.string.script_replace
        importing -> R.string.script_import_action_import
        else -> R.string.permission_action_allow
    }
    val dismissLabel = when {
        failed -> R.string.common_cancel
        replacing -> R.string.script_dont_replace
        importing -> R.string.script_import_action_dont_import
        else -> R.string.permission_action_dont_allow
    }
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NaruruCorners.current.promptInset)
            .padding(bottom = NaruruCorners.current.promptInset, top = 10.dp),
        content = {
            if (failed) {
                Button(
                    onClick = onConfirm,
                    shape = NaruruCorners.action,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(confirmLabel))
                }
                OutlinedButton(
                    onClick = onDismiss,
                    shape = NaruruCorners.action,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(dismissLabel))
                }
            } else {
                OutlinedButton(
                    onClick = onConfirm,
                    shape = NaruruCorners.action,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(confirmLabel))
                }
                Button(
                    onClick = onDismiss,
                    shape = NaruruCorners.action,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(dismissLabel))
                }
            }
        },
    ) { buttons, constraints ->
        // Compare the full localized labels, including Material's content padding.
        val gap = 8.dp.roundToPx()
        val width = constraints.maxWidth
        val half = (width - gap) / 2
        val stacked = buttons.any { it.maxIntrinsicWidth(Constraints.Infinity) > half }
        val buttonWidth = if (stacked) width else half
        val (first, second) = buttons.map { it.measure(Constraints.fixedWidth(buttonWidth)) }
        val height = if (stacked) first.height + gap + second.height else maxOf(first.height, second.height)
        layout(width, height) {
            first.placeRelative(0, 0)
            second.placeRelative(width - second.width, height - second.height)
        }
    }
}

internal fun addedTriggerLabel(trigger: String): Int? = when (trigger) {
    ScriptTriggers.ON_START -> R.string.script_start
    ScriptTriggers.ON_UNLOCK -> R.string.script_unlock
    ScriptTriggers.ON_BOOT -> R.string.script_boot
    ScriptTriggers.BACKGROUND -> R.string.script_background
    else -> null
}
