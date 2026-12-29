package io.github.libreluoka.naruru

import io.github.libreluoka.naruru.scripts.readJsonOrNull
import io.github.libreluoka.naruru.scripts.saveJson
import io.github.libreluoka.naruru.ui.AuthorizedAppItem
import io.github.libreluoka.naruru.ui.GrantApplyState
import io.github.libreluoka.naruru.ui.GrantMode
import io.github.libreluoka.naruru.ui.GrantState
import java.io.File

internal data class PendingOfflineGrant(
    val key: String,
    val userId: Int,
    val uid: Int,
    val packageName: String,
    val signingDigest: String,
    val rawMode: Int,
    val grant: GrantState,
)

/**
 * Local snapshot of decided apps (Allowed/Denied) plus queued offline grant edits
 * so users can inspect, toggle, and uninstall apps while the service is stopped and
 * automatically sync queued decisions once the server reconnects.
 */
internal class CachedAppsStore(rootDir: File) {
    private val cacheFile = File(rootDir, "cached_apps.json")
    private val pendingFile = File(rootDir, "pending_offline_grants.json")
    private var cachedRows: List<AuthorizedAppItem>? = null
    private var cachedPending: List<PendingOfflineGrant>? = null

    @Synchronized
    fun load(): List<AuthorizedAppItem> {
        cachedRows?.let { return it }
        val pendingByKey = loadPending().associateBy { it.key }
        val rows = cacheFile.readJsonOrNull { raw ->
            (raw as List<*>).mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val packageName = (map["packageName"] as? String).orEmpty()
                if (packageName.isBlank()) return@mapNotNull null
                val storedGrant = parseGrant(map["grant"] as? String) ?: return@mapNotNull null
                val uid = (map["uid"] as? Number)?.toInt() ?: -1
                val userId = (map["userId"] as? Number)?.toInt() ?: -1
                val rawMode = (map["rawMode"] as? Number)?.toInt() ?: -1
                val digest = (map["signingDigest"] as? String).orEmpty()
                val label = (map["label"] as? String).orEmpty().ifBlank { packageName }
                val key = (map["key"] as? String)?.takeIf { it.isNotBlank() }
                    ?: "$userId:$uid:$packageName:$digest:$rawMode"
                val effectiveGrant = pendingByKey[key]?.grant ?: storedGrant
                AuthorizedAppItem(
                    key = key,
                    packageName = packageName,
                    label = label,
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
                    grant = effectiveGrant,
                )
            }
        }.orEmpty()
        val sorted = sortApps(rows)
        cachedRows = sorted
        return sorted
    }

    @Synchronized
    fun save(apps: List<AuthorizedAppItem>) {
        require(apps.all { it.applyState == GrantApplyState.Idle })
        val decided = sortApps(apps.filter { it.grant == GrantState.Allowed || it.grant == GrantState.Denied })
        cacheFile.saveJson(decided.map { app ->
            mapOf(
                "key" to app.key,
                "packageName" to app.packageName,
                "label" to app.label,
                "uid" to app.uid,
                "userId" to app.userId,
                "rawMode" to app.rawMode,
                "signingDigest" to app.signingDigest,
                "grant" to app.grant.name,
            )
        })
        cachedRows = null
    }

    @Synchronized
    fun loadPending(): List<PendingOfflineGrant> {
        cachedPending?.let { return it }
        val loaded = pendingFile.readJsonOrNull { raw ->
            (raw as List<*>).mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val key = (map["key"] as? String).orEmpty()
                val packageName = (map["packageName"] as? String).orEmpty()
                val grant = parseGrant(map["grant"] as? String) ?: return@mapNotNull null
                if (key.isBlank() || packageName.isBlank()) return@mapNotNull null
                PendingOfflineGrant(
                    key = key,
                    userId = (map["userId"] as? Number)?.toInt() ?: -1,
                    uid = (map["uid"] as? Number)?.toInt() ?: -1,
                    packageName = packageName,
                    signingDigest = (map["signingDigest"] as? String).orEmpty(),
                    rawMode = (map["rawMode"] as? Number)?.toInt() ?: -1,
                    grant = grant,
                )
            }
        }.orEmpty()
        cachedPending = loaded
        return loaded
    }

    @Synchronized
    fun recordOfflineEdit(app: AuthorizedAppItem, target: GrantState): List<AuthorizedAppItem> {
        require(target == GrantState.Allowed || target == GrantState.Denied)
        val pending = loadPending().filterNot { it.key == app.key } + PendingOfflineGrant(
            key = app.key,
            userId = app.userId,
            uid = app.uid,
            packageName = app.packageName,
            signingDigest = app.signingDigest,
            rawMode = app.rawMode,
            grant = target,
        )
        savePending(pending)
        return load()
    }

    fun visibleApps(currentUserId: Int, isInstalled: (String) -> Boolean): List<AuthorizedAppItem> =
        load().filter { it.userId != currentUserId || isInstalled(it.packageName) }

    @Synchronized
    fun reconcileWithServer(liveApps: List<AuthorizedAppItem>): List<PendingOfflineGrant> {
        require(liveApps.all { it.applyState == GrantApplyState.Idle })
        val pending = loadPending()
        if (pending.isEmpty()) return emptyList()
        val liveByKey = liveApps.associateBy { it.key }
        val remaining = pending.filter { edit ->
            val live = liveByKey[edit.key]
            live == null || live.grant != edit.grant ||
                live.uid != edit.uid || live.userId != edit.userId || live.rawMode != edit.rawMode ||
                live.packageName != edit.packageName || live.signingDigest != edit.signingDigest
        }
        if (remaining.size != pending.size) savePending(remaining)
        return remaining
    }

    private fun savePending(items: List<PendingOfflineGrant>) {
        if (items.isEmpty()) {
            check(pendingFile.delete() || !pendingFile.exists())
        } else {
            writePending(items)
        }
        cachedPending = items
        cachedRows = null
    }

    private fun writePending(items: List<PendingOfflineGrant>) {
        pendingFile.saveJson(items.map { item ->
            mapOf(
                "key" to item.key,
                "userId" to item.userId,
                "uid" to item.uid,
                "packageName" to item.packageName,
                "signingDigest" to item.signingDigest,
                "rawMode" to item.rawMode,
                "grant" to item.grant.name,
            )
        })
    }

    private fun parseGrant(value: String?): GrantState? = when (value) {
        GrantState.Allowed.name -> GrantState.Allowed
        GrantState.Denied.name -> GrantState.Denied
        else -> null
    }

    private fun sortApps(apps: List<AuthorizedAppItem>) = apps.sortedWith(
        compareBy<AuthorizedAppItem, String>(String.CASE_INSENSITIVE_ORDER) { it.label }
            .thenBy { it.packageName }
            .thenBy { it.userId },
    )
}
