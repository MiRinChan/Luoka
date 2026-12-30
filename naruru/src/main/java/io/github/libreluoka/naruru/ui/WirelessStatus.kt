package io.github.libreluoka.naruru.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.libreluoka.naruru.R

/** Interpret the controller snapshot once, independently of the language used to render it. */
internal enum class WirelessStatus(@get:StringRes val message: Int, val error: Boolean = false) {
    Idle(0),
    Found(R.string.wireless_found),
    Paired(R.string.wireless_paired),
    Waiting(R.string.wireless_paired),
    Searching(R.string.wireless_searching),
    FindingPaired(R.string.wireless_finding_paired),
    NotFound(R.string.wireless_not_found, true),
    Pairing(R.string.wireless_pairing_busy),
    Connecting(R.string.wireless_connecting),
    Started(R.string.wireless_started),
    NetworkDenied(R.string.wireless_network_denied, true),
    NeedNetwork(R.string.wireless_network_needed),
    NeedNotifications(R.string.wireless_notifications_needed, true),
    Busy(R.string.wireless_operation_busy),
    PairFailed(R.string.wireless_pair_failed, true),
    StartFailed(R.string.wireless_start_failed, true),
    BackgroundFailed(R.string.wireless_background_failed, true),
    DiscoveryFailed(R.string.wireless_discovery_failed, true),
    RequiresAndroid11(R.string.wireless_requires_android_11, true),
    Other(0);

    companion object {
        const val FOUND_PREFIX = "Discovered Wireless debugging service "
        const val PAIRED_PREFIX = "Paired with device "

        fun fromSnapshot(raw: String): WirelessStatus = when {
            raw.isBlank() -> Idle
            raw == "Looking for paired device" -> FindingPaired
            raw == "Paired device not found" -> NotFound
            raw.startsWith(FOUND_PREFIX) -> Found
            raw.startsWith(PAIRED_PREFIX) ->
                if (raw.endsWith("; waiting for its connect service")) Waiting else Paired
            raw.startsWith("Discovering Wireless debugging") -> Searching
            raw.startsWith("Pairing with Wireless debugging") -> Pairing
            raw.startsWith("Connecting to the paired") -> Connecting
            raw.startsWith("Wireless start command completed") -> Started
            raw.startsWith("Local network permission denied") -> NetworkDenied
            raw.startsWith("Allow local network access") -> NeedNetwork
            raw.startsWith("Enable notifications for pairing") -> NeedNotifications
            raw.startsWith("Another Wireless debugging") -> Busy
            raw.startsWith("Pairing failed:") || raw.startsWith("Pairing required:") -> PairFailed
            raw.startsWith("Wireless start failed:") -> StartFailed
            raw.startsWith("Cannot start background pairing:") -> BackgroundFailed
            raw.startsWith("TLS Wireless debugging requires Android 11") -> RequiresAndroid11
            raw.startsWith("Wireless debugging discovery") ||
                raw.startsWith("Android network service discovery") -> DiscoveryFailed
            else -> Other
        }
    }
}

@Composable
internal fun WirelessAdbState.displayStatus(showingPairedDevice: Boolean = false): String {
    if (showingPairedDevice && repeatsPairedDevice) return ""
    return when (statusKind) {
        WirelessStatus.Idle -> ""
        WirelessStatus.Other -> status
        WirelessStatus.Found -> stringResource(statusKind.message, status.removePrefix(WirelessStatus.FOUND_PREFIX))
        else -> stringResource(statusKind.message)
    }
}
