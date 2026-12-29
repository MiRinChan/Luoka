package io.github.libreluoka.naruru.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.ui.components.LuokaSwitch
import io.github.libreluoka.naruru.ui.components.PackageName
import io.github.libreluoka.naruru.ui.components.ShapeBadge
import io.github.libreluoka.naruru.ui.theme.LuokaShapes
import io.github.libreluoka.naruru.ui.theme.NaruruCorners
import io.github.libreluoka.naruru.ui.theme.SmoothCornerShape

private val AppRowInset = 16.dp
private val AppRowGap = 12.dp
private val AppIconSize = 36.dp
private val AppTextStart = AppRowInset + AppIconSize + AppRowGap
private val AppsMaxWidth = 720.dp

@Composable
fun AppsScreen(
    state: NaruruUiState,
    actions: NaruruActions,
    onGoHome: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    fadeHeight: Dp = 90.dp,
) {
    val screenModifier = modifier
        .fillMaxSize()
        .consumeWindowInsets(contentPadding)
    val connected = state.server.connected
    val visibleApps = remember(connected, state.apps) {
        if (connected) {
            state.apps
        } else {
            state.apps.filter { it.grant == GrantState.Allowed || it.grant == GrantState.Denied }
        }
    }

    Box(screenModifier, contentAlignment = Alignment.TopCenter) {
        val list = rememberLazyListState()
        LazyColumn(
            state = list,
            modifier = Modifier
                .widthIn(max = AppsMaxWidth)
                .fillMaxSize()
                .bottomBlur(fadeHeight, MaterialTheme.colorScheme.surface) { list.canScrollForward },
            contentPadding = PaddingValues(
                start = 0.dp,
                end = 0.dp,
                top = contentPadding.calculateTopPadding() + 8.dp,
                bottom = contentPadding.calculateBottomPadding() + fadeHeight + 88.dp,
            ),
        ) {
            if (state.scripts.isEmpty() && visibleApps.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        connected = connected,
                        onGoHome = onGoHome,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            itemsIndexed(state.scripts, key = { _, script -> "script:${script.id}" }) { index, script ->
                if (index > 0) ItemDivider()
                ItemRow(
                    script.name, script.id, script.enabled,
                    onToggle = { actions.setScriptEnabled(script, it) },
                    icon = { ScriptIcon(script, AppIconSize) },
                ) {
                    ItemAction(
                        Icons.Rounded.PlayArrow,
                        R.string.item_open,
                        enabled = script.enabled,
                    ) { actions.openScript(script.id) }
                    ItemAction(Icons.Outlined.Info, R.string.item_details) { actions.openScriptDetails(script.id) }
                    ItemAction(Icons.Rounded.DeleteOutline, R.string.item_delete) { actions.deleteScript(script.id) }
                }
            }
            itemsIndexed(visibleApps, key = { _, app -> app.key }) { index, app ->
                if (index > 0 || state.scripts.isNotEmpty()) ItemDivider()
                val updating = connected && app.applyState == GrantApplyState.Pending
                val failed = connected && app.applyState == GrantApplyState.Error
                val caption = listOfNotNull(
                    if (app.userId != 0) stringResource(R.string.app_user, app.userId) else null,
                    when {
                        updating -> stringResource(R.string.app_status_updating)
                        failed -> stringResource(R.string.app_status_failed)
                        else -> null
                    },
                ).joinToString(" · ")
                ItemRow(
                    app.label, app.packageName, app.grant == GrantState.Allowed,
                    onToggle = { actions.setGrant(app, it) },
                    icon = { AppIcon(app, Modifier) },
                    caption = caption, failed = failed, enabled = !updating,
                ) {
                    ItemAction(Icons.AutoMirrored.Rounded.OpenInNew, R.string.item_open) { actions.openApp(app) }
                    ItemAction(Icons.Outlined.Info, R.string.item_details) { actions.openAppDetails(app) }
                    ItemAction(Icons.Rounded.DeleteOutline, R.string.item_uninstall) { actions.uninstallApp(app) }
                }
            }
        }
        FloatingActionButton(
            onClick = actions::importScript,
            modifier = Modifier.align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp),
            shape = SmoothCornerShape(16.dp),
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 2.dp),
        ) {
            Icon(Icons.Rounded.Add, stringResource(R.string.script_import))
        }
    }
}

@Composable
private fun ItemDivider() {
    HorizontalDivider(Modifier.padding(start = AppTextStart, end = AppRowInset),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .52f))
}

@Composable
private fun ItemRow(
    title: String,
    id: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
    icon: @Composable () -> Unit,
    caption: String = "",
    failed: Boolean = false,
    enabled: Boolean = true,
    actions: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = AppRowInset),
            horizontalArrangement = Arrangement.spacedBy(AppRowGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.align(Alignment.Top).padding(top = 4.dp)) { icon() }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                PackageName(id)
                if (caption.isNotEmpty()) {
                    Text(caption, style = MaterialTheme.typography.bodySmall,
                        color = if (failed) colors.error else colors.onSurfaceVariant)
                }
            }
            LuokaSwitch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.semantics { contentDescription = title },
            )
        }
        FlowRow(Modifier.padding(start = AppTextStart, end = AppRowInset),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) { actions() }
    }
}

@Composable
private fun ItemAction(
    icon: ImageVector,
    label: Int,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tint = if (enabled) colors.onSurfaceVariant else colors.onSurface.copy(alpha = 0.38f)
    Row(
        Modifier
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(16.dp), tint = tint)
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AppIcon(app: AuthorizedAppItem, modifier: Modifier) {
    val icon = app.icon
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            modifier = modifier
                .size(AppIconSize)
                .clip(NaruruCorners.inset),
        )
    } else {
        Surface(
            modifier = modifier.size(AppIconSize),
            shape = NaruruCorners.inset,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Android, contentDescription = null, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun EmptyState(
    connected: Boolean,
    onGoHome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ShapeBadge(icon = Icons.Rounded.Apps, shape = LuokaShapes.settings, size = 56.dp)
            Text(
                text = stringResource(R.string.apps_empty_title),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(if (connected) R.string.apps_empty_body else R.string.apps_offline_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (!connected) {
                FilledTonalButton(
                    onClick = onGoHome,
                    modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.apps_go_home))
                }
            }
        }
    }
}

@Composable
internal fun ScriptIcon(script: ScriptItem, size: Dp) {
    if (script.icon != null) {
        Image(script.icon, null, Modifier.size(size).clip(NaruruCorners.inset))
    } else {
        ShapeBadge(Icons.Rounded.Code, LuokaShapes.script, size = size, iconSize = 20.dp)
    }
}
