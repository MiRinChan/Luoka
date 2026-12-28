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
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.ui.components.LuokaSwitch
import io.github.libreluoka.naruru.ui.components.SectionTitle
import io.github.libreluoka.naruru.ui.components.SettingsItemCard
import io.github.libreluoka.naruru.ui.components.ShapeBadge
import io.github.libreluoka.naruru.ui.theme.LuokaShapes
import io.github.libreluoka.naruru.ui.theme.NaruruCorners

@Composable
fun SettingsScreen(
    state: NaruruUiState,
    actions: NaruruActions,
    onRequestStopServer: (Boolean) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val settings = state.settings
    val colors = MaterialTheme.colorScheme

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
            SectionTitle(stringResource(R.string.settings_startup))
            SettingsItemCard(first = true, last = true) {
                SwitchListItem(
                    icon = Icons.Rounded.Bolt,
                    title = stringResource(R.string.settings_root_auto_start),
                    description = stringResource(R.string.settings_root_auto_start_desc),
                    checked = settings.rootAutoStart,
                    onCheckedChange = actions::setRootAutoStart,
                )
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
}

@Composable
private fun SettingsCardRow(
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
private fun SwitchListItem(
    icon: ImageVector,
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    SettingsCardRow(
        modifier = Modifier.toggleable(
            value = checked,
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
            LuokaSwitch(checked = checked, onCheckedChange = null)
        },
    )
}
