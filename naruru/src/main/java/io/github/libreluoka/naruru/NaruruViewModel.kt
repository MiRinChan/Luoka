package io.github.libreluoka.naruru

import android.graphics.BitmapFactory
import android.widget.Toast
import io.github.libreluoka.naruru.scripts.*
import io.github.libreluoka.naruru.ui.LogLevel
import io.github.libreluoka.naruru.ui.PendingScriptImport
import io.github.libreluoka.naruru.ui.PermissionPromptPhase
import io.github.libreluoka.naruru.ui.ScriptItem
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.libreluoka.naruru.ui.AuthorizedAppItem
import io.github.libreluoka.naruru.ui.GrantApplyState
import io.github.libreluoka.naruru.ui.GrantState
import io.github.libreluoka.naruru.ui.NavRoute
import io.github.libreluoka.naruru.ui.StartMethod
import io.github.libreluoka.naruru.ui.NaruruUiState
import io.github.libreluoka.naruru.ui.ServerStatusState
import io.github.libreluoka.naruru.ui.SettingsState
import io.github.libreluoka.naruru.ui.SystemStatusState
import io.github.libreluoka.naruru.ui.WirelessAdbState
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns the immutable [NaruruUiState] and translates UI events into [NaruruBridge] calls.
 *
 * It lives in the root package because the snapshot field layout and grant decision
 * constants are package-private Java contracts.
 */
class NaruruViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext

    val currentUserId = Process.myUid() / PER_USER_RANGE
    private var uiGeneration = 0L

    fun openScript(scriptId: String) {
        if (scriptId.isBlank()) return
        val generation = ++uiGeneration
        val name = uiState.scripts.find { it.id == scriptId }?.name ?: scriptId
        uiState = uiState.copy(activeScriptUi = ScriptUiSessionState(scriptId, name), showLogSheet = false)
        ScriptBus.runtime.openUiSession(scriptId) { state ->
            viewModelScope.launch {
                if (generation == uiGeneration) uiState = uiState.copy(activeScriptUi = state)
            }
        }
    }

    fun closeScriptUi() {
        val current = uiState.activeScriptUi ?: return
        uiGeneration++
        ScriptBus.runtime.closeUiSession(current.scriptId)
        uiState = uiState.copy(activeScriptUi = null)
    }

    fun sendScriptUiEvent(scriptId: String, type: String, id: String, value: Any?) =
        ScriptBus.runtime.sendUiEvent(scriptId, type, id, value)

    fun runScriptNow(scriptId: String) = ScriptBus.runtime.runManual(scriptId)

    override fun onCleared() {
        closeScriptUi()
        super.onCleared()
    }

    var landingRoute by mutableStateOf<NavRoute?>(null)

    var uiState by mutableStateOf(NaruruUiState())
        private set

    private val scriptRepository = ScriptBus.repository
    private val grants = ScriptBus.grants
    private val scriptIcons = LruCache<String, ImageBitmap>(48)
    private val scriptLock = Mutex()
    private var pendingParsedPackage: ParsedScriptPackage? = null

    private val bootCount = Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
    val expectServer = bootCount >= 0 && NaruruBridge.getSetting(appContext, KEY_CONNECTED_BOOT, -1) == bootCount

    private var grantRevision = 0L
    private val refreshSignal = Channel<Unit>(Channel.CONFLATED)
    private val iconCache = LruCache<String, ImageBitmap>(ICON_CACHE_ENTRIES)
    private val missingIcons: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val iconSizePx = (ICON_SIZE_DP * application.resources.displayMetrics.density)
        .toInt().coerceAtLeast(1)

    private var lastDiscoveredConnect = ""
    private var rootStartedAtMs = 0L

    // init launches Dispatchers.IO work reading iconCache, missingIcons, and iconSizePx;
    // keep all property declarations above it.
    init {
        changeScripts {}
        viewModelScope.launch(Dispatchers.IO) { runCatching { ScriptBus.logs.entries() } }
        viewModelScope.launch(Dispatchers.IO) {
            val settings = loadSettings()
            val system = readSystemStatus()
            val adbCmd = NaruruAssets.getAdbStartCommand(appContext)
            withContext(Dispatchers.Main) {
                uiState = uiState.copy(
                    settings = settings,
                    systemStatus = system,
                    adbStartCommand = adbCmd,
                )
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val live = grants.liveApps
                val cached = readApps(live)
                withContext(Dispatchers.Main) {
                    if (live === grants.liveApps && !uiState.server.connected && uiState.apps.isEmpty() && cached.isNotEmpty()) {
                        uiState = uiState.copy(apps = grants.overlay(cached))
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "initial cached app preload failed", error)
            }
        }
        viewModelScope.launch {
            ScriptBus.logs.updates.collect { uiState = uiState.copy(scriptLogEntries = it) }
        }
    }

    private fun decodeIcon(bytes: ByteArray): ImageBitmap? = try {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val size = maxOf(options.outWidth, options.outHeight)
        if (size !in 1..8192) null else {
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (size / options.inSampleSize > 192) {
                options.inSampleSize *= 2
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
        }
    } catch (_: Exception) {
        null
    }

    private fun loadScripts() = scriptRepository.list().map { item ->
        val m = item.manifest
        val icon = m.icon?.let { path ->
            scriptIcons.get(m.id) ?: runCatching {
                decodeIcon(File(scriptRepository.packageDir(m.id), path).readBytes())
            }.getOrNull()?.also { scriptIcons.put(m.id, it) }
        }
        ScriptItem(
            id = m.id, name = m.name, version = m.version, description = m.description, enabled = item.enabled,
            triggers = m.triggers, icon = icon, author = m.author, enabledTriggers = item.enabledTriggers,
            packageSizeBytes = item.packageSizeBytes,
        )
    }

    private fun scriptError(error: Exception) {
        if (error is ScriptPackageError.SourceTooLarge) {
            Toast.makeText(appContext, appContext.getString(R.string.script_source_large, error.path), Toast.LENGTH_LONG).show()
            return
        }
        val message = when (error) {
            is ScriptPackageError.TooLarge -> R.string.script_too_large
            is ScriptPackageError.UnpackedTooLarge -> R.string.script_unpacked_large
            is ScriptPackageError.UnsafePath -> R.string.script_unsafe
            is ScriptPackageError.InvalidZip -> R.string.script_bad_zip
            is ScriptPackageError.MissingManifest -> R.string.script_no_manifest
            is ScriptPackageError.InvalidManifest -> R.string.script_bad_manifest
            is ScriptPackageError.UnsupportedVersion -> R.string.script_unsupported
            is ScriptPackageError.MissingEntry -> R.string.script_no_entry
            is ScriptPackageError.MissingIcon -> R.string.script_no_icon
            else -> R.string.script_store_error
        }
        Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
    }

    fun stageScriptZip(uri: Uri) {
        viewModelScope.launch {
            scriptLock.withLock {
                if (pendingParsedPackage != null) return@withLock
                try {
                    val (parsed, prompt) = withContext(Dispatchers.IO) {
                        val bytes = checkNotNull(appContext.contentResolver.openInputStream(uri)).use {
                            ScriptPackageValidator.readBounded(it)
                        } ?: throw ScriptPackageError.TooLarge(ScriptPackageLimits.MAX_ZIP_BYTES + 1L)
                        val parsed = ScriptPackageValidator.parse(bytes).getOrThrow()
                        val m = parsed.manifest
                        ScriptBus.awaitBuiltinSeeding()
                        val old = scriptRepository.get(m.id)?.manifest
                        parsed to PendingScriptImport(
                            m.id, m.name, parsed.iconBytes?.let(::decodeIcon), isUpdate = old != null,
                            existingVersion = old?.version.orEmpty(), incomingVersion = m.version,
                            addedTriggers = if (old == null) emptyList() else m.triggers - old.triggers.toSet(),
                        )
                    }
                    pendingParsedPackage = parsed
                    uiState = uiState.copy(pendingScriptImport = prompt)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    scriptError(error)
                }
            }
        }
    }

    fun cancelScriptImport() {
        if (uiState.pendingScriptImport?.phase == PermissionPromptPhase.Resolving) return
        pendingParsedPackage = null
        uiState = uiState.copy(pendingScriptImport = null)
    }

    fun confirmScriptImport() {
        val parsed = pendingParsedPackage ?: return
        val prompt = uiState.pendingScriptImport ?: return
        if (prompt.phase == PermissionPromptPhase.Resolving) return
        uiState = uiState.copy(pendingScriptImport = prompt.copy(phase = PermissionPromptPhase.Resolving))
        changeScripts(parsed.manifest) {
            scriptRepository.install(parsed, builtinManaged = false)
            ScriptBus.syncRishBridgeState(appContext)
            ScriptBus.runtime.refreshBackground(parsed.manifest.id)
            runCatching {
                ScriptBus.logs.append(LogLevel.Info, "SCRIPT",
                    "Imported ${parsed.manifest.id} (${parsed.manifest.version})", parsed.manifest.id)
            }
            scriptIcons.remove(parsed.manifest.id)
        }
    }

    fun setScriptEnabled(id: String, enabled: Boolean) = changeScripts {
        if (scriptRepository.get(id)?.enabled != enabled && scriptRepository.setEnabled(id, enabled) != null) {
            ScriptBus.syncRishBridgeState(appContext)
            ScriptBus.runtime.onScriptEnabledChanged(id, enabled)
        }
    }

    fun setScriptTriggerEnabled(id: String, trigger: String, enabled: Boolean) = changeScripts {
        scriptRepository.setTriggerEnabled(id, trigger, enabled)
        if (trigger == ScriptTriggers.BACKGROUND) ScriptBus.runtime.refreshBackground(id)
    }

    fun deleteScript(id: String) = changeScripts(deleting = id) {
        if (scriptRepository.delete(id)) {
            ScriptBus.syncRishBridgeState(appContext)
            ScriptBus.runtime.deleted(id)
            ScriptBus.seeder.markUserDeleted(id)
        }
        scriptIcons.remove(id)
    }

    private fun changeScripts(importing: ScriptManifest? = null, deleting: String? = null, change: () -> Unit) {
        viewModelScope.launch {
            scriptLock.withLock {
                try {
                    val scripts = withContext(Dispatchers.IO) {
                        ScriptBus.awaitBuiltinSeeding()
                        change()
                        loadScripts()
                    }
                    if (deleting != null && uiState.activeScriptUi?.scriptId == deleting) closeScriptUi()
                    uiState = uiState.copy(scripts = scripts)
                    if (importing != null) {
                        pendingParsedPackage = null
                        uiState = uiState.copy(pendingScriptImport = null)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (importing != null) {
                        uiState = uiState.copy(
                            pendingScriptImport = uiState.pendingScriptImport?.copy(phase = PermissionPromptPhase.Error),
                        )
                    } else scriptError(error)
                }
            }
        }
    }

    /**
     * Polls the backend while the caller's lifecycle is started. Bridge reads happen on
     * [Dispatchers.IO]; state is published on the caller's (main) dispatcher.
     */
    suspend fun runRefreshLoop() {
        while (currentCoroutineContext().isActive) {
            val delayMs = try {
                val revision = grantRevision
                val snapshot = withContext(Dispatchers.IO) { readBackend() }
                publish(snapshot, revision)
                if (snapshot.server.connected && !uiState.stopping && !uiState.wireless.busy &&
                    uiState.apps.none { it.applyState == GrantApplyState.Pending }
                ) 1000L else REFRESH_INTERVAL_MS
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "refresh loop iteration failed", error)
                REFRESH_INTERVAL_MS
            }
            withTimeoutOrNull(delayMs) { refreshSignal.receive() }
        }
    }

    private fun requestRefresh() {
        refreshSignal.trySend(Unit)
    }

    // ---- Backend reads ----

    private class BackendSnapshot(
        val server: ServerStatusState,
        val apps: List<AuthorizedAppItem>,
        val live: List<AuthorizedAppItem>?,
        val wireless: WirelessAdbController.WirelessSnapshot,
        val notificationsEnabled: Boolean,
        val startupLog: String,
        val systemStatus: SystemStatusState,
        val settings: SettingsState,
    )

    private fun readBackend(): BackendSnapshot {
        val connected = NaruruBridge.isConnected()
        val server = ServerStatusState(
            connected = connected,
            version = NaruruBridge.getServerVersion(),
            uid = NaruruBridge.getServerUid(),
            seLinuxContext = NaruruBridge.getSELinuxContext().orEmpty(),
            diagnostics = NaruruBridge.getServerDiagnostics().orEmpty(),
        )
        if (connected) NaruruBridge.queueAppRefresh(appContext)
        val live = grants.liveApps
        val apps = readApps(live)
        val wireless = NaruruBridge.getWirelessAdbSnapshot()
            ?: WirelessAdbController.WirelessSnapshot("", "", "", "", false)
        return BackendSnapshot(
            server,
            apps,
            live,
            wireless,
            WirelessPairingService.canNotify(appContext),
            NaruruBridge.getStartupLog().orEmpty(),
            readSystemStatus(),
            loadSettings(),
        )
    }

    private fun readApps(live: List<AuthorizedAppItem>?): List<AuthorizedAppItem> {
        val rows = live ?: grants.cachedApps(currentUserId, ::isPackageInstalled)
        return rows.map { app ->
            val icon = if (app.userId == currentUserId) loadIcon(app.packageName) else null
            if (live == null) return@map app.copy(icon = icon)
            val decision = NaruruBridge.getExactGrantDecisionSnapshot(
                app.userId, app.uid, app.packageName, app.signingDigest, app.rawMode,
            )
            val target = grantFromWire(decision[1]) ?: app.grant
            when (decision[0]) {
                GrantDecisionState.STATUS_PENDING, GrantDecisionState.STATUS_SUCCESS ->
                    app.copy(icon = icon, grant = target, applyState = GrantApplyState.Pending)
                GrantDecisionState.STATUS_ERROR -> app.copy(icon = icon, applyState = GrantApplyState.Error)
                else -> app.copy(icon = icon)
            }
        }
    }

    private fun grantFromWire(value: Int): GrantState? = when (value) {
        NaruruBridge.WIRE_FLAG_ALLOWED -> GrantState.Allowed
        NaruruBridge.WIRE_FLAG_DENIED -> GrantState.Denied
        else -> null
    }

    private fun isPackageInstalled(packageName: String): Boolean = try {
        appContext.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: RuntimeException) {
        true
    }

    /** Rasterizes the launcher icon once; scrolling only reads the cache. */
    private fun loadIcon(packageName: String): ImageBitmap? {
        iconCache.get(packageName)?.let { return it }
        if (packageName in missingIcons) return null
        val loaded = AppIconLoader.load(appContext, packageName, iconSizePx, TAG)
        if (loaded != null) {
            iconCache.put(packageName, loaded)
        } else {
            missingIcons += packageName
        }
        return loaded
    }

    // ---- State publication (main thread) ----

    private fun publish(snapshot: BackendSnapshot, revision: Long) {
        val current = uiState
        val raw = snapshot.wireless
        var connect = current.wireless.connectEndpoint
        val discoveredConnect = raw.connectEndpoint
        if (discoveredConnect != lastDiscoveredConnect) {
            if (connect.isBlank() || connect == lastDiscoveredConnect) connect = discoveredConnect
            lastDiscoveredConnect = discoveredConnect
        }

        val status = raw.status.let { if (it == WIRELESS_IDLE_STATUS) "" else it }
        val wireless = WirelessAdbState(
            status = status,
            pairedGuid = raw.pairedGuid,
            busy = raw.busy || status == "Looking for paired device",
            notificationsEnabled = snapshot.notificationsEnabled,
            notificationActive = WirelessPairingService.isActive(),
            pairingEndpoint = raw.pairingEndpoint,
            connectEndpoint = connect,
        )

        val rootStarting = current.rootStarting && !snapshot.server.connected &&
            SystemClock.elapsedRealtime() - rootStartedAtMs < ROOT_START_TIMEOUT_MS
        if (snapshot.server.connected != current.server.connected) {
            val hint = if (snapshot.server.connected) bootCount else -1
            viewModelScope.launch(Dispatchers.IO) {
                NaruruBridge.setSetting(appContext, KEY_CONNECTED_BOOT, hint)
            }
        }
        if (snapshot.server.connected && !current.server.connected) {
            val method = when (snapshot.server.uid) {
                0 -> LastStartMethod.Root
                2000 -> LastStartMethod.Adb
                else -> LastStartMethod.None
            }
            if (method != LastStartMethod.None) {
                viewModelScope.launch(Dispatchers.IO) {
                    StartupConfigStore.recordLastStartMethod(appContext, method)
                }
            }
        }

        val preferred = snapshot.server.preferredMethod(current.settings.preferredMethod)
        if (preferred != current.settings.preferredMethod) {
            viewModelScope.launch(Dispatchers.IO) {
                NaruruBridge.setSetting(appContext, KEY_METHOD, preferred.id)
            }
        }
        val next = current.copy(
            settings = snapshot.settings.copy(preferredMethod = preferred),
            systemStatus = snapshot.systemStatus,
            previousDiagnostics = when {
                snapshot.server.connected -> ""
                current.server.connected -> current.server.diagnostics
                else -> current.previousDiagnostics
            },
            server = snapshot.server,
            apps = if (revision == grantRevision && snapshot.live === grants.liveApps) {
                grants.overlay(snapshot.apps)
            } else current.apps,
            wireless = wireless,
            startupLog = snapshot.startupLog,
            rootStarting = rootStarting,
            rootFailed = !snapshot.server.connected && (current.rootFailed || (current.rootStarting && !rootStarting)),
        )
        if (next != current) uiState = next
    }

    private fun updateWireless(transform: (WirelessAdbState) -> WirelessAdbState) {
        uiState = uiState.copy(wireless = transform(uiState.wireless))
    }

    // ---- Server start ----

    fun forgetConnectionHint() {
        if (!uiState.server.connected) {
            viewModelScope.launch(Dispatchers.IO) {
                NaruruBridge.setSetting(appContext, KEY_CONNECTED_BOOT, -1)
            }
        }
    }

    fun startRoot() {
        if (uiState.rootStarting) return
        rootStartedAtMs = SystemClock.elapsedRealtime()
        uiState = uiState.copy(rootStarting = true, rootFailed = false)
        viewModelScope.launch {
            val started = withContext(Dispatchers.IO) { NaruruBridge.startRootServer(appContext) }
            if (!started) {
                uiState = uiState.copy(
                    rootStarting = false,
                    startupLog = NaruruBridge.getStartupLog().orEmpty(),
                    rootFailed = true,
                )
            }
            requestRefresh()
        }
    }

    fun discoverWireless(activity: Activity) {
        NaruruBridge.discoverWirelessAdb(activity)
        requestRefresh()
    }

    fun updateConnectEndpoint(value: String) = updateWireless { it.copy(connectEndpoint = value) }

    fun startWireless(endpoint: String = uiState.wireless.connectEndpoint.trim()) {
        if (!uiState.wireless.isPaired || endpoint.isBlank()) return
        viewModelScope.launch {
            NaruruBridge.startWirelessAdb(appContext, endpoint)
            requestRefresh()
        }
    }

    // ---- Grants ----

    fun setGrant(app: AuthorizedAppItem, allow: Boolean) {
        grantRevision++
        val target = if (allow) GrantState.Allowed else GrantState.Denied
        if (!uiState.server.connected || grants.needsQueue(app.key)) {
            grants.edit(app, target)
            uiState = uiState.copy(apps = grants.overlay(uiState.apps))
            requestRefresh()
            return
        }
        val value = if (allow) NaruruBridge.WIRE_FLAG_ALLOWED else NaruruBridge.WIRE_FLAG_DENIED
        val accepted = NaruruBridge.requestExactGrantDecision(
            app.userId, app.uid, app.packageName, app.signingDigest, app.rawMode, value,
        )
        if (accepted) {
            uiState = uiState.copy(
                apps = uiState.apps.map {
                    if (it.key == app.key) {
                        it.copy(grant = target, applyState = GrantApplyState.Pending)
                    } else {
                        it
                    }
                },
            )
        }
        requestRefresh()
    }

    // ---- Logs, clipboard, tools ----

    fun setLogSheetVisible(visible: Boolean) {
        uiState = uiState.copy(showLogSheet = visible)
    }

    fun copyText(text: String) = NaruruBridge.copyToClipboard(appContext, text)

    fun openDeveloperOptions(activity: Activity) {
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        try {
            activity.startActivity(devIntent)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Cannot open Developer options; falling back to Settings", error)
            runCatching { activity.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }

    fun stopServer(clear: Boolean) {
        if (!uiState.server.connected || uiState.stopping) return
        uiState = uiState.copy(stopping = true)
        NaruruBridge.requestExit(clear) { result ->
            viewModelScope.launch {
                requestRefresh()
                if (result != 0) {
                    withTimeoutOrNull(5000) {
                        androidx.compose.runtime.snapshotFlow { uiState.server.connected }.first { !it }
                    }
                }
                uiState = uiState.copy(stopping = false)
                val message = when {
                    result == 0 || uiState.server.connected -> R.string.stop_failed
                    result < 0 -> R.string.clear_incomplete
                    clear -> R.string.clear_complete
                    else -> R.string.stop_complete
                }
                android.widget.Toast.makeText(appContext, message, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---- Settings ----

    private var dialogDiscoveryGeneration = -1L

    fun refreshSystemState() {
        missingIcons.clear()
        viewModelScope.launch {
            val (settings, system) = withContext(Dispatchers.IO) { loadSettings() to readSystemStatus() }
            uiState = uiState.copy(settings = settings, systemStatus = system)
        }
    }

    private fun saveConfig(onDone: (() -> Unit)? = null, write: () -> Boolean) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { write() }
            if (!ok) {
                Toast.makeText(appContext, R.string.settings_save_failed, Toast.LENGTH_SHORT).show()
            } else {
                onDone?.invoke()
            }
            val (settings, system) = withContext(Dispatchers.IO) { loadSettings() to readSystemStatus() }
            uiState = uiState.copy(settings = settings, systemStatus = system)
        }
    }

    fun setRootAutoStart(enabled: Boolean) = setBootAutoStart(enabled)

    fun setBootAutoStart(enabled: Boolean) {
        if (!SystemEnvironment.isPrimaryUser()) {
            Toast.makeText(appContext, R.string.startup_secondary_user_blocked, Toast.LENGTH_SHORT).show()
            return
        }
        saveConfig { StartupConfigStore.setBootAutoStart(appContext, enabled) }
    }

    fun setWatchdogEnabled(enabled: Boolean) {
        if (!SystemEnvironment.isPrimaryUser()) {
            Toast.makeText(appContext, R.string.startup_secondary_user_blocked, Toast.LENGTH_SHORT).show()
            return
        }
        saveConfig(onDone = { WatchdogService.syncWithPreference(appContext) }) {
            StartupConfigStore.setWatchdogEnabled(appContext, enabled)
        }
    }

    fun setAutoUpdateService(enabled: Boolean) {
        if (!SystemEnvironment.isPrimaryUser()) {
            Toast.makeText(appContext, R.string.startup_secondary_user_blocked, Toast.LENGTH_SHORT).show()
            return
        }
        saveConfig(onDone = { if (!enabled) BootStartupCoordinator.cancelPendingServiceUpdate() }) {
            StartupConfigStore.setAutoUpdateService(appContext, enabled)
        }
    }

    fun setAdbTcpEnabled(enabled: Boolean) {
        saveConfig { StartupConfigStore.setAdbTcpEnabled(appContext, enabled) }
    }

    fun closeAdbTcpPortNow() {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { WirelessAdbController.disableTcpNow(appContext) }
            val message = when (result.status) {
                WirelessAdbController.TcpCloseStatus.ALREADY_CLOSED ->
                    appContext.getString(R.string.adb_tcp_already_closed)
                WirelessAdbController.TcpCloseStatus.CLOSED ->
                    result.detail.ifBlank { appContext.getString(R.string.adb_tcp_closed_port, result.port) }
                WirelessAdbController.TcpCloseStatus.FAILED ->
                    appContext.getString(R.string.adb_tcp_close_failed, result.port, result.detail)
            }
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
            refreshSystemState()
        }
    }

    fun setAdbTcpPortMode(mode: AdbTcpPortMode) {
        saveConfig { StartupConfigStore.setAdbTcpPortMode(appContext, mode) }
    }

    fun setAdbTcpCustomPort(port: Int) {
        if (port !in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT) {
            Toast.makeText(appContext, R.string.adb_tcp_invalid_port, Toast.LENGTH_SHORT).show()
            return
        }
        saveConfig { StartupConfigStore.setAdbTcpCustomPort(appContext, port) }
    }

    fun setStopAfterBootAdbTcp(enabled: Boolean) {
        saveConfig { StartupConfigStore.setStopAfterBootAdbTcp(appContext, enabled) }
    }

    fun setDisableWirelessAfterStart(enabled: Boolean) {
        saveConfig { StartupConfigStore.setDisableWirelessAfterStart(appContext, enabled) }
    }

    fun setPairingMode(mode: PairingMode) {
        saveConfig { StartupConfigStore.setPairingMode(appContext, mode) }
    }

    fun setTvTcpPort(port: Int, restartNow: Boolean) {
        if (port !in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT) {
            Toast.makeText(appContext, R.string.adb_tcp_invalid_port, Toast.LENGTH_SHORT).show()
            return
        }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { StartupConfigStore.setTvTcpPort(appContext, port) }
            if (!saved) {
                Toast.makeText(appContext, R.string.settings_save_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            refreshSystemState()
            if (restartNow) {
                val message = withContext(Dispatchers.IO) {
                    runCatching {
                        WirelessAdbController.switchActiveTcpPort(appContext, port)
                        WirelessAdbController.startDirectTcp(appContext, port, false)
                        appContext.getString(R.string.tv_tcp_restarted, port)
                    }.getOrElse { error ->
                        appContext.getString(R.string.tv_tcp_restart_failed, error.message ?: "error")
                    }
                }
                Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
                refreshSystemState()
                requestRefresh()
            }
        }
    }

    fun pairWithCode(endpoint: String, code: String) {
        WirelessAdbController.pair(appContext, endpoint, code)
        requestRefresh()
    }

    fun startDialogPairingDiscovery() {
        dialogDiscoveryGeneration = WirelessAdbController.beginDialogDiscovery(appContext)
        requestRefresh()
    }

    fun stopDialogPairingDiscovery() {
        if (dialogDiscoveryGeneration >= 0) {
            WirelessAdbController.stopDialogDiscovery(dialogDiscoveryGeneration)
            dialogDiscoveryGeneration = -1L
        }
    }

    private fun readSystemStatus() = SystemStatusState(
        isPrimaryUser = SystemEnvironment.isPrimaryUser(),
        isTvDevice = SystemEnvironment.isTvDevice(appContext),
        supportsTlsWireless = SystemEnvironment.supportsTlsWirelessDebugging(appContext),
        isIgnoringBatteryOptimizations = SystemEnvironment.isIgnoringBatteryOptimizations(appContext),
        notificationsEnabled = SystemEnvironment.areNotificationsEnabled(appContext),
        startupChannelEnabled = SystemEnvironment.isChannelEnabled(
            appContext, SystemEnvironment.STARTUP_CHANNEL_ID,
        ),
        watchdogChannelEnabled = SystemEnvironment.isChannelEnabled(
            appContext, SystemEnvironment.WATCHDOG_CHANNEL_ID,
        ),
        isWifiConnected = SystemEnvironment.isWifiConnected(appContext),
        hasWriteSecureSettings = SystemEnvironment.hasWriteSecureSettings(appContext),
        currentAdbTcpPort = SystemEnvironment.readAdbTcpPort(),
        isWirelessDebuggingEnabled = SystemEnvironment.isWirelessDebuggingEnabled(appContext),
    )

    private fun loadSettings(): SettingsState {
        val snap = StartupConfigStore.snapshot(appContext)
        return SettingsState(
            preferredMethod = StartMethod.stored(NaruruBridge.getSetting(appContext, KEY_METHOD, 0)),
            rootAutoStart = snap.bootAutoStart,
            bootAutoStart = snap.bootAutoStart,
            lastStartMethod = snap.lastStartMethod,
            lastBootResult = snap.lastBootResult,
            watchdogEnabled = snap.watchdogEnabled,
            autoUpdateService = snap.autoUpdateService,
            adbTcpEnabled = snap.adbTcpEnabled,
            adbTcpPortMode = snap.adbTcpPortMode,
            adbTcpCustomPort = snap.adbTcpCustomPort,
            stopAfterBootAdbTcp = snap.stopAfterBootAdbTcp,
            disableWirelessAfterStart = snap.disableWirelessAfterStart,
            pairingMode = snap.pairingMode,
            tvTcpPort = snap.tvTcpPort,
        )
    }

    private companion object {
        const val TAG = "NaruruViewModel"
        const val REFRESH_INTERVAL_MS = 400L
        const val ROOT_START_TIMEOUT_MS = 30_000L
        const val ICON_SIZE_DP = 44f
        const val ICON_CACHE_ENTRIES = 256
        const val PER_USER_RANGE = 100_000

        /** Must match the idle status literal in WirelessAdbController. */
        const val WIRELESS_IDLE_STATUS = "Wireless debugging discovery is idle"

        const val KEY_CONNECTED_BOOT = "last_connected_boot"
        const val KEY_METHOD = "preferred_method"
    }
}
