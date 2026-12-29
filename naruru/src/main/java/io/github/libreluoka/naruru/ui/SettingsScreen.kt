package io.github.libreluoka.naruru.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.AdbTcpPolicy
import io.github.libreluoka.naruru.PairingMode
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.ui.components.LuokaSwitch
import io.github.libreluoka.naruru.ui.components.SectionTitle
import io.github.libreluoka.naruru.ui.components.SettingsItemCard
import io.github.libreluoka.naruru.ui.components.ShapeBadge
import io.github.libreluoka.naruru.ui.theme.LuokaShapes
import io.github.libreluoka.naruru.ui.theme.NaruruCorners
import io.github.libreluoka.naruru.ui.theme.SmoothCornerShape

@Composable
fun SettingsScreen(
    state: NaruruUiState,
    actions: NaruruActions,
    onRequestStopServer: (Boolean) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val settings = state.settings
    val sys = state.systemStatus
    val colors = MaterialTheme.colorScheme
    var showPairingModeDialog by rememberSaveable { mutableStateOf(false) }
    var showTvPortDialog by rememberSaveable { mutableStateOf(false) }
    var pendingTvRestartPort by rememberSaveable { mutableStateOf<Int?>(null) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .consumeWindowInsets(contentPadding),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    top = contentPadding.calculateTopPadding() + 4.dp,
                    bottom = contentPadding.calculateBottomPadding() + 24.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BackgroundReminderBanner(
                state = state,
                actions = actions,
                modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
            )

            SectionTitle(stringResource(R.string.settings_startup))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsItemCard(first = true, last = false) {
                    SwitchListItem(
                        icon = Icons.Rounded.Bolt,
                        title = stringResource(R.string.settings_boot_auto_start),
                        description = if (sys.isPrimaryUser) {
                            stringResource(R.string.settings_boot_auto_start_desc)
                        } else {
                            stringResource(R.string.startup_secondary_user_blocked)
                        },
                        checked = settings.bootAutoStart,
                        enabled = sys.isPrimaryUser,
                        onCheckedChange = actions::setBootAutoStart,
                    )
                }
                SettingsItemCard(
                    first = false,
                    last = false,
                    onClick = actions::openStartupDetails,
                ) {
                    SettingsCardRow(
                        leading = {
                            ShapeBadge(
                                icon = Icons.Rounded.Checklist,
                                shape = LuokaShapes.settings,
                                size = NaruruCorners.settingsBadgeSize,
                                iconSize = 20.dp,
                            )
                        },
                        title = stringResource(R.string.settings_startup_details),
                        description = settings.lastBootResult.ifBlank {
                            stringResource(R.string.settings_startup_details_desc)
                        },
                        trailing = {
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant,
                            )
                        },
                    )
                }
                SettingsItemCard(first = false, last = false) {
                    SwitchListItem(
                        icon = Icons.Rounded.Security,
                        title = stringResource(R.string.settings_watchdog),
                        description = if (sys.isPrimaryUser) {
                            stringResource(R.string.settings_watchdog_desc)
                        } else {
                            stringResource(R.string.startup_secondary_user_blocked)
                        },
                        checked = settings.watchdogEnabled,
                        enabled = sys.isPrimaryUser,
                        onCheckedChange = actions::setWatchdogEnabled,
                    )
                }
                SettingsItemCard(first = false, last = true) {
                    SwitchListItem(
                        icon = Icons.Rounded.SystemUpdateAlt,
                        title = stringResource(R.string.settings_auto_update_service),
                        description = if (sys.isPrimaryUser) {
                            stringResource(R.string.settings_auto_update_service_desc)
                        } else {
                            stringResource(R.string.startup_secondary_user_blocked)
                        },
                        checked = settings.autoUpdateService,
                        enabled = sys.isPrimaryUser,
                        onCheckedChange = actions::setAutoUpdateService,
                    )
                }
            }

            SectionTitle(stringResource(R.string.settings_adb_section))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsItemCard(
                    first = true,
                    last = false,
                    onClick = actions::openAdbTcpDetails,
                ) {
                    SettingsCardRow(
                        leading = {
                            ShapeBadge(
                                icon = Icons.Rounded.SettingsEthernet,
                                shape = LuokaShapes.settings,
                                size = NaruruCorners.settingsBadgeSize,
                                iconSize = 20.dp,
                            )
                        },
                        title = stringResource(R.string.settings_adb_tcp),
                        description = when {
                            sys.currentAdbTcpPort > 0 -> stringResource(
                                R.string.settings_adb_tcp_active_desc,
                                sys.currentAdbTcpPort,
                            )
                            settings.adbTcpEnabled -> stringResource(R.string.settings_adb_tcp_enabled_idle_desc)
                            else -> stringResource(R.string.settings_adb_tcp_desc)
                        },
                        trailing = {
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant,
                            )
                        },
                    )
                }
                SettingsItemCard(first = false, last = false) {
                    SwitchListItem(
                        icon = Icons.Rounded.WifiOff,
                        title = stringResource(R.string.settings_disable_wireless_after_start),
                        description = stringResource(
                            if (sys.hasWriteSecureSettings) {
                                R.string.settings_disable_wireless_after_start_desc
                            } else {
                                R.string.settings_disable_wireless_permission_hint
                            },
                        ),
                        checked = settings.disableWirelessAfterStart,
                        onCheckedChange = actions::setDisableWirelessAfterStart,
                    )
                }
                if (sys.isTvDevice) {
                    SettingsItemCard(
                        first = false,
                        last = false,
                        onClick = actions::openAccessibilitySettings,
                    ) {
                        SettingsCardRow(
                            leading = {
                                ShapeBadge(
                                    icon = Icons.Rounded.AccessibilityNew,
                                    shape = LuokaShapes.settings,
                                    size = NaruruCorners.settingsBadgeSize,
                                    iconSize = 20.dp,
                                )
                            },
                            title = stringResource(R.string.settings_tv_pairing_accessibility),
                            description = stringResource(R.string.settings_tv_pairing_accessibility_desc),
                            trailing = {
                                Icon(
                                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = colors.onSurfaceVariant,
                                )
                            },
                        )
                    }
                    SettingsItemCard(
                        first = false,
                        last = true,
                        onClick = { showTvPortDialog = true },
                    ) {
                        SettingsCardRow(
                            leading = {
                                ShapeBadge(
                                    icon = Icons.Rounded.Tv,
                                    shape = LuokaShapes.settings,
                                    size = NaruruCorners.settingsBadgeSize,
                                    iconSize = 20.dp,
                                )
                            },
                            title = stringResource(R.string.settings_tv_tcp_port),
                            description = stringResource(
                                R.string.settings_tv_tcp_port_desc,
                                settings.tvTcpPort,
                            ),
                            trailing = {
                                Icon(
                                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = colors.onSurfaceVariant,
                                )
                            },
                        )
                    }
                } else {
                    SettingsItemCard(
                        first = false,
                        last = true,
                        onClick = { showPairingModeDialog = true },
                    ) {
                        SettingsCardRow(
                            leading = {
                                ShapeBadge(
                                    icon = Icons.Rounded.NotificationsActive,
                                    shape = LuokaShapes.settings,
                                    size = NaruruCorners.settingsBadgeSize,
                                    iconSize = 20.dp,
                                )
                            },
                            title = stringResource(R.string.settings_pairing_mode),
                            description = stringResource(
                                if (settings.pairingMode == PairingMode.Notification) {
                                    R.string.pairing_mode_notification
                                } else {
                                    R.string.pairing_mode_dialog
                                },
                            ),
                            trailing = {
                                Icon(
                                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = colors.onSurfaceVariant,
                                )
                            },
                        )
                    }
                }
            }

            SectionTitle(stringResource(R.string.settings_diagnostics))
            SettingsItemCard(
                first = true,
                last = true,
                onClick = { actions.setLogSheetVisible(true) },
            ) {
                SettingsCardRow(
                    leading = {
                        ShapeBadge(
                            icon = Icons.Outlined.Description,
                            shape = LuokaShapes.settings,
                            size = NaruruCorners.settingsBadgeSize,
                            iconSize = 20.dp,
                        )
                    },
                    title = stringResource(R.string.tools_diagnostics),
                    description = stringResource(R.string.tools_diagnostics_desc),
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = colors.onSurfaceVariant,
                        )
                    },
                )
            }

            if (state.server.connected) {
                SectionTitle(stringResource(R.string.settings_server_control))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SettingsItemCard(
                        first = true,
                        last = false,
                        enabled = !state.stopping,
                        onClick = { onRequestStopServer(false) },
                    ) {
                        SettingsCardRow(
                            leading = {
                                ShapeBadge(
                                    icon = Icons.Rounded.PowerSettingsNew,
                                    shape = LuokaShapes.stopped,
                                    containerColor = colors.errorContainer,
                                    contentColor = colors.onErrorContainer,
                                    size = NaruruCorners.settingsBadgeSize,
                                    iconSize = 20.dp,
                                )
                            },
                            title = stringResource(R.string.settings_stop_server),
                            titleColor = colors.error,
                            description = stringResource(R.string.settings_stop_server_desc),
                        )
                    }
                    SettingsItemCard(
                        first = false,
                        last = true,
                        enabled = !state.stopping,
                        onClick = { onRequestStopServer(true) },
                    ) {
                        SettingsCardRow(
                            leading = {
                                ShapeBadge(
                                    icon = Icons.Rounded.DeleteOutline,
                                    shape = LuokaShapes.stopped,
                                    containerColor = colors.errorContainer,
                                    contentColor = colors.onErrorContainer,
                                    size = NaruruCorners.settingsBadgeSize,
                                    iconSize = 20.dp,
                                )
                            },
                            title = stringResource(R.string.clear_stop),
                            titleColor = colors.error,
                            description = stringResource(R.string.clear_desc),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (showPairingModeDialog) {
        AlertDialog(
            onDismissRequest = { showPairingModeDialog = false },
            shape = SmoothCornerShape(36.dp),
            title = { Text(stringResource(R.string.settings_pairing_mode)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    PortModeRow(
                        first = true,
                        last = false,
                        title = stringResource(R.string.pairing_mode_notification),
                        description = stringResource(R.string.pairing_mode_notification_desc),
                        selected = settings.pairingMode == PairingMode.Notification,
                        onClick = {
                            actions.setPairingMode(PairingMode.Notification)
                            showPairingModeDialog = false
                        },
                    )
                    PortModeRow(
                        first = false,
                        last = true,
                        title = stringResource(R.string.pairing_mode_dialog),
                        description = stringResource(R.string.pairing_mode_dialog_desc),
                        selected = settings.pairingMode == PairingMode.Dialog,
                        onClick = {
                            actions.setPairingMode(PairingMode.Dialog)
                            showPairingModeDialog = false
                        },
                    )
                }
            },
            confirmButton = {
                FilledTonalButton(onClick = { showPairingModeDialog = false }) {
                    Text(stringResource(R.string.common_close))
                }
            },
        )
    }

    if (showTvPortDialog) {
        PortInputDialog(
            title = stringResource(R.string.settings_tv_tcp_port),
            initialPort = settings.tvTcpPort,
            onConfirm = { newPort ->
                showTvPortDialog = false
                val shouldRestart = AdbTcpPolicy.shouldPromptRestartOnTvPortChange(
                    newPort = newPort,
                    currentActivePort = sys.currentAdbTcpPort,
                    serverRunningAsShell = state.server.connected && state.server.uid == 2000,
                )
                if (shouldRestart) {
                    pendingTvRestartPort = newPort
                } else {
                    actions.setTvTcpPort(newPort, restartNow = false)
                }
            },
            onDismiss = { showTvPortDialog = false },
        )
    }

    pendingTvRestartPort?.let { newPort ->
        AlertDialog(
            onDismissRequest = { pendingTvRestartPort = null },
            shape = SmoothCornerShape(36.dp),
            title = { Text(stringResource(R.string.tv_tcp_restart_dialog_title)) },
            text = { Text(stringResource(R.string.tv_tcp_restart_dialog_body, newPort)) },
            confirmButton = {
                Button(
                    onClick = {
                        pendingTvRestartPort = null
                        actions.setTvTcpPort(newPort, restartNow = true)
                    },
                ) { Text(stringResource(R.string.tv_tcp_restart_now)) }
            },
            dismissButton = {
                FilledTonalButton(
                    onClick = {
                        pendingTvRestartPort = null
                        actions.setTvTcpPort(newPort, restartNow = false)
                    },
                ) { Text(stringResource(R.string.tv_tcp_save_only)) }
            },
        )
    }
}

@Composable
internal fun SettingsCardRow(
    leading: @Composable () -> Unit,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = NaruruCorners.settingsRowMinHeight)
            .padding(
                start = NaruruCorners.settingsBadgeInset,
                end = NaruruCorners.settingsSwitchInset,
                top = NaruruCorners.settingsBadgeInset,
                bottom = NaruruCorners.settingsBadgeInset,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = titleColor)
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

@Composable
internal fun SwitchListItem(
    icon: ImageVector,
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    SettingsCardRow(
        modifier = Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        leading = {
            ShapeBadge(
                icon = icon,
                shape = LuokaShapes.settings,
                size = NaruruCorners.settingsBadgeSize,
                iconSize = 20.dp,
            )
        },
        title = title,
        description = description,
        trailing = {
            LuokaSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
        },
    )
}
