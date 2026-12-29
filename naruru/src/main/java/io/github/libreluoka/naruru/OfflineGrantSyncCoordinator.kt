package io.github.libreluoka.naruru

import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.github.libreluoka.naruru.ui.AuthorizedAppItem
import io.github.libreluoka.naruru.ui.GrantApplyState
import io.github.libreluoka.naruru.ui.GrantMode
import io.github.libreluoka.naruru.ui.GrantState
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

// Status, scan completion, disk writes and Binder updates share the serial backend executor.
internal class OfflineGrantSyncCoordinator(
    private val store: CachedAppsStore,
    private val executor: ScheduledExecutorService,
    private val refresh: () -> Unit,
    private val dispatch: (PendingOfflineGrant) -> Boolean,
    private val now: () -> Long = SystemClock::uptimeMillis,
    private val retryScan: () -> Unit = refresh,
    private val reportWriteFailure: (String, Exception) -> Unit = { pkg, failure ->
        Log.e("OfflineGrants", "Failed to persist grant for $pkg", failure)
    },
) {
    constructor(app: Context) : this(
        CachedAppsStore(app.filesDir), NaruruBridge.backendExecutor,
        { NaruruBridge.forceAppRefresh(app) },
        { edit ->
            NaruruBridge.applyExactGrant(
                edit.userId, edit.uid, edit.packageName, edit.signingDigest, edit.rawMode,
                if (edit.grant == GrantState.Allowed) NaruruBridge.WIRE_FLAG_ALLOWED
                else NaruruBridge.WIRE_FLAG_DENIED,
            )
        },
        retryScan = { NaruruBridge.queueAppRefresh(app) },
    )

    private data class Edit(val revision: Long, val grant: GrantState)
    private data class Attempt(val count: Int, val deadline: Long, val failed: Boolean)
    private val delays = longArrayOf(2000, 6000, 15000)
    private val attempts = mutableMapOf<String, Attempt>()
    private var wakeup: ScheduledFuture<*>? = null
    private var scanFailures = 0
    private var connected = false
    private var revision = 0L
    private val queued = mutableMapOf<String, Edit>()
    private var pending = emptyMap<String, GrantState>()
    private var errors = emptySet<String>()
    private val writeFailures = mutableSetOf<String>()

    @Volatile var liveApps: List<AuthorizedAppItem>? = null
        private set

    fun cachedApps(userId: Int, installed: (String) -> Boolean) = store.visibleApps(userId, installed)

    @Synchronized fun needsQueue(key: String) =
        liveApps == null || key in queued || key in pending || key in writeFailures

    @Synchronized fun overlay(rows: List<AuthorizedAppItem>) = rows.map { app ->
        if (app.key in writeFailures && app.key !in queued) {
            return@map app.copy(grant = pending[app.key] ?: app.grant, applyState = GrantApplyState.Error)
        }
        val target = queued[app.key]?.grant ?: pending[app.key] ?: return@map app
        when {
            liveApps == null -> app.copy(grant = target, applyState = GrantApplyState.Idle)
            app.key in errors && app.key !in queued -> app.copy(applyState = GrantApplyState.Error)
            else -> app.copy(grant = target, applyState = GrantApplyState.Pending)
        }
    }

    @Synchronized fun edit(app: AuthorizedAppItem, grant: GrantState) {
        val edit = Edit(++revision, grant)
        queued[app.key] = edit
        executor.execute {
            try {
                store.recordOfflineEdit(app, grant)
                attempts.remove(app.key)
                synchronized(this) {
                    pending = pending + (app.key to grant)
                    errors = errors - app.key
                    writeFailures.remove(app.key)
                }
            } catch (failure: Exception) {
                synchronized(this) { writeFailures.add(app.key) }
                reportWriteFailure(app.packageName, failure)
                return@execute
            } finally {
                synchronized(this) {
                    if (queued[app.key]?.revision == edit.revision) queued.remove(app.key)
                }
            }
            if (connected) {
                scanFailures = 0
                refresh()
            }
        }
    }

    fun status(online: Boolean) {
        if (online == connected) return
        connected = online
        liveApps = null
        attempts.clear()
        wakeup?.cancel(false)
        scanFailures = 0
        if (online) refresh()
    }

    private fun schedule(delay: Long, action: () -> Unit = refresh) {
        wakeup = executor.schedule({ if (connected) action() }, delay, TimeUnit.MILLISECONDS)
    }

    fun scan(fields: Array<String>?) {
        if (!connected) return
        wakeup?.cancel(false)
        try {
            if (fields != null && fields.size % AuthorizedAppSnapshotFields.FIELD_COUNT == 0) {
                accept(parseApps(fields))
                scanFailures = 0
                return
            }
        } catch (failure: Exception) {
            Log.e("OfflineGrants", "Failed to synchronize app cache", failure)
        }
        if (scanFailures < delays.size) schedule(delays[scanFailures++], if (fields == null) retryScan else refresh)
    }

    private fun accept(actual: List<AuthorizedAppItem>) {
        if (actual != liveApps) store.save(actual)
        val liveKeys = actual.mapTo(HashSet()) { it.key }
        val retained = store.reconcileWithServer(actual)
        val retainedKeys = retained.mapTo(HashSet()) { it.key }
        val remaining = retained.filter { it.key in liveKeys }
        val failures = mutableSetOf<String>()
        val targets = remaining.associate { it.key to it.grant }
        attempts.keys.retainAll(retainedKeys)
        for (edit in remaining) {
            val prior = attempts[edit.key]
            if (prior != null && (prior.count > delays.size || now() < prior.deadline)) {
                if (prior.failed || prior.count > delays.size) failures += edit.key
                continue
            }
            if (synchronized(this) { edit.key in queued }) continue
            val count = (prior?.count ?: 0) + 1
            val success = dispatch(edit)
            if (!success) failures += edit.key
            val deadline = delays.getOrNull(count - 1)?.let { now() + it } ?: Long.MAX_VALUE
            attempts[edit.key] = Attempt(count, deadline, !success)
        }
        synchronized(this) {
            pending = targets
            errors = failures
            if (liveApps != actual) liveApps = actual
        }
        targets.keys.mapNotNull { attempts[it]?.deadline }.minOfOrNull { it }?.let {
            if (it != Long.MAX_VALUE) schedule((it - now()).coerceAtLeast(0))
        }
    }

    private fun parseApps(fields: Array<String>): List<AuthorizedAppItem> {
        val stride = AuthorizedAppSnapshotFields.FIELD_COUNT
        val items = ArrayList<AuthorizedAppItem>(fields.size / stride)
        var offset = 0
        while (offset + stride <= fields.size) {
            val packageName = fields[offset]
            val label = fields[offset + 1]
            val uid = fields[offset + 2].toInt()
            val state = fields[offset + 3].toInt()
            val userId = fields[offset + 4].toInt()
            val rawMode = fields[offset + 5].toInt()
            val digest = fields[offset + 6]
            offset += stride
            require(packageName.isNotEmpty() && digest.isNotEmpty())

            val actual = when (state) {
                NaruruBridge.SNAPSHOT_ALLOWED -> GrantState.Allowed
                NaruruBridge.SNAPSHOT_DENIED -> GrantState.Denied
                else -> GrantState.Undecided
            }
            items += AuthorizedAppItem(
                key = "$userId:$uid:$packageName:$digest:$rawMode",
                packageName = packageName,
                label = label.ifBlank { packageName },
                uid = uid,
                userId = userId,
                mode = when (rawMode) {
                    0 -> GrantMode.Shell
                    1 -> GrantMode.Root
                    2 -> GrantMode.Module
                    else -> GrantMode.Unknown
                },
                rawMode = rawMode,
                signingDigest = digest,
                grant = actual,
            )
        }
        items.sortWith(
            compareBy<AuthorizedAppItem, String>(String.CASE_INSENSITIVE_ORDER) { it.label }
                .thenBy { it.packageName }
                .thenBy { it.userId },
        )
        return items
    }
}
