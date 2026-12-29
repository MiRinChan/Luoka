package io.github.libreluoka.naruru

import io.github.libreluoka.naruru.ui.AuthorizedAppItem
import io.github.libreluoka.naruru.ui.GrantMode
import io.github.libreluoka.naruru.ui.GrantState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CachedAppsStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleApp(
        pkg: String,
        label: String,
        grant: GrantState,
        userId: Int = 0,
        uid: Int = 10231,
    ) = AuthorizedAppItem(
        key = "$userId:$uid:$pkg:aa:0",
        packageName = pkg,
        label = label,
        uid = uid,
        userId = userId,
        mode = GrantMode.Shell,
        rawMode = 0,
        signingDigest = "aa",
        grant = grant,
    )

    @Test
    fun persistsOnlyAllowedAndDeniedAppsSortedByLabel() {
        val store = CachedAppsStore(tempFolder.root)
        val allowed = sampleApp("io.example.zeta", "Zeta Terminal", GrantState.Allowed, uid = 10231)
        val denied = sampleApp("io.example.alpha", "Alpha Cleaner", GrantState.Denied, uid = 10232)
        val undecided = sampleApp("io.example.mid", "Mid Tool", GrantState.Undecided, uid = 10233)

        store.save(listOf(allowed, undecided, denied))
        assertEquals(listOf(denied, allowed), store.load())
    }

    @Test
    fun offlineEditsPersistAcrossReloadAndReconcileOnServerReconnect() {
        val store = CachedAppsStore(tempFolder.root)
        val app = sampleApp("io.example.zeta", "Zeta Terminal", GrantState.Allowed)
        store.save(listOf(app))

        val afterEdit = store.recordOfflineEdit(app, GrantState.Denied)
        assertEquals(GrantState.Denied, afterEdit.single().grant)

        val reloaded = CachedAppsStore(tempFolder.root)
        assertEquals(GrantState.Denied, reloaded.load().single().grant)
        assertEquals(1, reloaded.loadPending().size)

        // Server still reports Allowed -> pending edit stays queued for dispatch.
        val toDispatch = reloaded.reconcileWithServer(listOf(app))
        assertEquals(1, toDispatch.size)
        assertEquals(GrantState.Denied, toDispatch.single().grant)

        // Once server reports Denied -> pending queue clears.
        assertEquals(emptyList<PendingOfflineGrant>(), reloaded.reconcileWithServer(listOf(app.copy(grant = GrantState.Denied))))
        assertEquals(emptyList<PendingOfflineGrant>(), reloaded.loadPending())
    }

    @Test
    fun hidesMissingLocalPackagesWithoutDiscardingPendingDecisions() {
        val store = CachedAppsStore(tempFolder.root)
        val localApp = sampleApp("io.example.removed", "Removed App", GrantState.Allowed, userId = 0, uid = 10231)
        val otherUserApp = sampleApp("io.example.work", "Work App", GrantState.Denied, userId = 10, uid = 1010231)
        store.save(listOf(localApp, otherUserApp))
        store.recordOfflineEdit(localApp, GrantState.Denied)

        val kept = store.visibleApps(currentUserId = 0) { it != "io.example.removed" }
        assertEquals(listOf(otherUserApp), kept)
        assertEquals(localApp.key, store.loadPending().single().key)
        assertEquals(2, store.load().size)
    }

    @Test
    fun returnsEmptyListWhenFileIsMissingOrCorrupt() {
        val store = CachedAppsStore(tempFolder.root)
        assertEquals(emptyList<AuthorizedAppItem>(), store.load())
        File(tempFolder.root, "cached_apps.json").writeText("{corrupt")
        assertEquals(emptyList<AuthorizedAppItem>(), store.load())
    }

    @Test fun otherModeAndOmittedIdentityDoNotConfirmDenial() {
        val store = CachedAppsStore(tempFolder.root)
        val app = sampleApp("app", "App", GrantState.Allowed)
        store.save(listOf(app))
        store.recordOfflineEdit(app, GrantState.Denied)
        val root = app.copy(key = "0:10231:app:aa:1", rawMode = 1, mode = GrantMode.Root, grant = GrantState.Denied)
        for (snapshot in listOf(listOf(root), emptyList(), listOf(app))) {
            assertEquals(app.key, store.reconcileWithServer(snapshot).single().key)
            assertEquals(GrantState.Denied, CachedAppsStore(tempFolder.root).loadPending().single().grant)
        }
    }

    @Test
    fun failedWriteDoesNotPublishAnOfflineDecision() {
        val store = CachedAppsStore(tempFolder.root)
        val app = sampleApp("app", "App", GrantState.Allowed)
        store.save(listOf(app))
        assertEquals(emptyList<PendingOfflineGrant>(), store.loadPending())
        val obstacle = tempFolder.newFolder("pending_offline_grants.json")
        org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            store.recordOfflineEdit(app, GrantState.Denied)
        }
        assertEquals(emptyList<PendingOfflineGrant>(), store.loadPending())
        assertEquals(listOf(app), store.load())
        check(obstacle.delete())
        store.recordOfflineEdit(app, GrantState.Denied)
        assertEquals(GrantState.Denied, CachedAppsStore(tempFolder.root).load().single().grant)
    }

    @Test
    fun failedDeletionKeepsPendingDecisionForRetry() {
        val store = CachedAppsStore(tempFolder.root)
        val app = sampleApp("app", "App", GrantState.Allowed)
        store.save(listOf(app))
        store.recordOfflineEdit(app, GrantState.Denied)
        val file = File(tempFolder.root, "pending_offline_grants.json")
        check(file.delete() && file.mkdir())
        val obstacle = File(file, "busy").apply { writeText("busy") }
        val confirmed = listOf(app.copy(grant = GrantState.Denied))
        org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            store.reconcileWithServer(confirmed)
        }
        assertEquals(GrantState.Denied, store.loadPending().single().grant)
        check(obstacle.delete())
        assertEquals(emptyList<PendingOfflineGrant>(), store.reconcileWithServer(confirmed))
        check(!file.exists())
    }

    @Test
    fun clearingPendingEditsWhenPendingFileIsAlreadyGoneDoesNotThrow() {
        val store = CachedAppsStore(tempFolder.root)
        val app = sampleApp("io.example.zeta", "Zeta Terminal", GrantState.Allowed)
        store.save(listOf(app))
        store.recordOfflineEdit(app, GrantState.Denied)
        val pendingFile = File(tempFolder.root, "pending_offline_grants.json")
        pendingFile.delete()
        assertEquals(emptyList<PendingOfflineGrant>(), store.reconcileWithServer(listOf(app.copy(grant = GrantState.Denied))))
        assertEquals(emptyList<PendingOfflineGrant>(), store.loadPending())
    }
}
