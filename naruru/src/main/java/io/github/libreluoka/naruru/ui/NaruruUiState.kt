package io.github.libreluoka.naruru.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.ImageBitmap
import io.github.libreluoka.naruru.AdbTcpPortMode
import io.github.libreluoka.naruru.BackgroundReminderPolicy
import io.github.libreluoka.naruru.BackgroundReminders
import io.github.libreluoka.naruru.DEFAULT_ADB_TCP_PORT
import io.github.libreluoka.naruru.LastStartMethod
import io.github.libreluoka.naruru.PairingMode
import io.github.libreluoka.naruru.scripts.ScriptUiSessionState

/** Canonical computer-side start command; keep in sync with `NaruruAssets`. */
const val ADB_START_COMMAND =
    "adb shell 'p=\$(pm path moe.shizuku.privileged.api | sed -n \"1s/^package://p\"); " +
        "d=\$(dirname \"\$p\"); " +
        "for b in \"\$d\"/lib/*/libluoka_starter.so; do [ -x \"\$b\" ] && exec \"\$b\" --background --all; done'"

private val BUILD_CODE_REGEX = Regex("""\bbuild=(\d+)""")

const val APP_VERSION_NAME = "0.2.4"
const val APP_PACKAGE_NAME = "moe.shizuku.privileged.api"

/** Single-stack destinations navigated from Home. */
enum class NavRoute { Home, Apps, Settings, StartupDetails, AdbTcpDetails, ScriptDetail, ScriptUi }

enum class ThemeMode { System, Dark, Light }

enum class StartMethod(val id: Int) {
    Wireless(0), Root(1), Computer(2);

    companion object {
        fun stored(id: Int) = entries.firstOrNull { it.id == id } ?: Wireless
    }
}

/** Server identity derived from its UID. */
enum class ServerMode { Root, Shell, Other }

/** Grant mode recorded by the server for an app (`0` shell, `1` root, `2` module). */
enum class GrantMode { Shell, Root, Module, Unknown }

enum class GrantState { Allowed, Denied, Undecided }

/** Progress of the most recent decision the user made for one app. */
enum class GrantApplyState { Idle, Pending, Error }

@Immutable
data class ServerStatusState(
    val connected: Boolean = false,
    val version: Int = -1,
    val uid: Int = -1,
    val seLinuxContext: String = "",
    val diagnostics: String = "",
) {
    fun preferredMethod(previous: StartMethod): StartMethod {
        if (!connected) return previous
        if (mode == ServerMode.Root) return StartMethod.Root
        if (mode != ServerMode.Shell) return previous
        return when (diagnostics.substringBefore('\n').substringAfter(" launch=", "").substringBefore(' ')) {
            "computer" -> StartMethod.Computer
            "wireless" -> StartMethod.Wireless
            else -> if (previous == StartMethod.Root) StartMethod.Wireless else previous
        }
    }

    val mode: ServerMode
        get() = when (uid) {
            0 -> ServerMode.Root
            2000 -> ServerMode.Shell
            else -> ServerMode.Other
        }

    val buildCode: Long
        get() = BUILD_CODE_REGEX.find(diagnostics)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
}

@Immutable
data class AuthorizedAppItem(
    /** Stable identity across refreshes: user, UID, package, signer, and mode. */
    val key: String,
    val packageName: String,
    val label: String,
    val uid: Int,
    val userId: Int,
    val mode: GrantMode,
    /** Raw server mode, sent back unchanged with grant decisions. */
    val rawMode: Int,
    val signingDigest: String,
    /** Effective grant, including an optimistic value while a decision applies. */
    val grant: GrantState,
    val applyState: GrantApplyState = GrantApplyState.Idle,
    /** Launcher icon; null for other users, missing icons, and previews. */
    val icon: ImageBitmap? = null,
)

@Immutable
data class WirelessAdbState(
    /** Last controller status; empty when discovery is idle. */
    val status: String = "",
    val pairedGuid: String = "",
    val busy: Boolean = false,
    val pairingEndpoint: String = "",
    val connectEndpoint: String = "",
    val notificationsEnabled: Boolean = true,
    val notificationActive: Boolean = false,
) {
    val isPaired: Boolean get() = pairedGuid.isNotBlank()
    val canStart: Boolean get() = isPaired && !busy && connectEndpoint.isNotBlank()
    internal val statusKind = WirelessStatus.fromSnapshot(status)
    val statusIsError: Boolean get() = statusKind.error
    internal val showProgressOrError: Boolean get() = statusIsError || (busy && statusKind != WirelessStatus.Started)
    internal val repeatsPairedDevice: Boolean
        get() = pairedGuid.isNotBlank() && (
            status == WirelessStatus.FOUND_PREFIX + pairedGuid ||
                status == WirelessStatus.PAIRED_PREFIX + pairedGuid
            )

    internal val pairingStage: PairingStage
        get() = when {
            busy -> PairingStage.Busy
            !notificationActive && isPaired && (statusKind == WirelessStatus.Paired || statusKind == WirelessStatus.Waiting) -> PairingStage.Paired
            !notificationsEnabled -> PairingStage.Notifications
            !notificationActive || statusKind == WirelessStatus.DiscoveryFailed -> PairingStage.Retry
            pairingEndpoint.isNotBlank() -> PairingStage.Found
            else -> PairingStage.Searching
        }
}

