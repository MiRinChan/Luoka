package io.github.libreluoka.naruru.scripts

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.libreluoka.naruru.ApiCompat
import io.github.libreluoka.naruru.NaruruBridge
import io.github.libreluoka.naruru.OfflineGrantSyncCoordinator
import io.github.libreluoka.naruru.RishBinderReceiver
import io.github.libreluoka.naruru.RishProvider
import io.github.libreluoka.naruru.ScriptNotifications
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class ScriptUnlockReceiver(private val runtime: ScriptRuntimeManager) : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_USER_PRESENT) runtime.onDeviceUnlocked()
    }
}

const val RISH_SCRIPT_ID = "io.github.libreluoka.rish"

internal class RishState(private val seeded: CountDownLatch) {
    @Volatile private var enabled = false
    @Volatile var dirty = false
        private set

    fun await(initialized: Boolean, timeoutMs: Long): Boolean {
        if (!initialized) return enabled
        return try {
            seeded.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) && enabled
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    @Synchronized fun sync(desired: () -> Boolean, apply: (List<Class<*>>, Boolean) -> Unit) {
        dirty = true
        try {
            val target = desired()
            if (!target) enabled = false
            apply(listOf(RishProvider::class.java, RishBinderReceiver::class.java), target)
            enabled = target
            dirty = false
        } catch (error: Exception) {
            enabled = false
            throw error
        }
    }
}

object ScriptBus {
    lateinit var seeder: BuiltinScriptsSeeder
        private set
    private val seeded = CountDownLatch(1)
    fun awaitBuiltinSeeding() = seeded.await()

    private val rish = RishState(seeded)
    private lateinit var appContext: Context

    @JvmStatic fun awaitRishEnabled(timeoutMs: Long = 5000L) = rish.await(initialized, timeoutMs)
    @JvmStatic fun isRishEnabled() = awaitRishEnabled()

    fun syncRishBridgeState(context: Context) {
        try {
            rish.sync({ repository.get(RISH_SCRIPT_ID)?.enabled == true }) { components, desired ->
                val state = if (desired) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                ApiCompat.setComponentEnabledStates(
                    context.packageManager,
                    components.map { ComponentName(context, it) },
                    state,
                    PackageManager.DONT_KILL_APP,
                )
            }
        } catch (error: Exception) {
            Log.w("ScriptBus", "Cannot synchronize rish components", error)
        }
    }

    internal lateinit var grants: OfflineGrantSyncCoordinator
        private set

    @JvmStatic fun appScan(fields: Array<String>?) {
        if (initialized) grants.scan(fields)
    }

    lateinit var repository: ScriptRepository
        private set
    lateinit var logs: ScriptLogStore
        private set
    lateinit var runtime: ScriptRuntimeManager
        private set
    lateinit var host: AndroidScriptHostServices
        private set
    private var boot = -1

    @Volatile private var initialized = false

    @Synchronized
    @JvmStatic fun initialize(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        appContext = app
        val root = File(app.filesDir, "scripts")
        boot = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
        repository = ScriptRepository(root, File(app.cacheDir, "script-share"))
        seeder = BuiltinScriptsSeeder(repository, root)
        logs = ScriptLogStore(root, debounceMs = 1000L)
        host = AndroidScriptHostServices(app)
        runtime = ScriptRuntimeManager(repository, logs, ScriptKvStore(root), PocketPyBridge,
            NaruruBridge::invokeScriptRpc, { id, name, message -> ScriptNotifications.post(app, id, name, message) },
            File(root, "session.json"), host, ::awaitBuiltinSeeding)
        try {
            ContextCompat.registerReceiver(
                app,
                ScriptUnlockReceiver(runtime),
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_EXPORTED,
            )
            grants = OfflineGrantSyncCoordinator(app)
            val executor = Executors.newSingleThreadExecutor()
            executor.execute {
                try {
                    runCatching { seeder.seedFromAssets(app) }.onFailure { Log.w("ScriptBus", "Seeding failed", it) }
                    syncRishBridgeState(app)
                    ScriptHostFiles.pruneShares(File(app.cacheDir, "script-share"))
                } catch (failure: Exception) {
                    Log.w("ScriptBus", "Script initialization failed", failure)
                } finally {
                    seeded.countDown()
                }
            }
            executor.shutdown()
            initialized = true
        } catch (failure: Exception) {
            seeded.countDown()
            runtime.close()
            throw failure
        }
    }

    private val SERVER_PID_REGEX = Regex("""server pid=(\d+)""")

    @JvmStatic fun status(connected: Boolean, uid: Int, diagnostics: String) {
        if (!initialized) return
        if (rish.dirty && seeded.count == 0L) syncRishBridgeState(appContext)
        grants.status(connected)
        if (!connected) {
            runtime.onServerDisconnected()
            return
        }
        val pid = SERVER_PID_REGEX.find(diagnostics)?.groupValues?.get(1) ?: return
        runtime.onServerConnected("$boot/$uid/$pid", boot)
    }
}
