package io.github.libreluoka.naruru.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import io.github.libreluoka.naruru.ui.theme.NaruruTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.ui.theme.NaruruCorners

private val HomeMaxWidth = 640.dp

@Composable
internal fun ConnectionCheck(waiting: Boolean, onSkip: () -> Unit) {
    NaruruTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(
                Modifier.safeDrawingPadding().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                val checkingDesc = stringResource(R.string.check_service)
                CircularProgressIndicator(
                    Modifier.size(32.dp).semantics { contentDescription = checkingDesc },
                )
                if (waiting) {
                    Spacer(Modifier.height(16.dp))
                    Text(checkingDesc)
                    TextButton(onClick = onSkip, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.show_methods))
                    }
                }
            }
        }
    }
}

@Composable
fun HomeScreen(
    state: NaruruUiState,
    actions: NaruruActions,
    active: Boolean,
    onSelect: (StartMethod) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedContent(
        targetState = state.server.connected,
        modifier = modifier.fillMaxSize(),
        transitionSpec = {
            val direction = if (targetState) 1 else -1
            (fadeIn(tween(200)) + slideInHorizontally(tween(260)) { it * direction / 6 }) togetherWith
                (fadeOut(tween(150)) + slideOutHorizontally(tween(200)) { -it * direction / 8 })
        },
        label = "service-status",
    ) { connected ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            if (connected) {
                Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
                    RunningBanner(state, onStop)
                    BackgroundReminderBanner(
                        state = state,
                        actions = actions,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    ServiceLogView(
                        state, actions::copyText, modifier = Modifier.weight(1f), active = active,
                        onOpenFullLogs = { actions.setLogSheetVisible(true) },
                        onOpenScript = actions::openScript,
                    )
                }
            } else {
                StartMenu(state, actions, onSelect, onOpenLogs = { actions.setLogSheetVisible(true) })
            }
        }
    }
}

@Composable
private fun RunningBanner(state: NaruruUiState, onStop: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onStop,
        enabled = !state.stopping,
        shape = NaruruCorners.card,
        color = colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.home_running_banner),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    stringResource(if (state.stopping) R.string.home_stopping else R.string.home_tap_stop),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.Rounded.PowerSettingsNew,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StartMenu(
    state: NaruruUiState,
    actions: NaruruActions,
    onSelect: (StartMethod) -> Unit,
    onOpenLogs: () -> Unit,
) {
    val preferred = state.settings.preferredMethod
    val order = listOf(preferred) + StartMethod.entries.filterNot { it == preferred }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.widthIn(max = HomeMaxWidth).fillMaxSize().verticalScroll(rememberScrollState())
            .padding(top = 32.dp, bottom = 24.dp),
    ) {
        Text(stringResource(R.string.home_start_via),
            Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).semantics { heading() },
            style = MaterialTheme.typography.displaySmall)
        BackgroundReminderBanner(
            state = state,
            actions = actions,
            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
        )
        order.forEachIndexed { index, method ->
            if (index > 0) {
                HorizontalDivider(Modifier.padding(start = 64.dp), color = colors.outlineVariant)
            }
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { onSelect(method) }
                    .heightIn(min = 68.dp).padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val icon = when (method) {
                    StartMethod.Wireless -> Icons.Rounded.Wifi
                    StartMethod.Root -> Icons.Rounded.Tag
                    StartMethod.Computer -> Icons.Rounded.Computer
                }
                Icon(icon, null, Modifier.size(26.dp))
                Text(stringResource(method.title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.outline)
            }
        }
        if (state.server.diagnostics.isNotBlank()) {
            val staleManager = state.server.diagnostics.contains("is not the current trusted manager uid")
            Surface(
                shape = NaruruCorners.card,
                color = colors.errorContainer,
                contentColor = colors.onErrorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 24.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Column(
                    modifier = Modifier.padding(start = 18.dp, end = 12.dp, top = 16.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(
                            stringResource(
                                if (staleManager) R.string.hero_stale_server
                                else R.string.hero_connection_problem,
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    Text(
                        stringResource(
                            if (staleManager) R.string.home_stale_server_recovery
                            else R.string.home_connection_recovery,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onErrorContainer.copy(alpha = 0.88f),
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(
                            onClick = onOpenLogs,
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.tools_diagnostics))
                        }
                    }
                }
            }
        }
    }
}

internal val StartMethod.title: Int
    get() = when (this) {
        StartMethod.Root -> R.string.home_root_title
        StartMethod.Wireless -> R.string.method_wireless
        StartMethod.Computer -> R.string.home_another_device
    }

@Composable
internal fun AppsHeader(
    state: NaruruUiState,
    progress: () -> Float,
    showingApps: Boolean,
    onOpenSettings: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val destination = stringResource(if (showingApps) R.string.apps_go_home else R.string.apps_title)
    Surface(
        color = colors.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(contentAlignment = Alignment.Center) {
            val compact = maxWidth < 300.dp * LocalDensity.current.fontScale
            Row(
                modifier = Modifier.widthIn(max = HomeMaxWidth).fillMaxWidth()
                    .padding(end = 8.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(role = Role.Button, onClick = onClick)
                        .semantics { onClick(label = destination, action = null) }
                        .heightIn(min = 48.dp)
                        .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val context = LocalContext.current
                    val iconSizePx = with(LocalDensity.current) { 36.dp.roundToPx() }.coerceAtLeast(1)
                    val appIcon = remember(context, iconSizePx) {
                        context.getDrawable(R.mipmap.ic_launcher)?.let { drawable ->
                            val bitmap = Bitmap.createBitmap(iconSizePx, iconSizePx, Bitmap.Config.ARGB_8888)
                            val previousBounds = drawable.copyBounds()
                            drawable.setBounds(0, 0, iconSizePx, iconSizePx)
                            drawable.draw(Canvas(bitmap))
                            drawable.setBounds(previousBounds)
                            bitmap.asImageBitmap()
                        }
                    }
                    if (appIcon != null) {
                        Image(
                            bitmap = appIcon,
                            contentDescription = null,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.brand_name), style = MaterialTheme.typography.titleMedium)
                        val visibleCount = if (state.server.connected) {
                            state.totalItemCount
                        } else {
                            state.scripts.size + state.apps.count { it.grant == GrantState.Allowed || it.grant == GrantState.Denied }
                        }
                        val showCount = state.server.connected || visibleCount > 0
                        Text(
                            text = if (showCount && compact) {
                                stringResource(R.string.home_count_short, visibleCount)
                            } else if (showCount) {
                                stringResource(R.string.home_items, visibleCount)
                            } else if (compact) {
                                stringResource(R.string.apps_short)
                            } else {
                                stringResource(R.string.apps_title)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = stringResource(R.string.settings_title),
                        tint = colors.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.graphicsLayer { rotationZ = 180f * progress() },
                )
            }
        }
    }
}
