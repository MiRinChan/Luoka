package io.github.libreluoka.naruru

const val DEFAULT_ADB_TCP_PORT = 5555
const val MIN_ADB_TCP_PORT = 1024
const val MAX_ADB_TCP_PORT = 65535
const val RANDOM_TCP_PORT_MIN = 10000
const val RANDOM_TCP_PORT_MAX = 65000

fun parseValidPort(raw: String): Int? {
    val port = raw.trim().toIntOrNull() ?: return null
    return port.takeIf { it in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT }
}

enum class LastStartMethod(val wire: String) {
    None(""),
    Root("root"),
    Adb("adb");

    companion object {
        fun fromWire(value: String?): LastStartMethod =
            entries.firstOrNull { it.wire == value } ?: None
    }
}

enum class AdbTcpPortMode(val wire: String) {
    Default("default"),
    Random("random"),
    Custom("custom");

    companion object {
        fun fromWire(value: String?): AdbTcpPortMode =
            entries.firstOrNull { it.wire == value } ?: Default
    }
}

enum class PairingMode(val wire: String) {
    Notification("notification"),
    Dialog("dialog");

    companion object {
        fun fromWire(value: String?): PairingMode =
            entries.firstOrNull { it.wire == value } ?: Notification
    }
}

enum class BootSkipReason {
    Disabled,
    SecondaryUser,
    AlreadyAttemptedThisBoot,
    AlreadyRunning,
}

enum class BootFailureReason {
    NeverStartedBefore,
    NotPaired,
    WifiRequired,
}

data class BootStartContext(
    val enabled: Boolean,
    val isPrimaryUser: Boolean,
    val isUserUnlocked: Boolean,
    val isLockedBootBroadcast: Boolean,
    val serverRunning: Boolean,
    val lastStartMethod: LastStartMethod,
    val currentBootId: String,
    val lastAttemptedBootId: String,
    val adbTcpEnabled: Boolean,
    val currentAdbTcpPort: Int,
    val tvTcpPort: Int,
    val isTvDevice: Boolean,
    val isWifiConnected: Boolean,
    val isPaired: Boolean,
    val waitForWifiAllowed: Boolean = false,
)

sealed class BootStartPlan {
    data class Skip(val reason: BootSkipReason) : BootStartPlan()
    data object DeferUntilUnlock : BootStartPlan()
    data class Fail(val reason: BootFailureReason) : BootStartPlan()
    data object StartRoot : BootStartPlan()
    data class StartAdbTcp(val port: Int) : BootStartPlan()
    data object StartAdbWireless : BootStartPlan()
    data object StartAdbWirelessWaitingWifi : BootStartPlan()
}

object BootStartupPolicy {
    fun decide(context: BootStartContext): BootStartPlan {
        if (!context.enabled) return BootStartPlan.Skip(BootSkipReason.Disabled)
        if (!context.isPrimaryUser) return BootStartPlan.Skip(BootSkipReason.SecondaryUser)
        if (context.currentBootId.isNotEmpty() && context.currentBootId == context.lastAttemptedBootId) {
            return BootStartPlan.Skip(BootSkipReason.AlreadyAttemptedThisBoot)
        }
        if (context.serverRunning) return BootStartPlan.Skip(BootSkipReason.AlreadyRunning)

        return when (context.lastStartMethod) {
            LastStartMethod.None -> BootStartPlan.Fail(BootFailureReason.NeverStartedBefore)
            LastStartMethod.Root -> BootStartPlan.StartRoot
            LastStartMethod.Adb -> {
                if (context.isLockedBootBroadcast && !context.isUserUnlocked) {
                    return BootStartPlan.DeferUntilUnlock
                }
                val activeTcpPort = context.currentAdbTcpPort.takeIf { it in 1..MAX_ADB_TCP_PORT }
                val fallbackTvPort = if (context.isTvDevice) {
                    context.tvTcpPort.takeIf { it in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT }
                } else {
                    null
                }
                val tcpPort = activeTcpPort ?: fallbackTvPort
                if (tcpPort != null && (context.adbTcpEnabled || context.isTvDevice || activeTcpPort != null)) {
                    BootStartPlan.StartAdbTcp(tcpPort)
                } else if (!context.isPaired) {
                    BootStartPlan.Fail(BootFailureReason.NotPaired)
                } else if (!context.isWifiConnected) {
                    if (context.waitForWifiAllowed) {
                        BootStartPlan.StartAdbWirelessWaitingWifi
                    } else {
                        BootStartPlan.Fail(BootFailureReason.WifiRequired)
                    }
                } else {
                    BootStartPlan.StartAdbWireless
                }
            }
        }
    }

