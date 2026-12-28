package io.github.libreluoka.naruru.scripts

import io.github.libreluoka.naruru.ui.LogLevel
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScriptRuntimeManagerTest {
    @get:Rule val temp = TemporaryFolder()
    private val id = "dev.example"

    private fun install(root: File, triggers: String, id: String = this.id): ScriptRepository {
        val bytes = """{"manifest_version":1,"id":"$id","name":"Example","triggers":[$triggers]}""".toByteArray()
        val repo = ScriptRepository(root)
        repo.install(ParsedScriptPackage(ScriptPackageValidator.manifest(bytes),
            mapOf("manifest.json" to bytes, "main.py" to byteArrayOf()), bytes.size))
        repo.setEnabled(id, true)
        return repo
    }

    @Test fun lifecycleAndRouting() {
        val root = temp.root
        val repo = install(root, """"onStart","onUnlock"""")
        val hooks = LinkedBlockingQueue<String>()
        val notifications = LinkedBlockingQueue<String>()
        val logs = ScriptLogStore(root)
        val engine = ScriptEngineRunner { _, _, hook, _, callback ->
            hooks.add(hook)
            if (hook == "on_activate") {
                callback.onRpc("log.notify", """{"message":"ready"}""")
                callback.onRpc("storage.set", """{"key":"count","value":42}""")
                callback.onRpc("shell.run", "{}")
            }
            if (hook == "on_unlock") error("isolated failure")
            ScriptResult(true)
        }
        val remote = LinkedBlockingQueue<String>()
        ScriptRuntimeManager(repo, logs, ScriptKvStore(root), engine,
            { method, _ -> remote.add(method); "{}" },
            { script, name, message -> notifications.add("$script/$name/$message") }, File(root, "session.json")).use { runtime ->
            runtime.onScriptEnabledChanged(id, true)
            runtime.onServerConnected("one")
            runtime.onServerConnected("one")
            assertEquals("on_activate", hooks.poll(5, TimeUnit.SECONDS))
            assertEquals("on_start", hooks.poll(5, TimeUnit.SECONDS))
            awaitCondition { completed() == setOf(id) }
            runtime.onServerDisconnected()
            runtime.onServerConnected("one")
            runtime.onDeviceUnlocked()
            assertEquals("on_unlock", hooks.poll(5, TimeUnit.SECONDS))
            awaitCondition { logs.entries().lastOrNull()?.level == LogLevel.Error }
            runtime.onServerConnected("two")
            assertEquals("on_start", hooks.poll(5, TimeUnit.SECONDS))
            runtime.onScriptEnabledChanged(id, false)
            assertEquals("on_deactivate", hooks.poll(5, TimeUnit.SECONDS))
            assertEquals("dev.example/Example/ready", notifications.poll())
            assertEquals("shell.run", remote.poll())
            assertEquals(42L, ScriptKvStore(root).get(id, "count"))
            val entries = ScriptLogStore(root).entries()
            assertEquals(listOf(LogLevel.Notify, LogLevel.Error), entries.map { it.level })
            assertEquals("isolated failure", entries.last().message)
            assertEquals(id, entries.first().scriptId)
        }
    }

    @Test fun workerCancellation() {
        val root = temp.root
        val repo = install(root, """"background"""")
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val engine = ScriptEngineRunner { _, _, hook, _, callback ->
            if (hook == "background") {
                started.countDown()
                try {
                    while (!callback.isCancelled()) Thread.sleep(5)
                } finally {
                    if (callback.isCancelled()) stopped.countDown()
                }
            }
            ScriptResult(true)
        }
        ScriptRuntimeManager(repo, ScriptLogStore(root), ScriptKvStore(root), engine,
            { _, _ -> "{}" }, { _, _, _ -> }).use { runtime ->
            runtime.onServerConnected("one")
            assertTrue(started.await(5, TimeUnit.SECONDS))
            runtime.onServerDisconnected()
            assertTrue(stopped.await(5, TimeUnit.SECONDS))
        }
    }

    @Test fun boundedStores() {
        val store = ScriptKvStore(temp.root)
        store.set(id, "key", "old")
        assertTrue(runCatching { store.set(id, "key", "x".repeat(262144)) }.isFailure)
        assertEquals("old", store.get(id, "key"))
        assertNull(store.get("another", "key"))
        store.clearForScript(id)
        assertNull(store.get(id, "key"))
        val logs = ScriptLogStore(temp.root)
        repeat(201) { logs.append(LogLevel.Info, "source", it.toString(), id) }
        assertEquals("1", ScriptLogStore(temp.root).entries().first().message)
        logs.clearForScript(id)
        assertTrue(logs.entries().isEmpty())
    }

    private fun manager(repo: ScriptRepository, engine: ScriptEngineRunner) =
        ScriptRuntimeManager(repo, ScriptLogStore(temp.root), ScriptKvStore(temp.root), engine,
            { _, _ -> "{}" }, { _, _, _ -> }, File(temp.root, "session.json"))

    private fun awaitCondition(predicate: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (!predicate()) {
            assertTrue("Timed out waiting for script state", System.nanoTime() < end)
            Thread.sleep(5)
        }
    }

    private fun completed(file: String = "session.json"): Set<*> {
        val path = File(temp.root, file)
        if (!path.exists()) return emptySet<String>()
        return ((ScriptJson.parse(path.readText()) as Map<*, *>)["completed"] as List<*>).toSet()
    }

    @Test fun corruptLogsAndSession() {
        val repo = install(temp.root, "\"onStart\"")
        File(temp.root, "logs.json").writeText("[{}]")
        File(temp.root, "session.json").writeText("{")
        val logs = ScriptLogStore(temp.root)
        assertTrue(logs.entries().isEmpty())
        logs.append(LogLevel.Info, "test", "recovered", id)
        assertEquals("recovered", logs.updates.value.single().message)
        logs.clearForScript(id)
        val calls = LinkedBlockingQueue<String>()
        manager(repo) { _, _, hook, _, _ ->
            calls.add(hook)
            ScriptResult(true)
        }.use {
            it.onServerConnected("one")
            assertEquals("on_start", calls.poll(3, TimeUnit.SECONDS))
            awaitCondition { completed() == setOf(id) }
        }
        for (name in listOf("logs", "session")) {
            assertTrue(temp.root.list()!!.any { it.startsWith("$name.json.corrupt-") })
        }
    }

    @Test fun gracefulCloseAllowsCleanupAndSuppressesLateFrames() {
        val repo = install(temp.root, "")
        val states = LinkedBlockingQueue<ScriptUiSessionState>()
        val responses = LinkedBlockingQueue<String>()
        manager(repo) { _, _, _, _, callback ->
            callback.onRpc("ui.render", """{"nodes":[]}""")
            responses.add(callback.onRpc("ui.wait_event", "{}"))
            // The native wrapper calls on_user_close in the same invocation.
            responses.add(callback.onRpc("storage.set", """{"key":"saved","value":true}"""))
            responses.add(callback.onRpc("log.info", """{"message":"closed"}"""))
            responses.add(callback.onRpc("ui.render", "{}"))
            ScriptResult(true)
        }.use { runtime ->
            runtime.openUiSession(id) { states.add(it) }
            assertTrue(states.poll(3, TimeUnit.SECONDS).running)
            runtime.closeUiSession()
            val close = ScriptJson.parse(responses.poll(3, TimeUnit.SECONDS)) as Map<*, *>
            assertEquals(mapOf("type" to "close", "id" to "", "value" to null), close["result"])
            repeat(3) {
                assertEquals(true, (ScriptJson.parse(responses.poll(3, TimeUnit.SECONDS)) as Map<*, *>)["ok"])
            }
            assertEquals(true, ScriptKvStore(temp.root).get(id, "saved"))
            assertEquals("closed", ScriptLogStore(temp.root).entries().single().message)
            assertTrue(states.isEmpty())
        }
    }

    @Test fun slowStartDoesNotBlockDisableOrDisconnect() {
        val repo = install(temp.root, "\"onStart\"")
        install(temp.root, "", "other")
        val entered = CountDownLatch(1)
        val disabled = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        manager(repo) { dir, _, hook, _, callback ->
            if (hook == "on_start") {
                entered.countDown()
                try {
                    CountDownLatch(1).await(8, TimeUnit.SECONDS)
                } finally {
                    if (callback.isCancelled()) stopped.countDown()
                }
            }
            if (hook == "on_deactivate" && File(dir).name == "other") disabled.countDown()
            ScriptResult(true)
        }.use {
            it.onServerConnected("one")
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            repo.setEnabled("other", false)
            it.onScriptEnabledChanged("other", false)
            assertTrue(disabled.await(2, TimeUnit.SECONDS))
            it.onServerDisconnected()
            assertTrue(stopped.await(2, TimeUnit.SECONDS))
        }
    }

    @Test fun blockedUiIsReplacedAndInterruptedAtDeadline() {
        val repo = install(temp.root, "")
        install(temp.root, "", "other")
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val states = LinkedBlockingQueue<ScriptUiSessionState>()
        manager(repo) { dir, _, _, _, callback ->
            if (File(dir).name == id) {
                entered.countDown()
                try {
                    CountDownLatch(1).await(8, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    if (callback.isCancelled()) interrupted.countDown()
                }
            }
            ScriptResult(true)
        }.use {
            it.openUiSession(id) { states.add(it) }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            it.openUiSession("other") { states.add(it) }
            assertEquals("other", states.poll(1, TimeUnit.SECONDS)?.scriptId)
            assertTrue(interrupted.await(4, TimeUnit.SECONDS))
            it.openUiSession("missing") { states.add(it) }
            assertEquals("Script is no longer installed", states.poll(2, TimeUnit.SECONDS)?.error)
        }
    }

    @Test fun coalescedChangesPreserveSubmitAndClick() {
        val repo = install(temp.root, "")
        val release = CountDownLatch(1)
        val received = LinkedBlockingQueue<Map<*, *>>()
        val states = LinkedBlockingQueue<ScriptUiSessionState>()
        manager(repo) { _, _, _, _, callback ->
            release.await(4, TimeUnit.SECONDS)
            repeat(3) {
                val response = ScriptJson.parse(callback.onRpc("ui.wait_event", "{}")) as Map<*, *>
                received.add(response["result"] as Map<*, *>)
            }
            callback.onRpc("ui.render", """{"nodes":[]}""")
            ScriptResult(true)
        }.use { runtime ->
            runtime.openUiSession(id) { states.add(it) }
            repeat(100) { runtime.sendUiEvent(id, "change", "input", ScriptInputEdit(it.toLong(), "$it")) }
            runtime.sendUiEvent(id, "submit", "input", "99")
            runtime.sendUiEvent(id, "click", "button")
            release.countDown()
            val change = received.poll(3, TimeUnit.SECONDS)
            assertEquals("change", change["type"])
            assertEquals("99", change["value"])
            assertEquals("submit", received.poll(3, TimeUnit.SECONDS)["type"])
            assertEquals("click", received.poll(3, TimeUnit.SECONDS)["type"])
            assertEquals(99L, states.poll(3, TimeUnit.SECONDS).inputRevisions["input"])
        }
    }

    @Test fun resumePartialStartupAndDispatchBootOnce() {
        val repo = install(temp.root, "\"onStart\",\"onBoot\"")
        install(temp.root, "\"onStart\"", "other")
        val calls = LinkedBlockingQueue<String>()
        val blocked = CountDownLatch(1)
        val engine = ScriptEngineRunner { dir, _, hook, _, _ ->
            calls.add("${File(dir).name}/$hook")
            ScriptResult(true)
        }
        manager(repo) { dir, entry, hook, context, callback ->
            if (File(dir).name == "other") {
                blocked.countDown()
                CountDownLatch(1).await(8, TimeUnit.SECONDS)
            }
            engine.runHook(dir, entry, hook, context, callback)
        }.use {
            it.onServerConnected("one", 5)
            assertTrue(blocked.await(3, TimeUnit.SECONDS))
            awaitCondition { completed("boot_session.json") == setOf(id) }
            assertEquals(setOf(id), completed())
        }
        assertEquals(listOf("$id/on_start", "$id/on_boot"), calls.toList())
        calls.clear()
        manager(repo, engine).use {
            it.onServerConnected("one", 5)
            it.onServerConnected("one", 5)
            awaitCondition { completed() == setOf(id, "other") }
            it.runManual(id)
            assertEquals("other/on_start", calls.poll(3, TimeUnit.SECONDS))
            assertEquals("$id/on_start", calls.poll(3, TimeUnit.SECONDS))
            it.onServerConnected("two", 6)
            awaitCondition { calls.size >= 3 }
            assertEquals(setOf("$id/on_start", "other/on_start", "$id/on_boot"), calls.toSet())
        }
    }

    @Test fun backgroundLimitAndCompletedWorkerRelease() {
        val repo = install(temp.root, "\"background\"", "aa")
        for (i in 1..8) install(temp.root, "\"background\"", "bg$i")
        val release = CountDownLatch(1)
        val started = LinkedBlockingQueue<String>()
        manager(repo) { dir, _, hook, _, _ ->
            if (hook == "background") {
                val name = File(dir).name
                started.add(name)
                if (name == "aa") release.await(5, TimeUnit.SECONDS)
                else CountDownLatch(1).await(10, TimeUnit.SECONDS)
            }
            ScriptResult(true)
        }.use { runtime ->
            runtime.onServerConnected("one")
            awaitCondition { started.size == 8 }
            assertFalse("bg8" in started)
            awaitCondition { ScriptLogStore(temp.root).entries().any { it.scriptId == "bg8" && "limit" in it.message } }
            started.clear()
            release.countDown()
            awaitCondition {
                runtime.refreshBackground("bg8")
                started.poll(30, TimeUnit.MILLISECONDS) == "bg8"
            }
            runtime.refreshBackground("bg8")
            awaitCondition { "bg8" in started }
        }
    }

    @Test fun deletionCancelsRunningAndQueuedHooksAndClosingUi() {
        val repo = install(temp.root, "")
        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        val responses = LinkedBlockingQueue<String>()
        val calls = LinkedBlockingQueue<String>()
        manager(repo) { _, _, hook, _, callback ->
            calls.add(hook)
            entered.countDown()
            try {
                release.await(6, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                release.await(6, TimeUnit.SECONDS)
            }
            responses.add(callback.onRpc("storage.set", """{"key":"stale","value":1}"""))
            responses.add(callback.onRpc("log.info", """{"message":"stale"}"""))
            ScriptResult(true, stdout = "stale")
        }.use { runtime ->
            runtime.openUiSession(id) {}
            runtime.runManual(id)
            runtime.runManual(id)
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            runtime.closeUiSession()
            assertTrue(repo.delete(id))
            runtime.deleted(id)
            awaitCondition { repo.pendingDeletions().isEmpty() }
            install(temp.root, "")
            release.countDown()
            repeat(4) {
                val result = ScriptJson.parse(responses.poll(3, TimeUnit.SECONDS)) as Map<*, *>
                assertEquals(false, result["ok"])
            }
            assertEquals(listOf("on_start", "on_user_open"), calls.sorted())
            assertNull(ScriptKvStore(temp.root).get(id, "stale"))
            assertTrue(ScriptLogStore(temp.root).entries().isEmpty())
        }
    }
}
