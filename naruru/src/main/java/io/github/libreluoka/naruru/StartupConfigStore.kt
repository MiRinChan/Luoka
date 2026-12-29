package io.github.libreluoka.naruru

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class StartupConfigSnapshot(
    val bootAutoStart: Boolean = false,
    val lastStartMethod: LastStartMethod = LastStartMethod.None,
    val lastAttemptedBootId: String = "",
    val lastBootResult: String = "",
    val watchdogEnabled: Boolean = false,
    val autoUpdateService: Boolean = false,
    val adbTcpEnabled: Boolean = false,
    val adbTcpPortMode: AdbTcpPortMode = AdbTcpPortMode.Default,
    val adbTcpCustomPort: Int = DEFAULT_ADB_TCP_PORT,
    val adbTcpLastPort: Int = -1,
    val stopAfterBootAdbTcp: Boolean = false,
    val disableWirelessAfterStart: Boolean = false,
    val pairingMode: PairingMode = PairingMode.Notification,
    val tvTcpPort: Int = DEFAULT_ADB_TCP_PORT,
)

/**
 * Atomic, Direct-Boot-safe configuration store backed by device-protected SharedPreferences.
 * Every write uses synchronous commit() under lock so process kills and concurrent taps
 * cannot drop or interleave state.
 */
object StartupConfigStore {
    private const val PREFS_NAME = "startup_config"
    private const val LEGACY_PREFS = "root-startup"
    private const val LEGACY_ROOT_AUTO_START = "root_auto_start"

    private const val KEY_BOOT_AUTO_START = "boot_auto_start"
    private const val KEY_LAST_START_METHOD = "last_start_method"
    private const val KEY_LAST_BOOT_ID = "last_boot_id"
    private const val KEY_LAST_BOOT_RESULT = "last_boot_result"
    private const val KEY_WATCHDOG_ENABLED = "watchdog_enabled"
    private const val KEY_AUTO_UPDATE_SERVICE = "auto_update_service"
    private const val KEY_ADB_TCP_ENABLED = "adb_tcp_enabled"
    private const val KEY_ADB_TCP_PORT_MODE = "adb_tcp_port_mode"
    private const val KEY_ADB_TCP_CUSTOM_PORT = "adb_tcp_custom_port"
    private const val KEY_ADB_TCP_LAST_PORT = "adb_tcp_last_port"
    private const val KEY_STOP_AFTER_BOOT_TCP = "stop_after_boot_adb_tcp"
    private const val KEY_DISABLE_WIRELESS_AFTER_START = "disable_wireless_after_start"
    private const val KEY_PAIRING_MODE = "pairing_mode"
    private const val KEY_TV_TCP_PORT = "tv_tcp_port"

    private const val RESULT_LIMIT = 2048

