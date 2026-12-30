package io.github.libreluoka.naruru.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.ui.components.CodeBlock
import io.github.libreluoka.naruru.ui.components.CopyButton
import io.github.libreluoka.naruru.ui.theme.NaruruCorners

@Composable
internal fun StartGuide(
    method: StartMethod,
    state: NaruruUiState,
    actions: NaruruActions,
    contentPadding: PaddingValues,
) {
    val wireless = state.wireless
    val showWirelessStart = wireless.isPaired && !wireless.busy
    val ready = !state.rootStarting && !wireless.busy && !state.server.connected
    Box(Modifier.fillMaxSize().consumeWindowInsets(contentPadding), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(
                    start = 20.dp,
                    end = 20.dp,
                    top = contentPadding.calculateTopPadding() + 24.dp,
                    bottom = contentPadding.calculateBottomPadding() + 24.dp,
                ),
        ) {
            when (method) {
                StartMethod.Root -> {
                    GuideStep(1, R.string.guide_root_title) {
                        GuideBody(R.string.guide_root_body)
                        if (state.rootFailed) {
                            Text(
                                stringResource(R.string.guide_root_failed),
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                        GuideButton(
                            when {
                                state.rootStarting -> R.string.root_starting
                                state.rootFailed -> R.string.guide_retry
                                else -> R.string.guide_root_request
                            },
                            ready, actions::startRoot,
                        )
                        if (state.rootFailed) {
                            TextButton(
                                shape = NaruruCorners.action,
                                onClick = { actions.setLogSheetVisible(true) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.tools_diagnostics))
                            }
                        }
                    }
                }
                StartMethod.Computer -> {
                    GuideStep(1, R.string.guide_connect) { GuideBody(R.string.guide_connect_body) }
                    GuideStep(2, R.string.guide_command) {
                        GuideBody(R.string.guide_command_body)
                        CodeBlock(ADB_START_COMMAND)
                        CopyButton(stringResource(R.string.common_copy), { actions.copyText(ADB_START_COMMAND) })
                    }
                }
                StartMethod.Wireless -> {
                    val tlsSupported = state.systemStatus.supportsTlsWireless
                    GuideStep(1, R.string.guide_wifi) {
                        if (!tlsSupported) {
                            Text(
                                stringResource(R.string.wireless_requires_android_11),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            GuideBody(R.string.guide_wifi_body)
                            if (wireless.isPaired) {
                                GuideButton(R.string.guide_open_settings, ready, actions::openDeveloperOptions)
                            }
                        }
                    }
                    GuideStep(2, R.string.guide_pair) {
                        GuideBody(if (wireless.isPaired) R.string.guide_paired else R.string.guide_pair_body)
                        GuideButton(
                            if (wireless.isPaired) R.string.guide_pair_again else R.string.wireless_pair_button,
                            ready && tlsSupported, actions::discoverWireless,
                        )
                        if (wireless.showProgressOrError || wireless.notificationActive) {
                            val status = when (wireless.pairingStage) {
                                PairingStage.Searching -> stringResource(R.string.wireless_search_pairing)
                                PairingStage.Found -> stringResource(R.string.wireless_found_pairing)
                                else -> wireless.displayStatus()
                            }
                            Text(
                                status,
                                color = if (wireless.statusIsError) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                    if (showWirelessStart) {
                        GuideStep(3, R.string.guide_launch) {
                            GuideButton(R.string.home_action_start, ready && tlsSupported, actions::startWireless)
                        }
                    }
                }
            }
            GuideStep(when (method) {
                StartMethod.Root -> 2
                StartMethod.Computer -> 3
                StartMethod.Wireless -> if (showWirelessStart) 4 else 3
            }, R.string.guide_done, last = true)
        }
    }
}

@Composable
private fun GuideButton(label: Int, enabled: Boolean, click: () -> Unit) {
    OutlinedButton(onClick = click, enabled = enabled, shape = NaruruCorners.action,
        modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(label))
    }
}

@Composable
private fun GuideBody(message: Int) {
    Text(stringResource(message), style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun GuideStep(
    number: Int,
    title: Int,
    last: Boolean = false,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val diameter = 36.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.45f)
    val ink = if (last) colors.onSurfaceVariant else colors.onSurface
    Row(
        Modifier.fillMaxWidth().drawBehind {
            if (!last) {
                val radius = diameter.toPx() / 2
                val x = if (layoutDirection == LayoutDirection.Ltr) radius else size.width - radius
                drawLine(colors.outline, Offset(x, diameter.toPx()), Offset(x, size.height), 1.5.dp.toPx())
            }
        },
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(diameter).border(1.5.dp, ink, CircleShape), contentAlignment = Alignment.Center) {
            Text(number.toString(), color = ink, style = MaterialTheme.typography.titleMedium)
        }
        Column(Modifier.weight(1f)) {
            Box(Modifier.heightIn(min = diameter), contentAlignment = Alignment.CenterStart) {
                Text(stringResource(title), Modifier.semantics { heading() },
                    color = ink, style = MaterialTheme.typography.titleMedium)
            }
            if (!last) {
                Column(Modifier.padding(top = 8.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
            }
        }
    }
}