    fun shouldStopAfterBootAdbTcp(
        isBootStart: Boolean,
        startedViaAdbTcp: Boolean,
        adbTcpEnabled: Boolean,
        stopAfterBootAdbTcp: Boolean,
        activeTcpPort: Int,
        watchdogEnabled: Boolean,
    ): Boolean = isBootStart &&
        startedViaAdbTcp &&
        adbTcpEnabled &&
        stopAfterBootAdbTcp &&
        activeTcpPort in 1..MAX_ADB_TCP_PORT &&
        !watchdogEnabled
}

object AdbTcpPolicy {
    sealed class SwitchAction {
        data class ReuseExisting(val port: Int) : SwitchAction()
        data class SwitchTo(val port: Int) : SwitchAction()
    }

    fun planSwitch(
        currentActivePort: Int,
        mode: AdbTcpPortMode,
        customPort: Int,
        randomPort: () -> Int,
    ): SwitchAction {
        if (currentActivePort in 1..MAX_ADB_TCP_PORT) {
            return SwitchAction.ReuseExisting(currentActivePort)
        }
        val port = when (mode) {
            AdbTcpPortMode.Default -> DEFAULT_ADB_TCP_PORT
            AdbTcpPortMode.Random -> randomPort().coerceIn(RANDOM_TCP_PORT_MIN, RANDOM_TCP_PORT_MAX)
            AdbTcpPortMode.Custom -> customPort.takeIf { it in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT }
                ?: DEFAULT_ADB_TCP_PORT
        }
        return SwitchAction.SwitchTo(port)
    }

    fun shouldPromptClosePortOnDisable(currentActivePort: Int): Boolean =
        currentActivePort in 1..MAX_ADB_TCP_PORT

    fun shouldPromptRestartOnTvPortChange(
        newPort: Int,
        currentActivePort: Int,
        serverRunningAsShell: Boolean,
    ): Boolean = newPort in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT &&
        ((currentActivePort in 1..MAX_ADB_TCP_PORT && currentActivePort != newPort) ||
            (currentActivePort <= 0 && serverRunningAsShell))
}

object ServiceUpdatePolicy {
    sealed class UpdatePlan {
        data object Skip : UpdatePlan()
        data object StayStopped : UpdatePlan()
        data object UpToDate : UpdatePlan()
        data class Replace(val viaRoot: Boolean) : UpdatePlan()
    }

    fun decide(
        enabled: Boolean,
        isPrimaryUser: Boolean,
        serverRunning: Boolean,
        runningServerUid: Int,
        runningBuildCode: Long,
        currentAppVersionCode: Long,
    ): UpdatePlan {
        if (!enabled || !isPrimaryUser) return UpdatePlan.Skip
        if (!serverRunning) return UpdatePlan.StayStopped
        if (runningBuildCode > 0L && runningBuildCode == currentAppVersionCode) {
            return UpdatePlan.UpToDate
        }
        return UpdatePlan.Replace(viaRoot = runningServerUid == 0)
    }
}

object WatchdogPolicy {
    const val WINDOW_MS = 5 * 60 * 1000L
    val BACKOFF_DELAYS_MS = longArrayOf(3_000L, 10_000L, 30_000L)

