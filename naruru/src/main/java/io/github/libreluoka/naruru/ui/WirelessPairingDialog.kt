@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.libreluoka.naruru.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.PairingMode
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.ui.components.ButtonSpinner
import io.github.libreluoka.naruru.ui.components.ShapeBadge
import io.github.libreluoka.naruru.ui.theme.LuokaShapes
import io.github.libreluoka.naruru.ui.theme.NaruruCorners

@Composable
fun WirelessPairingDialog(
    state: WirelessAdbState,
    actions: NaruruActions,
    onDismiss: () -> Unit,
    server: ServerStatusState = ServerStatusState(),
    pairingMode: PairingMode = PairingMode.Notification,
) {
    val useInAppDialog = pairingMode == PairingMode.Dialog
    if (useInAppDialog) {
        DisposableEffect(Unit) {
            actions.startDialogPairingDiscovery()
            onDispose { actions.stopDialogPairingDiscovery() }
        }
    }
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        val colors = MaterialTheme.colorScheme
        val stage = state.pairingStage
        var help by rememberSaveable { mutableStateOf(false) }
        var endpointInput by rememberSaveable { mutableStateOf(state.pairingEndpoint) }
        var codeInput by rememberSaveable { mutableStateOf("") }
        LaunchedEffect(state.pairingEndpoint) {
            if (state.pairingEndpoint.isNotBlank() && endpointInput.isBlank()) {
                endpointInput = state.pairingEndpoint
            }
        }
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp).padding(vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ShapeBadge(
                    shape = LuokaShapes.wireless, icon = Icons.Rounded.Wifi,
                    containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
                    size = 40.dp, iconSize = 20.dp,
                )
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.wireless_pairing_title),
                        Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    val message = when {
                        useInAppDialog && state.busy -> 0
                        useInAppDialog && state.isPaired && state.statusKind == WirelessStatus.Paired -> R.string.wireless_paired
                        useInAppDialog && state.pairingEndpoint.isNotBlank() -> R.string.wireless_found_pairing
                        useInAppDialog && !state.statusIsError -> R.string.wireless_search_pairing
                        useInAppDialog -> 0
                        stage == PairingStage.Notifications -> R.string.wireless_notifications_needed
                        stage == PairingStage.Searching -> R.string.wireless_search_pairing
                        stage == PairingStage.Found -> R.string.wireless_found_pairing
                        stage == PairingStage.Paired -> R.string.wireless_paired
                        else -> 0
                    }
                    val status = when {
                        message != 0 -> stringResource(message)
                        state.busy || state.statusIsError -> state.displayStatus()
                        else -> stringResource(R.string.wireless_inactive)
                    }
                    Text(
                        status,
                        color = if (state.statusIsError && message == 0) colors.error else colors.primary,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            if (useInAppDialog) {
                PairingStep(1, R.string.wireless_dialog_guidance)
                OutlinedTextField(
                    value = endpointInput,
                    onValueChange = { endpointInput = it },
                    label = { Text(stringResource(R.string.wireless_pairing_endpoint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = codeInput,
                    onValueChange = { value -> codeInput = value.filter(Char::isDigit).take(6) },
                    label = { Text(stringResource(R.string.wireless_pairing_enter_code)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                val canSubmit = !state.busy && endpointInput.isNotBlank() && codeInput.length == 6
                Button(
                    onClick = { actions.pairWithCode(endpointInput.trim(), codeInput) },
                    enabled = canSubmit,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = NaruruCorners.action,
                ) {
                    if (state.busy) {
                        ButtonSpinner()
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.wireless_pair_button))
                }
                OutlinedButton(
                    onClick = actions::openDeveloperOptions,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = NaruruCorners.action,
                ) {
                    Text(stringResource(R.string.home_action_developer_options))
                }
                if (state.isPaired && !server.connected) {
                    OutlinedButton(
                        onClick = { actions.startWireless(); onDismiss() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = NaruruCorners.action,
                    ) {
                        Text(stringResource(R.string.home_action_start))
                    }
                }
            } else {
                if (stage != PairingStage.Paired) {
                    PairingStep(1, R.string.wireless_dialog_guidance)
                    PairingStep(2, R.string.wireless_reply_step, emphasized = true)
                    PairingStep(3, if (server.connected) R.string.wireless_running_step else R.string.wireless_start_step)
                }
                if (stage != PairingStage.Found && stage != PairingStage.Busy) {
                    val label = when (stage) {
                        PairingStage.Notifications -> R.string.wireless_enable_notifications
                        PairingStage.Paired -> if (server.connected) R.string.common_close else R.string.home_action_start
                        PairingStage.Searching -> R.string.home_action_developer_options
                        else -> R.string.wireless_discover_button
                    }
                    Button(
                        onClick = {
                            when (stage) {
                                PairingStage.Notifications -> actions.openPairingNotifications()
                                PairingStage.Paired -> {
                                    if (!server.connected) actions.startWireless()
                                    onDismiss()
                                }
                                PairingStage.Searching -> actions.openDeveloperOptions()
                                else -> actions.discoverWireless()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = NaruruCorners.action,
                    ) { Text(stringResource(label)) }
                }
            }
            if (!useInAppDialog && stage == PairingStage.Paired) return@Column
            val expansion = stringResource(if (help) R.string.expanded else R.string.collapsed)
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { help = !help }
                    .semantics { stateDescription = expansion }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.wireless_help), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall)
                Icon(Icons.Rounded.ExpandMore, null, Modifier.rotate(if (help) 180f else 0f))
            }
            AnimatedVisibility(help) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.wireless_troubleshooting),
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    if (state.isPaired) {
                        OutlinedTextField(
                            value = state.connectEndpoint, onValueChange = actions::updateConnectEndpoint,
                            label = { Text(stringResource(R.string.wireless_connect_endpoint)) },
                            modifier = Modifier.fillMaxWidth(), singleLine = true,
                        )
                        OutlinedButton(onClick = { actions.startWireless(); onDismiss() },
                            enabled = state.canStart, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.home_action_start))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PairingStep(index: Int, message: Int, emphasized: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(index.toString(), color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleSmall)
        Text(stringResource(message), style = if (emphasized) MaterialTheme.typography.titleSmall
            else MaterialTheme.typography.bodyMedium)
    }
}