internal enum class PairingStage { Notifications, Retry, Searching, Found, Busy, Paired }

@Immutable
data class SystemStatusState(
    val isPrimaryUser: Boolean = true,
    val isTvDevice: Boolean = false,
    val supportsTlsWireless: Boolean = true,
    val isIgnoringBatteryOptimizations: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val startupChannelEnabled: Boolean = true,
    val watchdogChannelEnabled: Boolean = true,
    val isWifiConnected: Boolean = true,
    val hasWriteSecureSettings: Boolean = false,
    val currentAdbTcpPort: Int = -1,
    val isWirelessDebuggingEnabled: Boolean = false,
)

@Immutable
data class SettingsState(
    val themeMode: ThemeMode = ThemeMode.System,
    val dynamicColor: Boolean = true,
    val preferredMethod: StartMethod = StartMethod.Wireless,
    val rootAutoStart: Boolean = false,
    val bootAutoStart: Boolean = rootAutoStart,
    val lastStartMethod: LastStartMethod = LastStartMethod.None,
    val lastBootResult: String = "",
    val watchdogEnabled: Boolean = false,
    val autoUpdateService: Boolean = false,
    val adbTcpEnabled: Boolean = false,
    val adbTcpPortMode: AdbTcpPortMode = AdbTcpPortMode.Default,
    val adbTcpCustomPort: Int = DEFAULT_ADB_TCP_PORT,
    val stopAfterBootAdbTcp: Boolean = false,
    val disableWirelessAfterStart: Boolean = false,
    val pairingMode: PairingMode = PairingMode.Notification,
    val tvTcpPort: Int = DEFAULT_ADB_TCP_PORT,
)

@Immutable
data class ScriptItem(
    val id: String,
    val name: String,
    val version: String = "",
    val description: String = "",
    val enabled: Boolean = false,
    val triggers: List<String> = emptyList(),
    val icon: ImageBitmap? = null,
    val author: String = "",
    val enabledTriggers: Set<String> = emptySet(),
    val packageSizeBytes: Int = 0,
)

@Immutable
data class PendingScriptImport(
    val id: String,
    val name: String,
    val icon: ImageBitmap? = null,
    val isUpdate: Boolean = false,
    val existingVersion: String = "",
    val incomingVersion: String = "",
    val addedTriggers: List<String> = emptyList(),
    val phase: PermissionPromptPhase = PermissionPromptPhase.Prompt,
)

@Immutable
data class NaruruUiState(
    val server: ServerStatusState = ServerStatusState(),
    val apps: List<AuthorizedAppItem> = emptyList(),
    val wireless: WirelessAdbState = WirelessAdbState(),
    val settings: SettingsState = SettingsState(),
    val systemStatus: SystemStatusState = SystemStatusState(),
    val startupLog: String = "",
    val previousDiagnostics: String = "",
    val stopping: Boolean = false,
    val rootStarting: Boolean = false,
    val rootFailed: Boolean = false,
    /** Startup and diagnostics sheet; kept here so ViewModel errors can open it. */
    val showLogSheet: Boolean = false,
    /** Computer-side ADB start command displayed in the ADB command dialog. */
    val adbStartCommand: String = ADB_START_COMMAND,
    val pendingScriptImport: PendingScriptImport? = null,
    val activeScriptUi: ScriptUiSessionState? = null,
    val scripts: List<ScriptItem> = emptyList(),
    val scriptLogEntries: List<LogEntry> = emptyList(),
) {
    val totalItemCount: Int get() = apps.size + scripts.size
    val backgroundReminders: BackgroundReminders
        get() = BackgroundReminderPolicy.evaluate(
            bootAutoStart = settings.bootAutoStart,
            watchdogEnabled = settings.watchdogEnabled,
            isIgnoringBatteryOptimizations = systemStatus.isIgnoringBatteryOptimizations,
            areAppNotificationsEnabled = systemStatus.notificationsEnabled,
            startupChannelEnabled = systemStatus.startupChannelEnabled,
            watchdogChannelEnabled = systemStatus.watchdogChannelEnabled,
        )
    val allowedCount: Int get() = apps.count { it.grant == GrantState.Allowed }
    val deniedCount: Int get() = apps.count { it.grant == GrantState.Denied }
    val undecidedCount: Int get() = apps.count { it.grant == GrantState.Undecided }
    val wirelessError: String get() = if (wireless.statusIsError) wireless.status else ""
    val diagnosticText: String get() = server.diagnostics.ifBlank { if (server.connected) "" else previousDiagnostics }
    val hasLogs: Boolean get() = scriptLogEntries.isNotEmpty() || startupLog.isNotBlank() || diagnosticText.isNotBlank() ||
        server.seLinuxContext.isNotBlank() || wirelessError.isNotBlank()

    /** Combined text for the clipboard; section titles stay English for bug reports. */
    fun combinedLog(): String = buildString {
        if (startupLog.isNotBlank()) {
            append("--- startup log ---\n")
            append(startupLog.trimEnd())
            append('\n')
        }
        if (wirelessError.isNotBlank()) {
            if (isNotEmpty()) append('\n')
            append("--- wireless debugging ---\n")
            append(wirelessError.trimEnd())
            append('\n')
        }
        if (diagnosticText.isNotBlank() || server.seLinuxContext.isNotBlank()) {
            if (isNotEmpty()) append('\n')
            append("--- server diagnostics ---\n")
            if (server.connected) appendLine("UID: ${server.uid}")
            if (server.seLinuxContext.isNotBlank()) appendLine("SELinux: ${server.seLinuxContext}")
            if (diagnosticText.isNotBlank()) appendLine(diagnosticText.trimEnd())
        }
    }
}

