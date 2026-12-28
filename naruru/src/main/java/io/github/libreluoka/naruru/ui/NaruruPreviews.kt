package io.github.libreluoka.naruru.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import io.github.libreluoka.naruru.ui.theme.NaruruTheme
import io.github.libreluoka.naruru.scripts.ScriptUiNode as Node
import io.github.libreluoka.naruru.scripts.ScriptUiSessionState

/** Light and dark phone previews; the theme follows the preview's night mode. */
@Preview(name = "Light", showBackground = true, widthDp = 400, heightDp = 880)
@Preview(
    name = "Dark",
    showBackground = true,
    widthDp = 400,
    heightDp = 880,
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL,
)
annotation class LightDarkPreviews

private object PreviewSamples {
    private val previewSettings = SettingsState(
        themeMode = ThemeMode.System,
        dynamicColor = false,
        rootAutoStart = true,
    )

    private val apps = listOf(
        AuthorizedAppItem(
            key = "0:10231:com.example.terminal",
            packageName = "com.example.terminal",
            label = "Terminal Emulator",
            uid = 10231,
            userId = 0,
            mode = GrantMode.Shell,
            rawMode = 0,
            signingDigest = "a1b2c3d4",
            grant = GrantState.Allowed,
        ),
        AuthorizedAppItem(
            key = "0:10388:com.example.appmanager",
            packageName = "com.example.appmanager",
            label = "App Manager",
            uid = 10388,
            userId = 0,
            mode = GrantMode.Shell,
            rawMode = 0,
            signingDigest = "e5f6a7b8",
            grant = GrantState.Undecided,
        ),
        AuthorizedAppItem(
            key = "10:1010412:com.example.filemanager",
            packageName = "com.example.filemanager",
            label = "Files Pro",
            uid = 1010412,
            userId = 10,
            mode = GrantMode.Root,
            rawMode = 1,
            signingDigest = "c9d0e1f2",
            grant = GrantState.Denied,
        ),
        AuthorizedAppItem(
            key = "0:10502:com.example.automation",
            packageName = "com.example.automation",
            label = "Automation Hub",
            uid = 10502,
            userId = 0,
            mode = GrantMode.Shell,
            rawMode = 0,
            signingDigest = "a3b4c5d6",
            grant = GrantState.Allowed,
            applyState = GrantApplyState.Pending,
        ),
        AuthorizedAppItem(
            key = "0:10611:com.example.firewall",
            packageName = "com.example.firewall",
            label = "Firewall",
            uid = 10611,
            userId = 0,
            mode = GrantMode.Shell,
            rawMode = 0,
            signingDigest = "e7f8a9b0",
            grant = GrantState.Denied,
            applyState = GrantApplyState.Error,
        ),
    )

    val disconnected = NaruruUiState(
        scripts = listOf(
            ScriptItem("dev.example.ims", "Pixel IMS", version = "1.0.0", author = "Luoka", enabled = true),
            ScriptItem("dev.example.focus", "Focus", version = "0.4.2", author = "Luoka", enabled = false),
        ),
        apps = listOf(apps[0], apps[2]),
        server = ServerStatusState(
            connected = false,
            diagnostics = "Manager connection rejected: start the matching LibreLuoka server",
        ),
        wireless = WirelessAdbState(
            status = "Discovered Wireless debugging service adb-0A1B2C3D-xyz",
            pairedGuid = "adb-0A1B2C3D-xyz",
            pairingEndpoint = "192.168.1.42:37145",
            connectEndpoint = "192.168.1.42:41827",
        ),
        settings = previewSettings,
        startupLog = "Starting root server (abi=arm64-v8a)...\nRoot shell OK\n",
        scriptLogEntries = listOf(
            LogEntry("Focus", "Retrying background listener after wake", "09:38:12.400", LogLevel.Warn, "dev.example.focus",
                timestampMs = System.currentTimeMillis() - 3 * 60_000L),
            LogEntry("Pixel IMS", "IMS registered", "09:41:03.025", LogLevel.Notify, "dev.example.ims",
                timestampMs = System.currentTimeMillis() - 18_000L),
        ),
    )

    val connected = NaruruUiState(
        scripts = listOf(
            ScriptItem(
                "dev.example.ims",
                "Pixel IMS",
                version = "1.0.0",
                author = "Luoka",
                enabled = true,
                triggers = listOf("onStart", "onUnlock", "background"),
                enabledTriggers = setOf("onStart"),
            ),
            ScriptItem("dev.example.focus", "Focus", version = "0.4.2", author = "Luoka", enabled = false),
        ),
        scriptLogEntries = listOf(
            LogEntry("Focus", "Screen unlocked trigger finished", "09:29:14.110", LogLevel.Notify, "dev.example.focus",
                timestampMs = System.currentTimeMillis() - 12 * 60_000L),
            LogEntry("Pixel IMS", "IMS registered", "09:41:03.025", LogLevel.Notify, "dev.example.ims",
                timestampMs = System.currentTimeMillis() - 15_000L),
        ),
        server = ServerStatusState(
            connected = true,
            version = 13,
            uid = 2000,
            seLinuxContext = "u:r:shell:s0",
            diagnostics = "server running; pid=4242",
        ),
        apps = apps,
        settings = previewSettings,
        startupLog = "Wireless start command completed successfully\n",
    )
}

