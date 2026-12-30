package io.github.libreluoka.naruru.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.AdbTcpPolicy
import io.github.libreluoka.naruru.AdbTcpPortMode
import io.github.libreluoka.naruru.DEFAULT_ADB_TCP_PORT
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.parseValidPort
import io.github.libreluoka.naruru.ui.components.SectionTitle
import io.github.libreluoka.naruru.ui.components.SettingsItemCard
import io.github.libreluoka.naruru.ui.components.ShapeBadge
import io.github.libreluoka.naruru.ui.theme.LuokaShapes
import io.github.libreluoka.naruru.ui.theme.NaruruCorners
import io.github.libreluoka.naruru.ui.theme.SmoothCornerShape

@Composable
fun AdbTcpDetailsScreen(
    state: NaruruUiState,
    actions: NaruruActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val settings = state.settings
    val sys = state.systemStatus
    val activePort = sys.currentAdbTcpPort
    var showClosePrompt by rememberSaveable { mutableStateOf(false) }
    var showCustomPortDialog by rememberSaveable { mutableStateOf(false) }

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
                    icon = Icons.Rounded.SettingsEthernet,
                    title = stringResource(R.string.settings_adb_tcp),
                    description = stringResource(R.string.settings_adb_tcp_desc),
                    checked = settings.adbTcpEnabled,
                    onCheckedChange = { enabled ->
                        actions.setAdbTcpEnabled(enabled)
                        if (!enabled && AdbTcpPolicy.shouldPromptClosePortOnDisable(activePort)) {
                            showClosePrompt = true
                        }
                    },
                )
            }

            SectionTitle(stringResource(R.string.adb_tcp_status_section))
            SettingsItemCard(first = true, last = true) {
                SettingsCardRow(
                    leading = {
                        ShapeBadge(
                            icon = Icons.Rounded.Lan,
                            shape = LuokaShapes.settings,
                            size = NaruruCorners.settingsBadgeSize,
                            iconSize = 20.dp,
                        )
                    },
                    title = stringResource(
                        if (activePort > 0) R.string.adb_tcp_status_open
                        else R.string.adb_tcp_status_closed,
                        activePort,
                    ),
                    description = stringResource(
                        if (activePort > 0) R.string.adb_tcp_status_open_desc
                        else R.string.adb_tcp_status_closed_desc,
                    ),
                    trailing = if (activePort > 0 && !settings.adbTcpEnabled) {
                        {
                            TextButton(
                                shape = NaruruCorners.action,
                                onClick = actions::closeAdbTcpPortNow,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.adb_tcp_close_now))
                            }
                        }
                    } else null,
                )
            }

            SectionTitle(stringResource(R.string.adb_tcp_port_section))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PortModeRow(
                    first = true,
                    last = false,
                    title = stringResource(R.string.adb_tcp_port_default, DEFAULT_ADB_TCP_PORT),
                    description = stringResource(R.string.adb_tcp_port_default_desc),
                    selected = settings.adbTcpPortMode == AdbTcpPortMode.Default,
                    onClick = { actions.setAdbTcpPortMode(AdbTcpPortMode.Default) },
                )
                PortModeRow(
                    first = false,
                    last = false,
                    title = stringResource(R.string.adb_tcp_port_random),
                    description = stringResource(R.string.adb_tcp_port_random_desc),
                    selected = settings.adbTcpPortMode == AdbTcpPortMode.Random,
                    onClick = { actions.setAdbTcpPortMode(AdbTcpPortMode.Random) },
                )
                PortModeRow(
                    first = false,
                    last = true,
                    title = stringResource(R.string.adb_tcp_port_custom, settings.adbTcpCustomPort),
                    description = stringResource(R.string.adb_tcp_port_custom_desc),
                    selected = settings.adbTcpPortMode == AdbTcpPortMode.Custom,
                    onClick = {
                        actions.setAdbTcpPortMode(AdbTcpPortMode.Custom)
                        showCustomPortDialog = true
                    },
                )
            }

            SectionTitle(stringResource(R.string.adb_tcp_boot_section))
            SettingsItemCard(first = true, last = true) {
                SwitchListItem(
                    icon = Icons.Rounded.PowerSettingsNew,
                    title = stringResource(R.string.adb_tcp_stop_after_boot),
                    description = stringResource(R.string.adb_tcp_stop_after_boot_desc),
                    checked = settings.stopAfterBootAdbTcp,
                    onCheckedChange = actions::setStopAfterBootAdbTcp,
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (showClosePrompt) {
        AlertDialog(
            onDismissRequest = { showClosePrompt = false },
            shape = SmoothCornerShape(36.dp),
            title = { Text(stringResource(R.string.adb_tcp_close_dialog_title)) },
            text = { Text(stringResource(R.string.adb_tcp_close_dialog_body, activePort)) },
            confirmButton = {
                Button(
                    shape = NaruruCorners.action,
                    onClick = {
                        showClosePrompt = false
                        actions.closeAdbTcpPortNow()
                    },
                ) { Text(stringResource(R.string.adb_tcp_close_now)) }
            },
            dismissButton = {
                FilledTonalButton(onClick = { showClosePrompt = false }, shape = NaruruCorners.action) {
                    Text(stringResource(R.string.adb_tcp_keep_open))
                }
            },
        )
    }

    if (showCustomPortDialog) {
        PortInputDialog(
            title = stringResource(R.string.adb_tcp_custom_dialog_title),
            initialPort = settings.adbTcpCustomPort,
            onConfirm = { port ->
                showCustomPortDialog = false
                actions.setAdbTcpCustomPort(port)
            },
            onDismiss = { showCustomPortDialog = false },
        )
    }
}

@Composable
internal fun PortModeRow(
    first: Boolean,
    last: Boolean,
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    SettingsItemCard(first = first, last = last) {
        SettingsCardRow(
            modifier = Modifier.selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            ),
            leading = { RadioButton(selected = selected, onClick = null) },
            title = title,
            description = description,
        )
    }
}

@Composable
internal fun PortInputDialog(
    title: String,
    initialPort: Int,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf(initialPort.toString()) }
    val parsed = parseValidPort(input)
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = SmoothCornerShape(36.dp),
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.adb_tcp_port_range_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val invalid = input.isNotEmpty() && parsed == null
                OutlinedTextField(
                    shape = NaruruCorners.field,
                    value = input,
                    onValueChange = { value -> input = value.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(R.string.adb_tcp_port_label)) },
                    isError = invalid,
                    supportingText = if (invalid) {
                        { Text(stringResource(R.string.adb_tcp_invalid_port)) }
                    } else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                shape = NaruruCorners.action,
                enabled = parsed != null,
                onClick = { parsed?.let(onConfirm) },
            ) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = {
            FilledTonalButton(onClick = onDismiss, shape = NaruruCorners.action) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