/** UI events. Implementations hold any Activity reference so composables stay stateless. */
@Stable
interface NaruruActions {
    fun startRoot()
    fun openDeveloperOptions()
    fun discoverWireless()
    fun openPairingNotifications()
    fun updateConnectEndpoint(value: String)
    fun startWireless()
    fun copyText(text: String)
    fun setLogSheetVisible(visible: Boolean)
    fun openApp(app: AuthorizedAppItem)
    fun openAppDetails(app: AuthorizedAppItem)
    fun uninstallApp(app: AuthorizedAppItem)
    fun setScriptEnabled(script: ScriptItem, enabled: Boolean)
    fun closeScriptUi()
    fun sendScriptUiEvent(scriptId: String, type: String, id: String, value: Any?)
    fun retryScriptUi(scriptId: String)
    fun runScriptNow(scriptId: String)
    fun openUrl(url: String)
    fun openScript(scriptId: String)
    fun openScriptDetails(scriptId: String)
    fun deleteScript(scriptId: String)
    fun confirmScriptImport()
    fun cancelScriptImport()
    fun setScriptTriggerEnabled(scriptId: String, trigger: String, enabled: Boolean)
    fun reimportScript(scriptId: String)
    fun importScript()
    fun setGrant(app: AuthorizedAppItem, allow: Boolean)
    fun setRootAutoStart(enabled: Boolean)
    fun setBootAutoStart(enabled: Boolean) = setRootAutoStart(enabled)
    fun setWatchdogEnabled(enabled: Boolean) = Unit
    fun setAutoUpdateService(enabled: Boolean) = Unit
    fun setAdbTcpEnabled(enabled: Boolean) = Unit
    fun closeAdbTcpPortNow() = Unit
    fun setAdbTcpPortMode(mode: AdbTcpPortMode) = Unit
    fun setAdbTcpCustomPort(port: Int) = Unit
    fun setStopAfterBootAdbTcp(enabled: Boolean) = Unit
    fun setDisableWirelessAfterStart(enabled: Boolean) = Unit
    fun setPairingMode(mode: PairingMode) = Unit
    fun setTvTcpPort(port: Int, restartNow: Boolean) = Unit
    fun pairWithCode(endpoint: String, code: String) = Unit
    fun startDialogPairingDiscovery() = Unit
    fun stopDialogPairingDiscovery() = Unit
    fun openBatteryOptimizationSettings() = Unit
    fun openNotificationChannelSettings() = Unit
    fun openAccessibilitySettings() = Unit
    fun openStartupDetails() = Unit
    fun openAdbTcpDetails() = Unit
    fun stopServer(clear: Boolean)

    /** No-op actions for previews and tests. */
    object Empty : NaruruActions {
        override fun startRoot() = Unit
        override fun openDeveloperOptions() = Unit
        override fun discoverWireless() = Unit
        override fun openPairingNotifications() = Unit
        override fun updateConnectEndpoint(value: String) = Unit
        override fun startWireless() = Unit
        override fun copyText(text: String) = Unit
        override fun setLogSheetVisible(visible: Boolean) = Unit
        override fun openApp(app: AuthorizedAppItem) = Unit
        override fun openAppDetails(app: AuthorizedAppItem) = Unit
        override fun uninstallApp(app: AuthorizedAppItem) = Unit
        override fun setScriptEnabled(script: ScriptItem, enabled: Boolean) = Unit
        override fun closeScriptUi() = Unit
        override fun sendScriptUiEvent(scriptId: String, type: String, id: String, value: Any?) = Unit
        override fun retryScriptUi(scriptId: String) = Unit
        override fun runScriptNow(scriptId: String) = Unit
        override fun openUrl(url: String) = Unit
        override fun openScript(scriptId: String) = Unit
        override fun openScriptDetails(scriptId: String) = Unit
        override fun deleteScript(scriptId: String) = Unit
        override fun confirmScriptImport() = Unit
        override fun cancelScriptImport() = Unit
        override fun setScriptTriggerEnabled(scriptId: String, trigger: String, enabled: Boolean) = Unit
        override fun reimportScript(scriptId: String) = Unit
        override fun importScript() = Unit
        override fun setGrant(app: AuthorizedAppItem, allow: Boolean) = Unit
        override fun setRootAutoStart(enabled: Boolean) = Unit
        override fun stopServer(clear: Boolean) = Unit
    }
}