    private fun prefs(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun legacyPrefs(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)

    @Synchronized
    private fun migrateLegacyIfNeeded(context: Context): SharedPreferences {
        val current = prefs(context)
        if (!current.contains(KEY_BOOT_AUTO_START)) {
            val legacyEnabled = legacyPrefs(context).getBoolean(LEGACY_ROOT_AUTO_START, false)
            if (legacyEnabled) {
                current.edit()
                    .putBoolean(KEY_BOOT_AUTO_START, true)
                    .putString(KEY_LAST_START_METHOD, LastStartMethod.Root.wire)
                    .commit()
            }
        }
        return current
    }

    @Synchronized
    @JvmStatic
    fun snapshot(context: Context): StartupConfigSnapshot {
        val p = migrateLegacyIfNeeded(context)
        val legacyRoot = legacyPrefs(context).getBoolean(LEGACY_ROOT_AUTO_START, false)
        val bootEnabled = if (p.contains(KEY_BOOT_AUTO_START)) {
            p.getBoolean(KEY_BOOT_AUTO_START, false)
        } else {
            legacyRoot
        }
        val method = LastStartMethod.fromWire(p.getString(KEY_LAST_START_METHOD, "")).let {
            if (it == LastStartMethod.None && legacyRoot) LastStartMethod.Root else it
        }
        val rawResult = p.getString(KEY_LAST_BOOT_RESULT, "").orEmpty()
        val legacyResult = legacyPrefs(context).getString("last_result", "").orEmpty()
        return StartupConfigSnapshot(
            bootAutoStart = bootEnabled,
            lastStartMethod = method,
            lastAttemptedBootId = p.getString(KEY_LAST_BOOT_ID, "").orEmpty(),
            lastBootResult = rawResult.ifBlank { legacyResult },
            watchdogEnabled = p.getBoolean(KEY_WATCHDOG_ENABLED, false),
            autoUpdateService = p.getBoolean(KEY_AUTO_UPDATE_SERVICE, false),
            adbTcpEnabled = p.getBoolean(KEY_ADB_TCP_ENABLED, false),
            adbTcpPortMode = AdbTcpPortMode.fromWire(p.getString(KEY_ADB_TCP_PORT_MODE, "")),
            adbTcpCustomPort = p.getInt(KEY_ADB_TCP_CUSTOM_PORT, DEFAULT_ADB_TCP_PORT)
                .takeIf { it in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT } ?: DEFAULT_ADB_TCP_PORT,
            adbTcpLastPort = p.getInt(KEY_ADB_TCP_LAST_PORT, -1),
            stopAfterBootAdbTcp = p.getBoolean(KEY_STOP_AFTER_BOOT_TCP, false),
            disableWirelessAfterStart = p.getBoolean(KEY_DISABLE_WIRELESS_AFTER_START, false),
            pairingMode = PairingMode.fromWire(p.getString(KEY_PAIRING_MODE, "")),
            tvTcpPort = p.getInt(KEY_TV_TCP_PORT, DEFAULT_ADB_TCP_PORT)
                .takeIf { it in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT } ?: DEFAULT_ADB_TCP_PORT,
        )
    }

    @Synchronized
    @JvmStatic
    fun setBootAutoStart(context: Context, enabled: Boolean): Boolean {
        val current = migrateLegacyIfNeeded(context)
        val ok = current.edit().putBoolean(KEY_BOOT_AUTO_START, enabled).commit()
        legacyPrefs(context).edit().putBoolean(LEGACY_ROOT_AUTO_START, enabled).commit()
        return ok
    }

    @Synchronized
    @JvmStatic
    fun recordLastStartMethod(context: Context, method: LastStartMethod): Boolean {
        if (method == LastStartMethod.None) return false
        return migrateLegacyIfNeeded(context).edit()
            .putString(KEY_LAST_START_METHOD, method.wire)
            .commit()
    }

    @Synchronized
    @JvmStatic
    fun claimBootAttempt(context: Context, bootId: String): Boolean {
        if (bootId.isBlank()) return true
        val p = migrateLegacyIfNeeded(context)
        if (p.getString(KEY_LAST_BOOT_ID, "") == bootId) return false
        return p.edit().putString(KEY_LAST_BOOT_ID, bootId).commit()
    }

    @Synchronized
    @JvmStatic
    fun recordBootResult(context: Context, text: String): Boolean {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val formatted = "[$stamp] $text"
        val bounded = if (formatted.length > RESULT_LIMIT) {
            formatted.substring(0, RESULT_LIMIT)
        } else {
            formatted
        }
        return migrateLegacyIfNeeded(context).edit()
            .putString(KEY_LAST_BOOT_RESULT, bounded)
            .commit()
    }

    @Synchronized
    @JvmStatic
    fun setWatchdogEnabled(context: Context, enabled: Boolean): Boolean =
        migrateLegacyIfNeeded(context).edit().putBoolean(KEY_WATCHDOG_ENABLED, enabled).commit()

    @Synchronized
    @JvmStatic
    fun setAutoUpdateService(context: Context, enabled: Boolean): Boolean =
        migrateLegacyIfNeeded(context).edit().putBoolean(KEY_AUTO_UPDATE_SERVICE, enabled).commit()

    @Synchronized
    @JvmStatic
    fun setAdbTcpEnabled(context: Context, enabled: Boolean): Boolean =
        migrateLegacyIfNeeded(context).edit().putBoolean(KEY_ADB_TCP_ENABLED, enabled).commit()

    @Synchronized
    @JvmStatic
    fun setAdbTcpPortMode(context: Context, mode: AdbTcpPortMode): Boolean =
        migrateLegacyIfNeeded(context).edit().putString(KEY_ADB_TCP_PORT_MODE, mode.wire).commit()

    @Synchronized
    @JvmStatic
    fun setAdbTcpCustomPort(context: Context, port: Int): Boolean {
        if (port !in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT) return false
        return migrateLegacyIfNeeded(context).edit().putInt(KEY_ADB_TCP_CUSTOM_PORT, port).commit()
    }

    @Synchronized
    @JvmStatic
    fun setAdbTcpLastPort(context: Context, port: Int): Boolean =
        migrateLegacyIfNeeded(context).edit().putInt(KEY_ADB_TCP_LAST_PORT, port).commit()

    @Synchronized
    @JvmStatic
    fun setStopAfterBootAdbTcp(context: Context, enabled: Boolean): Boolean =
        migrateLegacyIfNeeded(context).edit().putBoolean(KEY_STOP_AFTER_BOOT_TCP, enabled).commit()

    @Synchronized
    @JvmStatic
    fun setDisableWirelessAfterStart(context: Context, enabled: Boolean): Boolean =
        migrateLegacyIfNeeded(context).edit()
            .putBoolean(KEY_DISABLE_WIRELESS_AFTER_START, enabled)
            .commit()

    @Synchronized
    @JvmStatic
    fun setPairingMode(context: Context, mode: PairingMode): Boolean =
        migrateLegacyIfNeeded(context).edit().putString(KEY_PAIRING_MODE, mode.wire).commit()

    @Synchronized
    @JvmStatic
    fun setTvTcpPort(context: Context, port: Int): Boolean {
        if (port !in MIN_ADB_TCP_PORT..MAX_ADB_TCP_PORT) return false
        return migrateLegacyIfNeeded(context).edit().putInt(KEY_TV_TCP_PORT, port).commit()
    }
}