@LightDarkPreviews
@Composable
private fun HomeStoppedPreview() {
    NaruruApp(state = NaruruUiState(), actions = NaruruActions.Empty)
}

@LightDarkPreviews
@Composable
private fun HomeDisconnectedPreview() {
    NaruruApp(state = PreviewSamples.disconnected, actions = NaruruActions.Empty)
}

@LightDarkPreviews
@Composable
private fun HomeConnectedPreview() {
    NaruruApp(state = PreviewSamples.connected, actions = NaruruActions.Empty)
}

@Preview(name = "Expressive dark", widthDp = 360, heightDp = 640)
@Composable
private fun HomeDarkPreview() {
    val state = PreviewSamples.connected
    NaruruApp(
        state = state.copy(settings = state.settings.copy(themeMode = ThemeMode.Dark)),
        actions = NaruruActions.Empty,
    )
}

@LightDarkPreviews
@Composable
private fun AppsScreenPreview() {
    NaruruApp(
        state = PreviewSamples.connected,
        actions = NaruruActions.Empty,
        initialRoute = NavRoute.Apps,
    )
}

@LightDarkPreviews
@Composable
private fun SettingsScreenPreview() {
    NaruruApp(
        state = PreviewSamples.connected,
        actions = NaruruActions.Empty,
        initialRoute = NavRoute.Settings,
    )
}

@LightDarkPreviews
@Composable
private fun RishScriptUiPreview() {
    val session = ScriptUiSessionState(
        scriptId = "io.github.libreluoka.rish",
        scriptName = "在终端应用中使用",
        loading = false,
        running = true,
        hasCustomUi = true,
        nodes = listOf(
            Node.Card(listOf(
                Node.CardHeader("导出 rish 文件", icon = "terminal"),
                Node.Text("将两个文件导出到终端应用（如Termux）可访问的目录。终端首次请求访问Luoka时，请选择“允许”。", style = "muted"),
                Node.CodeBlock("rish\nrish_shizuku.dex"),
                Node.Button("export_dir", "导出文件", primary = true, icon = "folder_open"),
                Node.Button("share_zip", "分享压缩包", icon = "share"),
            )),
            Node.Card(listOf(
                Node.Text("终端使用方式", style = "title_small"),
                Node.Text("将 RISH_APPLICATION_ID 设置为终端应用的包名（若当前 UID 仅包含一个应用可省略），然后运行 rish：", style = "muted"),
                Node.CodeBlock("RISH_APPLICATION_ID=com.termux sh rish"),
                Node.CopyButton("copy_cmd", "复制命令", "RISH_APPLICATION_ID=com.termux sh rish"),
            )),
        ),
    )
    NaruruApp(
        state = PreviewSamples.connected.copy(activeScriptUi = session),
        actions = NaruruActions.Empty,
        initialRoute = NavRoute.ScriptUi,
    )
}

@Preview(name = "Wireless Pairing Sheet", showBackground = true, widthDp = 400)
@Composable
private fun WirelessDialogPreview() {
    NaruruTheme(dynamicColor = false) {
        WirelessPairingDialog(
            state = WirelessAdbState(notificationActive = true),
            actions = NaruruActions.Empty,
            onDismiss = {},
        )
    }
}

@Preview(name = "ADB Dialog", showBackground = true, widthDp = 400)
@Composable
private fun AdbDialogPreview() {
    NaruruTheme(dynamicColor = false) {
        AdbCommandDialog(
            command = ADB_START_COMMAND,
            onCopy = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "Tablet", showBackground = true, widthDp = 1024, heightDp = 720)
@Composable
private fun HomeTabletPreview() {
    NaruruApp(state = PreviewSamples.connected, actions = NaruruActions.Empty)
}

@Preview(name = "Diagnostics", showBackground = true, widthDp = 400)
@Composable
private fun DiagnosticsPreview() {
    NaruruTheme(dynamicColor = false) {
        DiagnosticsSheet(
            state = PreviewSamples.disconnected,
            onCopy = {},
            onDismiss = {},
        )
    }
}

@LightDarkPreviews
@Composable
private fun PermissionDialogPromptPreview() {
    NaruruTheme(dynamicColor = false) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            PermissionDialogCard(
                state = PermissionDialogUiState(
                    packageName = "com.example.appmanager",
                    appLabel = "App Manager",
                    userId = 0,
                    phase = PermissionPromptPhase.Prompt,
                ),
                onAllow = {},
                onDeny = {},
                onRetry = {},
                onCancel = {},
            )
        }
    }
}

