package io.github.libreluoka.naruru

import android.Manifest
import android.app.NotificationManager
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.UserManager
import android.provider.Settings
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/** Public-SDK runtime probes for startup requirements, reminders, and ADB transport state. */
object SystemEnvironment {
    const val STARTUP_CHANNEL_ID = "root-startup"
    const val WATCHDOG_CHANNEL_ID = "watchdog"
    private const val PER_USER_RANGE = 100_000
    private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"

    @JvmStatic
    fun isPrimaryUser(): Boolean = Process.myUid() / PER_USER_RANGE == 0

    @JvmStatic
    fun isUserUnlocked(context: Context): Boolean = try {
        context.getSystemService(UserManager::class.java)?.isUserUnlocked != false
    } catch (_: RuntimeException) {
        true
    }

    @JvmStatic
    fun isTvDevice(context: Context): Boolean {
        val pm = context.packageManager
        if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return true
        val uiMode = context.getSystemService(UiModeManager::class.java)
        return uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    }

    @JvmStatic
    fun supportsTlsWirelessDebugging(context: Context): Boolean =
        ApiCompat.supportsTlsWirelessDebugging(Build.VERSION.SDK_INT, isTvDevice(context))

    @JvmStatic
    fun isIgnoringBatteryOptimizations(context: Context): Boolean = try {
        val pm = context.getSystemService(PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    } catch (_: RuntimeException) {
        false
    }

    @JvmStatic
    fun areNotificationsEnabled(context: Context): Boolean = try {
        context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() ?: false
    } catch (_: RuntimeException) {
        false
    }

    @JvmStatic
    fun isChannelEnabled(context: Context, channelId: String): Boolean = try {
        val manager = context.getSystemService(NotificationManager::class.java)
        ApiCompat.isNotificationChannelEnabled(manager, channelId)
    } catch (_: RuntimeException) {
        false
    }

    @JvmStatic
    fun isWifiConnected(context: Context): Boolean = try {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    } catch (_: RuntimeException) {
        false
    }

    @JvmStatic
    fun hasWriteSecureSettings(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    @JvmStatic
    fun isWirelessDebuggingEnabled(context: Context): Boolean = try {
        Settings.Global.getInt(context.contentResolver, ADB_WIFI_ENABLED, 0) == 1
    } catch (_: RuntimeException) {
        false
    }

    @JvmStatic
    fun disableWirelessDebuggingDirect(context: Context): Boolean = try {
        Settings.Global.putInt(context.contentResolver, ADB_WIFI_ENABLED, 0)
    } catch (_: SecurityException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    @JvmStatic
    fun readAdbTcpPort(): Int {
        val live = readSystemProperty("service.adb.tcp.port")
        if (live in 1..MAX_ADB_TCP_PORT) return live
        val persisted = readSystemProperty("persist.adb.tcp.port")
        return if (persisted in 1..MAX_ADB_TCP_PORT) persisted else -1
    }

    private val nativePropsLoaded: Boolean by lazy {
        try {
            System.loadLibrary("naruru")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    @JvmStatic
    private external fun nativeGetProp(name: String): String

    private fun readSystemProperty(name: String): Int {
        if (nativePropsLoaded) {
            return try {
                nativeGetProp(name).trim().toIntOrNull() ?: -1
            } catch (_: UnsatisfiedLinkError) {
                readSystemPropertyFallback(name)
            }
        }
        return readSystemPropertyFallback(name)
    }

    private fun readSystemPropertyFallback(name: String): Int = try {
        val process = ProcessBuilder("/system/bin/getprop", name)
            .redirectErrorStream(true)
            .start()
        val deadline = System.nanoTime() + 2_000_000_000L
        var exited = false
        while (System.nanoTime() < deadline) {
            try {
                process.exitValue()
                exited = true
                break
            } catch (_: IllegalThreadStateException) {
                Thread.sleep(20L)
            }
        }
        if (!exited) {
            process.destroy()
            try { process.inputStream.close() } catch (_: Exception) {}
            try { process.outputStream.close() } catch (_: Exception) {}
            try { process.errorStream.close() } catch (_: Exception) {}
            -1
        } else {
            val line = BufferedReader(InputStreamReader(process.inputStream)).use { it.readLine() }
            try { process.outputStream.close() } catch (_: Exception) {}
            try { process.errorStream.close() } catch (_: Exception) {}
            line?.trim()?.toIntOrNull() ?: -1
        }
    } catch (_: Exception) {
        -1
    }

    @JvmStatic
    fun currentBootId(context: Context): String {
        val count = try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: RuntimeException) {
            -1
        }
        if (count >= 0) return "boot:$count"
        return try {
            File("/proc/sys/kernel/random/boot_id").readText().trim()
        } catch (_: Exception) {
            ""
        }
    }

    @JvmStatic
    fun currentAppVersionCode(context: Context): Long = try {
        ApiCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))
    } catch (_: Exception) {
        -1L
    }
}
