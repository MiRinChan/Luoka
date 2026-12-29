package io.github.libreluoka.naruru

import android.Manifest
import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import io.github.libreluoka.naruru.ui.ScriptItem
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.libreluoka.naruru.scripts.ScriptActivityBridge
import io.github.libreluoka.naruru.scripts.ScriptBus
import io.github.libreluoka.naruru.ui.AuthorizedAppItem
import io.github.libreluoka.naruru.ui.ConnectionCheck
import io.github.libreluoka.naruru.ui.NaruruActions
import io.github.libreluoka.naruru.ui.NaruruApp
import io.github.libreluoka.naruru.ui.NavRoute
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class NaruruActivity : ComponentActivity() {
    private lateinit var viewModel: NaruruViewModel
    private var connectionSearch: Job? = null
    private var returningFromNotifications = false
    private val localNetworkLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) findPairedConnection() else WirelessAdbController.localNetworkDenied()
        }

    private var notificationPermissionRequested = false
    private var userInteracted by mutableStateOf(false)

    private val scriptPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::stageScriptZip)
    }

    private var pickerOwnerId = java.util.UUID.randomUUID().toString()
    private var activePickerGeneration: Long? = null
    private var directoryLauncher: ActivityResultLauncher<Uri?>? = null

    // A late result must retain its original generation even after a new launch.
    private fun registerDirectoryPicker(generation: Long) {
        directoryLauncher?.unregister()
        activePickerGeneration = generation
        directoryLauncher = activityResultRegistry.register(
            "script-tree-$pickerOwnerId-$generation", ActivityResultContracts.OpenDocumentTree(),
        ) { uri ->
            ScriptBus.host.deliverDirectoryPickerResult(pickerOwnerId, generation, uri)
            if (activePickerGeneration == generation) activePickerGeneration = null
        }
    }

    private val scriptActivityBridge = object : ScriptActivityBridge {
        override fun currentLocaleTag(): String =
            resources.configuration.locales[0]?.toLanguageTag() ?: Locale.getDefault().toLanguageTag()

        override fun launchDirectoryPicker() {
            runOnUiThread {
                if (isFinishing || isDestroyed || isChangingConfigurations) return@runOnUiThread
                val generation = ScriptBus.host.claimPicker(this, pickerOwnerId) ?: return@runOnUiThread
                try {
                    registerDirectoryPicker(generation)
                    directoryLauncher!!.launch(null)
                } catch (_: RuntimeException) {
                    activePickerGeneration = null
                    ScriptBus.host.deliverDirectoryPickerResult(pickerOwnerId, generation, null)
                }
            }
        }

        override fun startActivityChooser(intent: Intent, cancelled: () -> Boolean) {
            runOnUiThread {
                if (!cancelled() && !isFinishing && !isDestroyed) {
                    startActivity(intent)
                }
            }
        }
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            viewModel.discoverWireless(this)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ApiCompat.setNavigationBarContrastEnforced(window, false)
        notificationPermissionRequested =
            savedInstanceState?.getBoolean(STATE_NOTIFICATION_REQUESTED) == true

        NaruruBridge.init()
        val appContext = applicationContext
        ScriptBus.initialize(appContext)
        viewModel = ViewModelProvider(this)[NaruruViewModel::class.java]
        pickerOwnerId = savedInstanceState?.getString("pickerOwner") ?: pickerOwnerId
        savedInstanceState?.getLong("pickerGeneration")?.takeIf { it != 0L }?.let(::registerDirectoryPicker)
        ScriptBus.host.attachActivity(scriptActivityBridge)
        ScriptNotifications.ensureChannel(appContext)
        handleScriptIntent(intent)
        NaruruBridge.attachManager(appContext)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.runRefreshLoop() }
        }

        val actions = ActivityActions()
        // Binder delivery can follow the first disconnected snapshot on a cold launch.
        setContent {
            val state = viewModel.uiState
            val start = viewModel.landingRoute
            if (start == null) {
                val waiting = viewModel.expectServer && savedInstanceState == null
                LaunchedEffect(state.server.connected) {
                    if (!state.server.connected) delay(if (waiting) 5500L else 500L)
                    if (viewModel.landingRoute == null) {
                        if (!viewModel.uiState.server.connected) viewModel.forgetConnectionHint()
                        viewModel.landingRoute =
                            if (viewModel.uiState.server.connected) NavRoute.Apps else NavRoute.Home
                    }
                }
                ConnectionCheck(waiting) { viewModel.landingRoute = NavRoute.Home }
            } else {
                NaruruApp(
                    state = state,
                    actions = actions,
                    initialRoute = start,
                    followStartupConnection = savedInstanceState == null &&
                        start == NavRoute.Home && !userInteracted,
                )
            }
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        userInteracted = true
    }

    override fun onResume() {
        super.onResume()
        ScriptBus.host.attachActivity(scriptActivityBridge)
        viewModel.refreshSystemState()
        // Background activity launch rules can block the permission dialog; recover it here.
        NaruruBridge.showPendingRequestDialogIfAny(this)
        if (returningFromNotifications) {
            returningFromNotifications = false
            if (WirelessPairingService.canNotify(this)) viewModel.discoverWireless(this)
        }
    }

    override fun onDestroy() {
        if (!isChangingConfigurations && isFinishing) ScriptBus.host.cancelDirectoryPickerForOwner(pickerOwnerId)
        directoryLauncher?.unregister()
        ScriptBus.host.detachActivity(scriptActivityBridge)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_NOTIFICATION_REQUESTED, notificationPermissionRequested)
        outState.putString("pickerOwner", pickerOwnerId)
        activePickerGeneration?.let { outState.putLong("pickerGeneration", it) }
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        connectionSearch?.cancel()
        super.onStop()
    }

    private fun findPairedConnection() {
        val guid = viewModel.uiState.wireless.pairedGuid
        if (guid.isBlank() || connectionSearch?.isActive == true) return
        connectionSearch = lifecycleScope.launch {
            val generation = WirelessAdbController.findPairedConnection(this@NaruruActivity)
            var timedOut = false
            try {
                val endpoint = withTimeoutOrNull(12_000L) {
                    var address = WirelessAdbController.pairedConnection(generation, guid)
                    while (address != null && address.isBlank()) {
                        delay(200)
                        address = WirelessAdbController.pairedConnection(generation, guid)
                    }
                    address
                }
                timedOut = endpoint == null
                if (endpoint != null && viewModel.uiState.wireless.pairedGuid == guid) {
                    viewModel.startWireless(endpoint)
                }
            } finally {
                WirelessAdbController.endConnectionSearch(generation, timedOut)
            }
        }
    }

    // WirelessAdbController requests local network access with the platform request code API.
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == WirelessAdbController.PERMISSION_REQUEST) {
            WirelessAdbController.onPermissionResult(
                this,
                grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED,
            )
        }
    }

    /** Binds UI events to the ViewModel, supplying this Activity where the bridge needs one. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleScriptIntent(intent)
    }

    private fun handleScriptIntent(intent: Intent) {
        ScriptNotifications.consume(this, intent)?.let(viewModel::openScript)
    }

    private fun launchAction(app: AuthorizedAppItem, intent: Intent?) {
        // Package intents resolve in the manager's profile only.
        if (app.userId == viewModel.currentUserId && intent != null) {
            try {
                startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                // The package may have disappeared since the list was loaded.
            } catch (_: SecurityException) {
                // Device policy can restrict these actions.
            }
        }
        Toast.makeText(this, R.string.app_action_unavailable, Toast.LENGTH_SHORT).show()
    }

    private inner class ActivityActions : NaruruActions {
        override fun startRoot() = viewModel.startRoot()
        override fun openDeveloperOptions() = viewModel.openDeveloperOptions(this@NaruruActivity)
        override fun openPairingNotifications() {
            val intent = ApiCompat.notificationSettingsIntent(this@NaruruActivity)
            returningFromNotifications = true
            runCatching { startActivity(intent) }
        }
        override fun discoverWireless() {
            connectionSearch?.cancel()
            if (!SystemEnvironment.supportsTlsWirelessDebugging(this@NaruruActivity)) {
                viewModel.discoverWireless(this@NaruruActivity)
                return
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                !notificationPermissionRequested &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionRequested = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.discoverWireless(this@NaruruActivity)
            }
        }
        override fun updateConnectEndpoint(value: String) = viewModel.updateConnectEndpoint(value)
        override fun startWireless() {
            val wireless = viewModel.uiState.wireless
            if (!wireless.isPaired || wireless.busy || connectionSearch?.isActive == true) return
            when {
                wireless.canStart -> viewModel.startWireless()
                Build.VERSION.SDK_INT >= 37 && checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) !=
                    PackageManager.PERMISSION_GRANTED -> localNetworkLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                else -> findPairedConnection()
            }
        }
        override fun copyText(text: String) = viewModel.copyText(text)
        override fun setLogSheetVisible(visible: Boolean) = viewModel.setLogSheetVisible(visible)
        override fun openApp(app: AuthorizedAppItem) =
            launchAction(app, packageManager.getLaunchIntentForPackage(app.packageName))

        override fun openAppDetails(app: AuthorizedAppItem) =
            launchAction(app, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null)))

        override fun uninstallApp(app: AuthorizedAppItem) =
            launchAction(app, Intent(Intent.ACTION_DELETE, Uri.fromParts("package", app.packageName, null)))

        override fun closeScriptUi() = viewModel.closeScriptUi()
        override fun sendScriptUiEvent(scriptId: String, type: String, id: String, value: Any?) =
            viewModel.sendScriptUiEvent(scriptId, type, id, value)
        override fun retryScriptUi(scriptId: String) = viewModel.openScript(scriptId)
        override fun runScriptNow(scriptId: String) = viewModel.runScriptNow(scriptId)
        override fun openUrl(url: String) {
            if (io.github.libreluoka.naruru.scripts.ScriptUiNodeParser.safeUrl(url)) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    return
                } catch (_: ActivityNotFoundException) {
                } catch (_: SecurityException) {
                }
            }
            Toast.makeText(this@NaruruActivity, R.string.app_action_unavailable, Toast.LENGTH_SHORT).show()
        }
        override fun openScript(scriptId: String) = viewModel.openScript(scriptId)
        override fun setScriptEnabled(script: ScriptItem, enabled: Boolean) = viewModel.setScriptEnabled(script.id, enabled)
        override fun openScriptDetails(scriptId: String) = Unit
        override fun deleteScript(scriptId: String) = viewModel.deleteScript(scriptId)
        override fun importScript() = scriptPicker.launch(
            arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"),
        )
        override fun reimportScript(scriptId: String) = importScript()
        override fun confirmScriptImport() = viewModel.confirmScriptImport()
        override fun cancelScriptImport() = viewModel.cancelScriptImport()
        override fun setScriptTriggerEnabled(scriptId: String, trigger: String, enabled: Boolean) =
            viewModel.setScriptTriggerEnabled(scriptId, trigger, enabled)

        override fun setGrant(app: AuthorizedAppItem, allow: Boolean) = viewModel.setGrant(app, allow)
        override fun setRootAutoStart(enabled: Boolean) = viewModel.setBootAutoStart(enabled)
        override fun setBootAutoStart(enabled: Boolean) = viewModel.setBootAutoStart(enabled)
        override fun setWatchdogEnabled(enabled: Boolean) = viewModel.setWatchdogEnabled(enabled)
        override fun setAutoUpdateService(enabled: Boolean) = viewModel.setAutoUpdateService(enabled)
        override fun setAdbTcpEnabled(enabled: Boolean) = viewModel.setAdbTcpEnabled(enabled)
        override fun closeAdbTcpPortNow() = viewModel.closeAdbTcpPortNow()
        override fun setAdbTcpPortMode(mode: AdbTcpPortMode) = viewModel.setAdbTcpPortMode(mode)
        override fun setAdbTcpCustomPort(port: Int) = viewModel.setAdbTcpCustomPort(port)
        override fun setStopAfterBootAdbTcp(enabled: Boolean) = viewModel.setStopAfterBootAdbTcp(enabled)
        override fun setDisableWirelessAfterStart(enabled: Boolean) =
            viewModel.setDisableWirelessAfterStart(enabled)
        override fun setPairingMode(mode: PairingMode) = viewModel.setPairingMode(mode)
        override fun setTvTcpPort(port: Int, restartNow: Boolean) = viewModel.setTvTcpPort(port, restartNow)
        override fun pairWithCode(endpoint: String, code: String) = viewModel.pairWithCode(endpoint, code)
        override fun startDialogPairingDiscovery() = viewModel.startDialogPairingDiscovery()
        override fun stopDialogPairingDiscovery() = viewModel.stopDialogPairingDiscovery()
        override fun openBatteryOptimizationSettings() {
            val requestIntent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.fromParts("package", packageName, null),
            )
            try {
                startActivity(requestIntent)
            } catch (_: RuntimeException) {
                runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        }
        override fun openNotificationChannelSettings() {
            val intent = ApiCompat.notificationSettingsIntent(this@NaruruActivity)
            runCatching { startActivity(intent) }
        }
        override fun openAccessibilitySettings() {
            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        override fun stopServer(clear: Boolean) = viewModel.stopServer(clear)
    }

    private companion object {
        const val STATE_NOTIFICATION_REQUESTED = "notificationPermissionRequested"
    }
}
