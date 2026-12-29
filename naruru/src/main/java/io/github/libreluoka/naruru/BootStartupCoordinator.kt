package io.github.libreluoka.naruru

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import rikka.shizuku.Shizuku

/**
 * Coordinates boot auto-start (repeating the last successful Root or ADB method at most once
 * per boot) and cancellable post-update server replacement.
 */
object BootStartupCoordinator {
    private const val TAG = "BootStartup"
    private val updateScheduler = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "luoka-service-update").apply { isDaemon = true }
    }
    private var pendingUpdate: ScheduledFuture<*>? = null

    @JvmStatic
    fun handleBootBroadcast(context: Context, receiver: BroadcastReceiver?, isLockedBoot: Boolean) {
        val app = context.applicationContext
        val config = StartupConfigStore.snapshot(app)
        val bootId = SystemEnvironment.currentBootId(app)
        val isUnlocked = SystemEnvironment.isUserUnlocked(app)
        val isPrimary = SystemEnvironment.isPrimaryUser()

        if (!isLockedBoot && isPrimary && config.watchdogEnabled) {
            WatchdogService.syncWithPreference(app)
        }

        val serverRunning = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val pairedGuid = if (isUnlocked) {
            app.getSharedPreferences("wireless_adb", Context.MODE_PRIVATE)
                .getString("paired_guid", "").orEmpty()
        } else {
            ""
        }
        val plan = BootStartupPolicy.decide(
            BootStartContext(
                enabled = config.bootAutoStart,
                isPrimaryUser = isPrimary,
                isUserUnlocked = isUnlocked,
                isLockedBootBroadcast = isLockedBoot,
                serverRunning = serverRunning,
                lastStartMethod = config.lastStartMethod,
                currentBootId = bootId,
                lastAttemptedBootId = config.lastAttemptedBootId,
                adbTcpEnabled = config.adbTcpEnabled,
                currentAdbTcpPort = SystemEnvironment.readAdbTcpPort(),
                tvTcpPort = config.tvTcpPort,
                isTvDevice = SystemEnvironment.isTvDevice(app),
                isWifiConnected = SystemEnvironment.isWifiConnected(app),
                isPaired = pairedGuid.isNotBlank(),
                waitForWifiAllowed = true,
            ),
        )

        when (plan) {
            is BootStartPlan.Skip -> {
                if (plan.reason == BootSkipReason.SecondaryUser) {
                    StartupConfigStore.recordBootResult(app, app.getString(R.string.boot_result_skipped_secondary))
                } else if (plan.reason == BootSkipReason.AlreadyRunning) {
                    StartupConfigStore.recordBootResult(app, "Skipped: Luoka service already running")
                }
                return
            }
            BootStartPlan.DeferUntilUnlock -> {
                Log.i(TAG, "Deferring ADB boot start until user unlock")
                return
            }
            is BootStartPlan.Fail -> {
                if (!StartupConfigStore.claimBootAttempt(app, bootId)) return
                val message = failureMessage(plan.reason)
                StartupConfigStore.recordBootResult(app, app.getString(R.string.boot_result_failed, message))
                Log.w(TAG, message)
                return
            }
            BootStartPlan.StartRoot,
            is BootStartPlan.StartAdbTcp,
            BootStartPlan.StartAdbWireless,
            BootStartPlan.StartAdbWirelessWaitingWifi,
            -> {
                if (!StartupConfigStore.claimBootAttempt(app, bootId)) {
                    Log.i(TAG, "Boot attempt already claimed for $bootId")
                    return
                }
                dispatchBootExecution(app, receiver, isLockedBoot)
            }
        }
    }

    private fun dispatchBootExecution(
        context: Context,
        receiver: BroadcastReceiver?,
        isLockedBoot: Boolean,
    ) {
        val intent = Intent(context, RootStartupService::class.java)
            .setAction(RootStartupService.ACTION_BOOT_START)
            .putExtra(RootStartupService.EXTRA_LOCKED_BOOT, isLockedBoot)
        try {
            ApiCompat.startForegroundServiceCompat(context, intent)
        } catch (error: RuntimeException) {
            if (receiver == null) {
                StartupConfigStore.recordBootResult(
                    context,
                    "Automatic startup could not begin: ${error.message}",
                )
                return
            }
            Log.w(TAG, "Foreground service blocked on boot; falling back to goAsync()", error)
            val pending = receiver.goAsync()
            val worker = Thread({
                try {
                    executeBootStart(context, allowRetries = false, isLockedBoot = isLockedBoot)
                } finally {
                    pending.finish()
                }
            }, "luoka-boot-fallback")
            try {
                worker.start()
            } catch (startError: RuntimeException) {
                pending.finish()
                StartupConfigStore.recordBootResult(
                    context,
                    "Automatic startup fallback failed: ${startError.message}",
                )
            }
        }
    }

    @JvmStatic
    fun executeBootStart(context: Context, allowRetries: Boolean, isLockedBoot: Boolean = false): Boolean {
        val app = context.applicationContext
        val config = StartupConfigStore.snapshot(app)
        if (!config.bootAutoStart || !SystemEnvironment.isPrimaryUser()) return false
        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            StartupConfigStore.recordBootResult(app, "Skipped: Luoka service already running")
            return true
        }
        val activeTcpPort = SystemEnvironment.readAdbTcpPort()
        val isTv = SystemEnvironment.isTvDevice(app)
        val pairedGuid = if (SystemEnvironment.isUserUnlocked(app)) {
            app.getSharedPreferences("wireless_adb", Context.MODE_PRIVATE)
                .getString("paired_guid", "").orEmpty()
        } else {
            ""
        }

        val plan = BootStartupPolicy.decide(
            BootStartContext(
                enabled = config.bootAutoStart,
                isPrimaryUser = SystemEnvironment.isPrimaryUser(),
                isUserUnlocked = SystemEnvironment.isUserUnlocked(app),
                isLockedBootBroadcast = isLockedBoot,
                serverRunning = false,
                lastStartMethod = config.lastStartMethod,
                currentBootId = "",
                lastAttemptedBootId = "different",
                adbTcpEnabled = config.adbTcpEnabled,
                currentAdbTcpPort = activeTcpPort,
                tvTcpPort = config.tvTcpPort,
                isTvDevice = isTv,
                isWifiConnected = SystemEnvironment.isWifiConnected(app),
                isPaired = pairedGuid.isNotBlank(),
                waitForWifiAllowed = allowRetries,
            ),
        )

        return when (plan) {
            BootStartPlan.StartRoot -> {
                val ok = RootStartup.run(app, allowRetries)
                StartupConfigStore.recordBootResult(
                    app,
                    if (ok) "Started via Root" else RootStartup.lastResult(app).ifBlank { "Root startup failed" },
                )
                ok
            }
            is BootStartPlan.StartAdbTcp -> {
                val ok = startViaAdbTcp(app, plan.port, isBootStart = true)
                ok
            }
            BootStartPlan.StartAdbWireless,
            BootStartPlan.StartAdbWirelessWaitingWifi,
            -> {
                startViaWireless(app, pairedGuid, allowRetries)
            }
            is BootStartPlan.Fail -> {
                StartupConfigStore.recordBootResult(app, "Failed: ${failureMessage(plan.reason)}")
                false
            }
            BootStartPlan.DeferUntilUnlock,
            is BootStartPlan.Skip,
            -> false
        }
    }

    private fun startViaAdbTcp(context: Context, port: Int, isBootStart: Boolean): Boolean {
        return try {
            val result = WirelessAdbController.startDirectTcp(context, port, true)
            if (result.exitCode != 0) {
                val detail = (result.stdout + result.stderr).trim()
                StartupConfigStore.recordBootResult(
                    context,
                    "ADB TCP start failed on port $port (exit=${result.exitCode}): $detail",
                )
                return false
            }
            val config = StartupConfigStore.snapshot(context)
            val shouldStop = BootStartupPolicy.shouldStopAfterBootAdbTcp(
                isBootStart = isBootStart,
                startedViaAdbTcp = true,
                adbTcpEnabled = config.adbTcpEnabled,
                stopAfterBootAdbTcp = config.stopAfterBootAdbTcp,
                activeTcpPort = port,
                watchdogEnabled = config.watchdogEnabled,
            )
            if (shouldStop) {
                val stopped = stopServerAfterBoot()
                StartupConfigStore.recordBootResult(
                    context,
                    if (stopped) {
                        "Started via ADB TCP (port $port) and stopped Luoka as configured"
                    } else {
                        "Started via ADB TCP (port $port), but automatic stop timed out"
                    },
                )
            } else {
                StartupConfigStore.recordBootResult(
                    context,
                    context.getString(R.string.boot_result_started_tcp, port),
                )
            }
            true
        } catch (error: Exception) {
            StartupConfigStore.recordBootResult(
                context,
                context.getString(R.string.boot_result_failed, error.message ?: error.javaClass.simpleName),
            )
            Log.w(TAG, "ADB TCP boot start failed", error)
            false
        }
    }

    private val BUILD_CODE_REGEX = Regex("""\bbuild=(\d+)""")
    internal var elapsedMillis: () -> Long = android.os.SystemClock::elapsedRealtime

    private fun startViaWireless(context: Context, pairedGuid: String, allowRetries: Boolean): Boolean {
        if (!SystemEnvironment.supportsTlsWirelessDebugging(context)) {
            StartupConfigStore.recordBootResult(
                context,
                context.getString(R.string.boot_result_failed, "TLS Wireless debugging requires Android 11 or later"),
            )
            return false
        }
        val wifiWaitMs = if (allowRetries) 15_000L else 4_000L
        val wifiDeadline = elapsedMillis() + wifiWaitMs
        while (!SystemEnvironment.isWifiConnected(context) && elapsedMillis() < wifiDeadline) {
            try {
                Thread.sleep(500)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                StartupConfigStore.recordBootResult(
                    context,
                    context.getString(R.string.boot_result_failed, "interrupted waiting for Wi-Fi"),
                )
                return false
            }
        }
        if (!SystemEnvironment.isWifiConnected(context)) {
            StartupConfigStore.recordBootResult(
                context,
                context.getString(R.string.boot_result_failed, failureMessage(BootFailureReason.WifiRequired)),
            )
            return false
        }
        val discoveryWaitMs = if (allowRetries) 10_000L else 4_000L
        val discoveryDeadline = elapsedMillis() + discoveryWaitMs
        val generation = WirelessAdbController.findPairedConnection(context)
        var timedOut = false
        try {
            var endpoint: String? = null
            while (elapsedMillis() < discoveryDeadline) {
                val candidate = WirelessAdbController.pairedConnection(generation, pairedGuid)
                if (candidate == null) break
                if (candidate.isNotBlank()) {
                    endpoint = candidate
                    break
                }
                Thread.sleep(250)
            }
            if (endpoint == null) {
                timedOut = true
                StartupConfigStore.recordBootResult(
                    context,
                    context.getString(R.string.boot_result_failed, "paired Wireless debugging service not found"),
                )
                return false
            }
            val parsed = WirelessAdbController.Endpoint.parse(endpoint)
            val result = WirelessAdbController.startWirelessBlocking(
                context, parsed.host, parsed.port, true,
            )
            if (result.exitCode != 0) {
                val detail = (result.stdout + result.stderr).trim()
                StartupConfigStore.recordBootResult(
                    context,
                    context.getString(R.string.boot_result_failed, "exit=${result.exitCode}: $detail"),
                )
                return false
            }
            StartupConfigStore.recordBootResult(
                context,
                context.getString(R.string.boot_result_started_wireless),
            )
            return true
        } catch (error: Exception) {
            StartupConfigStore.recordBootResult(
                context,
                context.getString(R.string.boot_result_failed, error.message ?: error.javaClass.simpleName),
            )
            Log.w(TAG, "Wireless boot start failed", error)
            return false
        } finally {
            WirelessAdbController.endConnectionSearch(generation, timedOut)
        }
    }

    private fun stopServerAfterBoot(): Boolean {
        val latch = CountDownLatch(1)
        var stopped = false
        val deadline = elapsedMillis() + 5_000L
        while (!Shizuku.pingBinder() && elapsedMillis() < deadline) {
            try {
                Thread.sleep(200)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        if (!Shizuku.pingBinder()) return false
        NaruruBridge.requestExit(false) { code ->
            stopped = code != 0
            latch.countDown()
        }
        return try {
            latch.await(5, TimeUnit.SECONDS) && stopped
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    @Synchronized
    @JvmStatic
    fun handlePackageReplaced(context: Context) {
        val app = context.applicationContext
        val config = StartupConfigStore.snapshot(app)
        if (!config.autoUpdateService || !SystemEnvironment.isPrimaryUser()) {
            cancelPendingServiceUpdate()
            return
        }
        pendingUpdate?.cancel(false)
        pendingUpdate = updateScheduler.schedule({
            runCatching { executeServiceUpdate(app) }
                .onFailure { Log.w(TAG, "Service auto-update failed", it) }
        }, 2, TimeUnit.SECONDS)
    }

    @Synchronized
    @JvmStatic
    fun cancelPendingServiceUpdate() {
        pendingUpdate?.cancel(true)
        pendingUpdate = null
    }

    private fun executeServiceUpdate(context: Context) {
        val config = StartupConfigStore.snapshot(context)
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (running) {
            NaruruBridge.init()
            NaruruBridge.awaitStatusRefresh(1500L)
        }
        val uid = if (running) NaruruBridge.getServerUid() else -1
        val diagnostics = if (running) NaruruBridge.getServerDiagnostics().orEmpty() else ""
        val runningBuild = BUILD_CODE_REGEX.find(diagnostics)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
        val currentVersion = SystemEnvironment.currentAppVersionCode(context)

        val plan = ServiceUpdatePolicy.decide(
            enabled = config.autoUpdateService,
            isPrimaryUser = SystemEnvironment.isPrimaryUser(),
            serverRunning = running,
            runningServerUid = uid,
            runningBuildCode = runningBuild,
            currentAppVersionCode = currentVersion,
        )
        when (plan) {
            ServiceUpdatePolicy.UpdatePlan.Skip,
            ServiceUpdatePolicy.UpdatePlan.StayStopped,
            ServiceUpdatePolicy.UpdatePlan.UpToDate,
            -> Log.i(TAG, "Service update skipped: $plan")
            is ServiceUpdatePolicy.UpdatePlan.Replace -> {
                if (plan.viaRoot) {
                    RootStartup.runReplace(context)
                } else {
                    val tcpPort = SystemEnvironment.readAdbTcpPort()
                    if (tcpPort in 1..MAX_ADB_TCP_PORT) {
                        WirelessAdbController.startDirectTcp(context, tcpPort, false)
                    } else {
                        Log.i(TAG, "Shell server update requires an active ADB TCP port")
                    }
                }
            }
        }
    }

    private fun failureMessage(reason: BootFailureReason): String = when (reason) {
        BootFailureReason.NeverStartedBefore -> "Luoka has not been started successfully before"
        BootFailureReason.NotPaired -> "Device is not paired for Wireless debugging"
        BootFailureReason.WifiRequired -> "Wi-Fi is required for Wireless debugging startup"
    }
}
