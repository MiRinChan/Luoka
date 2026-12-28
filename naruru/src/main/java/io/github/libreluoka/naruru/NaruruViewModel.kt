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
import android.graphics.Bitmap
import android.graphics.Canvas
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
import io.github.libreluoka.naruru.ui.StartMethod
import io.github.libreluoka.naruru.ui.NaruruUiState
import io.github.libreluoka.naruru.ui.ServerStatusState
import io.github.libreluoka.naruru.ui.SettingsState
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

    var uiState by mutableStateOf(
        NaruruUiState(
            settings = loadSettings(),
            adbStartCommand = NaruruAssets.getAdbStartCommand(appContext),
        ),
    )
        private set

    private val scriptRepository = ScriptBus.repository
    private val grants = ScriptBus.grants
    private val scriptIcons = LruCache<String, ImageBitmap>(48)
    private val scriptLock = Mutex()
    private var pendingParsedPackage: ParsedScriptPackage? = null

    init {
        changeScripts {}
        viewModelScope.launch(Dispatchers.IO) { runCatching { ScriptBus.logs.entries() } }
        viewModelScope.launch(Dispatchers.IO) {
            val live = grants.liveApps
            val cached = readApps(live)
            withContext(Dispatchers.Main) {
                if (live === grants.liveApps && !uiState.server.connected && uiState.apps.isEmpty() && cached.isNotEmpty()) {
                    uiState = uiState.copy(apps = grants.overlay(cached))
                }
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

    private val bootCount = Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
    val expectServer = bootCount >= 0 && NaruruBridge.getSetting(appContext, KEY_CONNECTED_BOOT, -1) == bootCount

    private val refreshSignal = Channel<Unit>(Channel.CONFLATED)
    private val iconCache = LruCache<String, ImageBitmap>(ICON_CACHE_ENTRIES)
    private val missingIcons: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val iconSizePx = (ICON_SIZE_DP * application.resources.displayMetrics.density)
        .toInt().coerceAtLeast(1)

    private var assetExtraction: Job? = null
    private var lastDiscoveredConnect = ""
    private var rootStartedAtMs = 0L

    /** Copies bundled start artifacts off the main thread once per ViewModel. */
    fun extractAssetsOnce(extract: () -> Unit) {
        if (assetExtraction != null) return
        assetExtraction = viewModelScope.launch(Dispatchers.IO) {
            runCatching(extract).onFailure { Log.e(TAG, "asset extraction failed", it) }
        }
    }

    /**
     * Polls the backend while the caller's lifecycle is started. Bridge reads happen on
     * [Dispatchers.IO]; state is published on the caller's (main) dispatcher.
     */
    suspend fun runRefreshLoop() {
        while (currentCoroutineContext().isActive) {
            val snapshot = withContext(Dispatchers.IO) { readBackend() }
            publish(snapshot)
            withTimeoutOrNull(if (snapshot.server.connected && !uiState.stopping && !uiState.wireless.busy &&
                uiState.apps.none { it.applyState == GrantApplyState.Pending }) 1000L else REFRESH_INTERVAL_MS) { refreshSignal.receive() }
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
        val wireless: Array<String?>,
        val notificationsEnabled: Boolean,
        val startupLog: String,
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
        val wireless: Array<String?> = NaruruBridge.getWirelessAdbSnapshot()?.let { raw ->
            Array(WIRELESS_FIELD_COUNT) { index -> raw.getOrNull(index) }
        } ?: arrayOfNulls(WIRELESS_FIELD_COUNT)
        return BackendSnapshot(
            server, apps, live, wireless, WirelessPairingService.canNotify(appContext),
            NaruruBridge.getStartupLog().orEmpty(),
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
        return try {
            val drawable = appContext.packageManager.getApplicationIcon(packageName)
            val bitmap = Bitmap.createBitmap(iconSizePx, iconSizePx, Bitmap.Config.ARGB_8888)
            val previousBounds = drawable.copyBounds()
            drawable.setBounds(0, 0, iconSizePx, iconSizePx)
            drawable.draw(Canvas(bitmap))
            drawable.setBounds(previousBounds)
            bitmap.asImageBitmap().also { iconCache.put(packageName, it) }
        } catch (ignored: PackageManager.NameNotFoundException) {
            missingIcons += packageName
            null
        } catch (error: RuntimeException) {
            Log.w(TAG, "icon load failed for $packageName", error)
            missingIcons += packageName
            null
        }
    }

    // ---- State publication (main thread) ----

    private fun publish(snapshot: BackendSnapshot) {
        val current = uiState
        val raw = snapshot.wireless
        var connect = current.wireless.connectEndpoint
        if (raw[5] == "2") connect = raw[6].orEmpty()
        val discoveredConnect = raw[2].orEmpty()
        if (discoveredConnect != lastDiscoveredConnect) {
            if (connect.isBlank() || connect == lastDiscoveredConnect) connect = discoveredConnect
            lastDiscoveredConnect = discoveredConnect
        }

        val status = raw[0].orEmpty().let { if (it == WIRELESS_IDLE_STATUS) "" else it }
        val wireless = WirelessAdbState(
            status = status,
            pairedGuid = raw[3].orEmpty(),
            busy = raw[4] == "1" || status == "Looking for paired device",
            notificationsEnabled = snapshot.notificationsEnabled,
            notificationActive = WirelessPairingService.isActive(),
            pairingEndpoint = raw[1].orEmpty(),
            connectEndpoint = connect,
        )

        val rootStarting = current.rootStarting && !snapshot.server.connected &&
            SystemClock.elapsedRealtime() - rootStartedAtMs < ROOT_START_TIMEOUT_MS
        if (snapshot.server.connected != current.server.connected) {
            NaruruBridge.setSetting(appContext, KEY_CONNECTED_BOOT, if (snapshot.server.connected) bootCount else -1)
        }

        val preferred = snapshot.server.preferredMethod(current.settings.preferredMethod)
        if (preferred != current.settings.preferredMethod) {
            NaruruBridge.setSetting(appContext, KEY_METHOD, preferred.id)
        }
        val next = current.copy(
            settings = current.settings.copy(preferredMethod = preferred),
            previousDiagnostics = when {
                snapshot.server.connected -> ""
                current.server.connected -> current.server.diagnostics
                else -> current.previousDiagnostics
            },
            server = snapshot.server,
            apps = if (snapshot.live === grants.liveApps) grants.overlay(snapshot.apps) else current.apps,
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
        if (!uiState.server.connected) NaruruBridge.setSetting(appContext, KEY_CONNECTED_BOOT, -1)
    }

    fun startRoot() {
        if (uiState.rootStarting) return
        rootStartedAtMs = SystemClock.elapsedRealtime()
        uiState = uiState.copy(rootStarting = true, rootFailed = false)
        viewModelScope.launch {
            assetExtraction?.join()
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
            assetExtraction?.join()
            NaruruBridge.startWirelessAdb(appContext, endpoint)
            requestRefresh()
        }
    }

    // ---- Grants ----

    fun setGrant(app: AuthorizedAppItem, allow: Boolean) {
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

    fun setRootAutoStart(enabled: Boolean) {
        NaruruBridge.setSetting(appContext, KEY_ROOT_AUTO_START, if (enabled) 1 else 0)
        // The root startup store may refuse the write; show what was persisted.
        val persisted = NaruruBridge.getSetting(appContext, KEY_ROOT_AUTO_START, 0) != 0
        updateSettings { it.copy(rootAutoStart = persisted) }
    }

    private fun updateSettings(transform: (SettingsState) -> SettingsState) {
        uiState = uiState.copy(settings = transform(uiState.settings))
    }

    private fun loadSettings() = SettingsState(
        preferredMethod = StartMethod.stored(NaruruBridge.getSetting(appContext, KEY_METHOD, 0)),
        rootAutoStart = NaruruBridge.getSetting(appContext, KEY_ROOT_AUTO_START, 0) != 0,
    )

    private companion object {
        const val TAG = "NaruruViewModel"
        const val REFRESH_INTERVAL_MS = 400L
        const val ROOT_START_TIMEOUT_MS = 30_000L
        const val ICON_SIZE_DP = 44f
        const val ICON_CACHE_ENTRIES = 256
        const val PER_USER_RANGE = 100_000
        const val WIRELESS_FIELD_COUNT = 7

        /** Must match the idle status literal in WirelessAdbController. */
        const val WIRELESS_IDLE_STATUS = "Wireless debugging discovery is idle"

        const val KEY_CONNECTED_BOOT = "last_connected_boot"
        const val KEY_METHOD = "preferred_method"
        const val KEY_ROOT_AUTO_START = "root_auto_start"
    }
}
