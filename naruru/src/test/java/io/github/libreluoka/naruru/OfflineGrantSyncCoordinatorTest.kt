package io.github.libreluoka.naruru

import io.github.libreluoka.naruru.ui.AuthorizedAppItem
import io.github.libreluoka.naruru.ui.GrantApplyState
import io.github.libreluoka.naruru.ui.GrantMode
import io.github.libreluoka.naruru.ui.GrantState
import java.io.File
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineGrantSyncCoordinatorTest {
    @get:Rule val folder = TemporaryFolder()
    private val store by lazy { CachedAppsStore(folder.root) }
    private val app = AuthorizedAppItem(
        "0:10231:app:aa:0", "app", "App", 10231, 0, GrantMode.Shell, 0, "aa", GrantState.Allowed,
    )
    private val allowed = arrayOf("app", "App", "10231", "0", "0", "0", "aa")
    private val denied = allowed.copyOf().apply { this[3] = "1" }
    private val writes = ArrayDeque<Runnable>()
    private lateinit var timer: Runnable
    private var delayMs = 0L
    private val executor = object : ScheduledThreadPoolExecutor(1) {
        override fun execute(command: Runnable) { writes.addLast(command) }
        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            timer = command
            delayMs = unit.toMillis(delay)
            return super.schedule(command, 1, TimeUnit.DAYS)
        }
    }
    private var clock = 0L
    private var refreshes = 0
    private var success = true
    private val calls = mutableListOf<Long>()
    private val sync by lazy {
        store.save(listOf(app))
        OfflineGrantSyncCoordinator(
            store, executor, { refreshes++ }, { calls.add(clock); success }, { clock },
            reportWriteFailure = { _, _ -> },
        )
    }

    @After fun stop() { executor.shutdownNow() }

    private fun queueDenial() {
        sync.edit(app, GrantState.Denied)
        writes.removeFirst().run()
    }

    @Test fun failedOfflineEditShowsPreviousStateAndCanBeRetried() {
        val rows = sync.cachedApps(0) { true }
        val obstacle = folder.newFolder("pending_offline_grants.json")
        queueDenial()
        val failed = sync.overlay(rows).single()
        assertEquals(GrantState.Allowed, failed.grant)
        assertEquals(GrantApplyState.Error, failed.applyState)
        sync.status(true)
        sync.scan(allowed)
        assertTrue(calls.isEmpty())
        assertTrue(sync.needsQueue(app.key))
        check(obstacle.delete())
        queueDenial()
        sync.scan(allowed)
        assertEquals(listOf(0L), calls)
        sync.scan(denied)
        assertEquals(GrantApplyState.Idle, sync.overlay(sync.liveApps!!).single().applyState)
    }

    @Test fun failedStaleAndEmptyScansPreservePendingDenial() {
        queueDenial()
        val cache = File(folder.root, "cached_apps.json")
        val original = cache.readText()
        sync.status(true)
        assertNull(sync.liveApps)
        sync.scan(null)
        sync.scan(arrayOf("truncated"))
        sync.status(false)
        sync.scan(emptyArray())
        assertEquals(original, cache.readText())
        assertEquals(GrantState.Denied, store.loadPending().single().grant)
        sync.status(true)
        sync.scan(emptyArray())
        assertEquals(app.key, store.loadPending().single().key)
        assertTrue(store.load().isEmpty())
        assertTrue(calls.isEmpty())
        sync.scan(allowed)
        assertEquals(listOf(0L), calls)
    }

    @Test fun rootSnapshotDefersShellDenialUntilReconnect() {
        queueDenial()
        sync.status(true)
        sync.scan(allowed.copyOf().apply { this[5] = "1" })
        assertTrue(calls.isEmpty())
        assertEquals(GrantApplyState.Idle, sync.overlay(sync.liveApps!!).single().applyState)
        assertEquals(app.key, store.loadPending().single().key)
        sync.status(false)
        sync.status(true)
        sync.scan(allowed)
        assertEquals(listOf(0L), calls)
    }

    @Test fun foregroundPollsCannotBypassFailedScanBudget() {
        val gate = NaruruBridge.ScanBackoff()
        for (deadline in listOf(2000L, 8000L, 23000L)) {
            gate.failed(clock)
            while (clock < deadline) {
                assertTrue(!gate.allows(clock))
                clock += 200
            }
            assertTrue(gate.allows(clock))
        }
        gate.failed(clock)
        assertTrue(!gate.allows(999999))
        gate.reset()
        assertTrue(gate.allows(clock))
    }

    @Test fun reconnectDispatchesWithoutActivityAndOnlyActualGrantConfirms() {
        queueDenial()
        sync.status(true)
        sync.status(true)
        assertEquals(1, refreshes)
        sync.scan(allowed)
        assertEquals(listOf(0L), calls)
        val displayed = sync.overlay(sync.liveApps!!).single()
        assertEquals(GrantApplyState.Pending, displayed.applyState)
        assertEquals(GrantState.Denied, displayed.grant)
        sync.scan(allowed)
        assertEquals(1, store.loadPending().size)
        assertTrue(File(folder.root, "cached_apps.json").readText().contains("Allowed"))
        sync.scan(denied)
        assertTrue(store.loadPending().isEmpty())
        assertEquals(GrantState.Denied, store.load().single().grant)
    }

    @Test fun rapidEditsStayOrderedAndStaleReadsCannotUndoTheLatestToggle() {
        val stale = sync.cachedApps(0) { true }
        val sequence = listOf(GrantState.Denied, GrantState.Allowed, GrantState.Denied)
        sequence.forEach { sync.edit(app, it) }
        assertEquals(GrantState.Denied, sync.overlay(stale).single().grant)
        sequence.forEach { expected ->
            writes.removeFirst().run()
            assertEquals(expected, store.loadPending().single().grant)
            assertEquals(GrantState.Denied, sync.overlay(stale).single().grant)
        }
    }

    @Test fun backgroundRetryRequestsAnotherScanWithoutPolling() {
        success = false
        queueDenial()
        sync.status(true)
        sync.scan(allowed)
        for (delay in listOf(2000L, 6000L, 15000L)) {
            assertEquals(delay, delayMs)
            clock += delay
            timer.run()
            assertEquals(calls.size + 1, refreshes)
            sync.scan(allowed)
        }
        assertEquals(listOf(0L, 2000L, 8000L, 23000L), calls)
        assertTrue(executor.queue.all { (it as ScheduledFuture<*>).isCancelled })
    }

    @Test fun repeatedPollsRespectDeadlinesAndReconnectResetsBudget() {
        success = false
        queueDenial()
        sync.status(true)
        repeat(151) { tick ->
            clock = tick * 400L
            sync.scan(allowed)
        }
        assertEquals(listOf(0L, 2000L, 8000L, 23200L), calls)
        assertEquals(GrantApplyState.Error, sync.overlay(sync.liveApps!!).single().applyState)
        assertEquals(1, store.loadPending().size)
        sync.status(false)
        sync.status(true)
        sync.scan(allowed)
        assertEquals(5, calls.size)
        queueDenial()
        sync.scan(allowed)
        assertEquals(6, calls.size)
    }

    @Test fun failedScansStopSchedulingAfterThreeRetries() {
        sync.status(true)
        for (delay in listOf(2000L, 6000L, 15000L)) {
            sync.scan(null)
            assertEquals(delay, delayMs)
            timer.run()
        }
        sync.scan(null)
        assertEquals(4, refreshes)
        assertTrue(executor.queue.all { (it as ScheduledFuture<*>).isCancelled })
    }

    @Test fun transientOmissionsDoNotResetRetryBudget() {
        success = false
        queueDenial()
        sync.status(true)
        repeat(151) { tick ->
            clock = tick * 400L
            sync.scan(allowed)
        }
        assertEquals(4, calls.size)
        repeat(3) {
            clock += 20000L
            sync.scan(emptyArray())
            clock += 20000L
            sync.scan(allowed)
        }
        assertEquals(4, calls.size)
        assertEquals(GrantApplyState.Error, sync.overlay(sync.liveApps!!).single().applyState)
        assertEquals(1, store.loadPending().size)
    }
}