@Preview(name = "Permission Error", showBackground = true, widthDp = 400)
@Composable
private fun PermissionDialogErrorPreview() {
    NaruruTheme(dynamicColor = false) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            PermissionDialogCard(
                state = PermissionDialogUiState(
                    packageName = "com.example.filemanager",
                    appLabel = "Files Pro",
                    userId = 10,
                    phase = PermissionPromptPhase.Error,
                ),
                onAllow = {},
                onDeny = {},
                onRetry = {},
                onCancel = {},
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun WirelessFoundPreview() {
    NaruruTheme(dynamicColor = false) {
        WirelessPairingDialog(WirelessAdbState(notificationActive = true, pairingEndpoint = "127.0.0.1:35001"), NaruruActions.Empty, {})
    }
}

@Preview(showBackground = true)
@Composable
private fun WirelessNotificationsOffPreview() {
    NaruruTheme(dynamicColor = false) {
        WirelessPairingDialog(WirelessAdbState(notificationsEnabled = false), NaruruActions.Empty, {})
    }
}

@Preview(showBackground = true)
@Composable
private fun WirelessPairedPreview() {
    NaruruTheme(dynamicColor = false) {
        WirelessPairingDialog(WirelessAdbState(pairedGuid = "adb-test", status = "Paired with device adb-test"), NaruruActions.Empty, {})
    }
}

@Preview(showBackground = true)
@Composable
private fun HomePairedIdlePreview() {
    NaruruApp(
        state = NaruruUiState(wireless = WirelessAdbState(
            pairedGuid = "adb-test", status = "Wireless start command completed successfully",
        )),
        actions = NaruruActions.Empty,
    )
}

@Preview(showBackground = true)
@Composable
private fun LongAppsPreview() {
    val apps = List(24) { i ->
        val app = PreviewSamples.connected.apps[i % 3]
        app.copy(key = "preview-$i", label = "${app.label} ${i + 1}")
    }
    NaruruApp(PreviewSamples.connected.copy(apps = apps), NaruruActions.Empty, NavRoute.Apps)
}

@Preview(showBackground = true)
@Composable
private fun HomeRootPreview() {
    NaruruApp(PreviewSamples.connected.copy(
        server = PreviewSamples.connected.server.copy(uid = 0, seLinuxContext = "u:r:su:s0"),
        settings = SettingsState(themeMode = ThemeMode.Dark, preferredMethod = StartMethod.Root),
    ), NaruruActions.Empty)
}

@Preview(showBackground = true)
@Composable
private fun GestureInsetPreview() {
    NaruruApp(
        PreviewSamples.connected.copy(settings = SettingsState(themeMode = ThemeMode.Dark)),
        NaruruActions.Empty,
        barInsets = WindowInsets(top = 32.dp, bottom = 28.dp),
    )
}

@LightDarkPreviews
@Composable
private fun ScriptImportDialogPreview() {
    NaruruTheme(dynamicColor = false) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            val script = PreviewSamples.connected.scripts.first()
            PermissionDialogCard(
                PermissionDialogUiState(script.id, script.name, 0, mode = PermissionPromptMode.ScriptImport),
                onAllow = {}, onDeny = {}, onRetry = {}, onCancel = {},
            )
        }
    }
}

@LightDarkPreviews
@Composable
private fun AppsOfflinePreview() {
    NaruruApp(
        state = PreviewSamples.disconnected,
        actions = NaruruActions.Empty,
        initialRoute = NavRoute.Apps,
    )
}

@LightDarkPreviews
@Composable
private fun ScriptDetailPreview() {
    NaruruApp(
        state = PreviewSamples.connected,
        actions = NaruruActions.Empty,
        initialRoute = NavRoute.ScriptDetail,
        initialDetailId = PreviewSamples.connected.scripts.first().id,
    )
}

@LightDarkPreviews
@Composable
fun ScriptUiPreview() {
    val session = ScriptUiSessionState("dev.pixel.ims", "Pixel IMS", loading = false, running = true,
        hasCustomUi = true, nodes = listOf(
            Node.Banner("Pixel IMS", "SIM 1 · Connected"),
            Node.Section("Calling"),
            Node.Switch("lte", "VoLTE", true, "Use LTE for voice calls"),
            Node.Switch("wifi", "Wi-Fi calling", false),
            Node.Divider,
            Node.ListItem("sim", "Preferred SIM", "Mobile data", "SIM 1", true),
            Node.Row(listOf(Node.Button("reset", "Reset"), Node.Button("apply", "Apply", primary = true))),
            Node.Output(listOf("IMS registered", "Voice over LTE available")),
            Node.Link("Learn more", "https://developer.android.com"),
        ))
    NaruruApp(NaruruUiState(activeScriptUi = session), NaruruActions.Empty, NavRoute.ScriptUi)
}
