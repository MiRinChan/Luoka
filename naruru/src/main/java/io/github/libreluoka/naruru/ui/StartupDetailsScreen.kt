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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.PhonelinkSetup
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.LastStartMethod
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.ui.components.SectionTitle
import io.github.libreluoka.naruru.ui.components.SettingsItemCard
import io.github.libreluoka.naruru.ui.components.ShapeBadge
import io.github.libreluoka.naruru.ui.theme.LuokaShapes
import io.github.libreluoka.naruru.ui.theme.NaruruCorners

/**
 * Reminder shown in Settings when background features
 * (boot start or Watchdog) are enabled while battery optimization or notifications are restricted.
 */
@Composable
internal fun BackgroundReminderBanner(
    state: NaruruUiState,
    actions: NaruruActions,
    modifier: Modifier = Modifier,
) {
    val reminders = state.backgroundReminders
    if (!reminders.showBatteryWarning && !reminders.showNotificationWarning) return
    val colors = MaterialTheme.colorScheme
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (reminders.showBatteryWarning) {
            Surface(
                shape = NaruruCorners.current.card,
                color = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.BatteryAlert, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(
                            stringResource(R.string.reminder_battery_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    Text(
                        stringResource(R.string.reminder_battery_body),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(
                            shape = NaruruCorners.action,
                            onClick = actions::openBatteryOptimizationSettings,
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSecondaryContainer),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.reminder_open_settings))
                        }
                    }
                }
            }
        }
        if (reminders.showNotificationWarning) {
            Surface(
                shape = NaruruCorners.current.card,
                color = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.NotificationsOff, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(
                            stringResource(R.string.reminder_notifications_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    Text(
                        stringResource(R.string.reminder_notifications_body),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(
                            shape = NaruruCorners.action,
                            onClick = actions::openNotificationChannelSettings,
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSecondaryContainer),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.reminder_open_notification_settings))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StartupDetailsScreen(
    state: NaruruUiState,
    actions: NaruruActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val settings = state.settings
    val sys = state.systemStatus
    val colors = MaterialTheme.colorScheme
    val deviceSupported = sys.supportsTlsWireless || sys.isTvDevice
    val notificationsOk = sys.notificationsEnabled &&
        (!settings.bootAutoStart || sys.startupChannelEnabled)
    val needsWifi = settings.lastStartMethod == LastStartMethod.Adb &&
        sys.currentAdbTcpPort <= 0 && !sys.isTvDevice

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
            SettingsItemCard(first = true, last = true) {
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

            SectionTitle(stringResource(R.string.startup_requirements_section))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                RequirementRow(
                    first = true,
                    last = false,
                    icon = Icons.Rounded.PhonelinkSetup,
                    title = stringResource(R.string.req_device_support),
                    description = stringResource(
                        when {
                            sys.isTvDevice -> R.string.req_device_tv
                            sys.supportsTlsWireless -> R.string.req_device_supported
                            else -> R.string.req_device_limited
                        },
                    ),
                    ok = deviceSupported,
                )
                RequirementRow(
                    first = false,
                    last = false,
                    icon = Icons.Rounded.PersonOutline,
                    title = stringResource(R.string.req_primary_user),
                    description = stringResource(
                        if (sys.isPrimaryUser) R.string.req_primary_user_ok
                        else R.string.req_primary_user_no,
                    ),
                    ok = sys.isPrimaryUser,
                )
                RequirementRow(
                    first = false,
                    last = false,
                    icon = Icons.Rounded.History,
                    title = stringResource(R.string.req_last_start),
                    description = when (settings.lastStartMethod) {
                        LastStartMethod.Root -> stringResource(R.string.req_last_start_root)
                        LastStartMethod.Adb -> stringResource(R.string.req_last_start_adb)
                        LastStartMethod.None -> stringResource(R.string.req_last_start_none)
                    },
                    ok = settings.lastStartMethod != LastStartMethod.None,
                )
                RequirementRow(
                    first = false,
                    last = false,
                    icon = Icons.Rounded.BatteryAlert,
                    title = stringResource(R.string.req_battery),
                    description = stringResource(
                        if (sys.isIgnoringBatteryOptimizations) R.string.req_battery_ok
                        else R.string.req_battery_restricted,
                    ),
                    ok = sys.isIgnoringBatteryOptimizations,
                    onClick = if (!sys.isIgnoringBatteryOptimizations) actions::openBatteryOptimizationSettings else null,
                )
                RequirementRow(
                    first = false,
                    last = false,
                    icon = Icons.Rounded.NotificationsNone,
                    title = stringResource(R.string.req_notifications),
                    description = stringResource(
                        if (notificationsOk) R.string.req_notifications_ok
                        else R.string.req_notifications_off,
                    ),
                    ok = notificationsOk,
                    onClick = if (!notificationsOk) actions::openNotificationChannelSettings else null,
                )
                RequirementRow(
                    first = false,
                    last = true,
                    icon = Icons.Rounded.Wifi,
                    title = stringResource(R.string.req_wifi),
                    description = stringResource(
                        when {
                            settings.lastStartMethod == LastStartMethod.Root -> R.string.req_wifi_not_needed_root
                            sys.currentAdbTcpPort > 0 -> R.string.req_wifi_not_needed_tcp
                            sys.isWifiConnected -> R.string.req_wifi_needed_connected
                            needsWifi -> R.string.req_wifi_needed_disconnected
                            else -> R.string.req_wifi_optional
                        },
                    ),
                    ok = !needsWifi || sys.isWifiConnected,
                )
            }

            SectionTitle(stringResource(R.string.startup_last_result_section))
            SettingsItemCard(first = true, last = true) {
                Text(
                    text = settings.lastBootResult.ifBlank { stringResource(R.string.startup_last_result_empty) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun RequirementRow(
    first: Boolean,
    last: Boolean,
    icon: ImageVector,
    title: String,
    description: String,
    ok: Boolean,
    onClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    SettingsItemCard(first = first, last = last, onClick = onClick) {
        SettingsCardRow(
            leading = {
                ShapeBadge(
                    icon = icon,
                    shape = LuokaShapes.settings,
                    containerColor = if (ok) colors.secondaryContainer else colors.errorContainer,
                    contentColor = if (ok) colors.onSecondaryContainer else colors.onErrorContainer,
                    size = NaruruCorners.settingsBadgeSize,
                    iconSize = 20.dp,
                )
            },
            title = title,
            description = description,
            trailing = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = if (ok) Icons.Rounded.CheckCircleOutline else Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = if (ok) colors.primary else colors.error,
                        modifier = Modifier.size(20.dp),
                    )
                    if (onClick != null) {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = colors.onSurfaceVariant,
                        )
                    }
                }
            },
        )
    }
}