    fun shouldAutoRestart(
        enabled: Boolean,
        isPrimaryUser: Boolean,
        intentionalStop: Boolean,
        lastStartMethod: LastStartMethod,
        nowMs: Long,
        recentRestartTimestamps: List<Long>,
    ): Long? {
        if (!enabled || !isPrimaryUser || intentionalStop || lastStartMethod == LastStartMethod.None) {
            return null
        }
        val inWindow = recentRestartTimestamps.count { nowMs >= it && nowMs - it < WINDOW_MS }
        if (inWindow >= BACKOFF_DELAYS_MS.size) return null
        return BACKOFF_DELAYS_MS[inWindow]
    }
}

enum class WirelessDisableOutcome {
    DisabledDirect,
    DisabledViaServer,
    Unavailable,
}

object WirelessDisablePolicy {
    fun tryDisableWithRetry(
        hasWriteSecureSettings: () -> Boolean,
        writeDirect: () -> Boolean,
        isServerConnected: () -> Boolean,
        writeViaServer: () -> Boolean,
        sleepMillis: (Long) -> Unit,
        maxAttempts: Int = 10,
        delayMs: Long = 500L,
    ): WirelessDisableOutcome {
        val attempts = maxAttempts.coerceAtLeast(1)
        for (attempt in 0 until attempts) {
            try {
                if (hasWriteSecureSettings() && writeDirect()) {
                    return WirelessDisableOutcome.DisabledDirect
                }
            } catch (_: RuntimeException) {
            }
            try {
                if (isServerConnected() && writeViaServer()) {
                    return WirelessDisableOutcome.DisabledViaServer
                }
            } catch (_: RuntimeException) {
            }
            if (attempt + 1 < attempts) {
                try {
                    sleepMillis(delayMs)
                    if (Thread.currentThread().isInterrupted) return WirelessDisableOutcome.Unavailable
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return WirelessDisableOutcome.Unavailable
                }
            }
        }
        return WirelessDisableOutcome.Unavailable
    }
}

data class BackgroundReminders(
    val showBatteryWarning: Boolean,
    val showNotificationWarning: Boolean,
)

object BackgroundReminderPolicy {
    fun evaluate(
        bootAutoStart: Boolean,
        watchdogEnabled: Boolean,
        isIgnoringBatteryOptimizations: Boolean,
        areAppNotificationsEnabled: Boolean,
        startupChannelEnabled: Boolean,
        watchdogChannelEnabled: Boolean,
    ): BackgroundReminders {
        val anyBackgroundFeature = bootAutoStart || watchdogEnabled
        return BackgroundReminders(
            showBatteryWarning = anyBackgroundFeature && !isIgnoringBatteryOptimizations,
            showNotificationWarning = anyBackgroundFeature && (
                !areAppNotificationsEnabled ||
                    (bootAutoStart && !startupChannelEnabled) ||
                    (watchdogEnabled && !watchdogChannelEnabled)
                ),
        )
    }
}

data class StartupRequirementSnapshot(
    val deviceSupported: Boolean,
    val isPrimaryUser: Boolean,
    val lastStartMethod: LastStartMethod,
    val isIgnoringBatteryOptimizations: Boolean,
    val notificationsEnabled: Boolean,
    val startupChannelEnabled: Boolean,
    val watchdogChannelEnabled: Boolean,
    val isWifiConnected: Boolean,
    val adbTcpEnabled: Boolean,
    val currentAdbTcpPort: Int,
    val isTvDevice: Boolean,
    val supportsTlsWireless: Boolean,
    val lastBootResult: String,
    val hasWriteSecureSettings: Boolean,
    val isPaired: Boolean,
) {
    val needsWifiForBoot: Boolean
        get() = lastStartMethod == LastStartMethod.Adb && currentAdbTcpPort <= 0 && !isTvDevice
}
