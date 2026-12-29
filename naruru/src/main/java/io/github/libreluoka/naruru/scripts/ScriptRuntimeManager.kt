package io.github.libreluoka.naruru.scripts

import io.github.libreluoka.naruru.ui.LogLevel
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ScriptRuntimeManager(
    private val repository: ScriptRepository,
    private val logs: ScriptLogStore,
    private val storage: ScriptKvStore,
    private val engine: ScriptEngineRunner,
    private val privileged: (String, String) -> String,
    private val onNotify: (String, String, String) -> Unit,
    private val sessionFile: File? = null,
    private val host: ScriptHostServices = ScriptHostServices.Unsupported,
    private val awaitReady: () -> Unit = {},
) : AutoCloseable {
    private val events = Executors.newSingleThreadExecutor()
    private val backgroundLimit = 8
    private val workers = Executors.newFixedThreadPool(backgroundLimit)
    private val hooks = Executors.newFixedThreadPool(4)
    private val uiWorker = Executors.newFixedThreadPool(4) { task ->
        Thread(task, "script-ui").apply { isDaemon = true }
    }
    private val deadlines = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "script-close").apply { isDaemon = true }
    }
    private val background = mutableMapOf<String, Invocation>()
    private val pending = mutableMapOf<String, ArrayDeque<Hook>>()
    private var connected = false
    private var startup: Delivery? = null
    private var boot: Delivery? = null
    private var activeUi: UiSession? = null
    private val sessions = mutableSetOf<UiSession>()

    private open class Invocation {
        val cancelled = AtomicBoolean()
        @Volatile var connection: HttpURLConnection? = null
        private var thread: Thread? = null

        fun execute(block: () -> Unit) {
            synchronized(this) {
                if (cancelled.get()) return
                thread = Thread.currentThread()
            }
            try {
                block()
            } finally {
                synchronized(this) { thread = null }
            }
        }

        @Synchronized fun cancel() {
            cancelled.set(true)
            thread?.interrupt()
            connection?.let { http ->
                // Some HTTP implementations wait for a blocked read inside disconnect().
                CompletableFuture.runAsync { http.disconnect() }
            }
        }
    }

    private class Delivery(val file: File?, val field: String, val key: Any) {
        val completed = file?.readJsonOrNull { raw ->
            val row = raw as Map<*, *>
            require(row[field] is String && field == "session" || row[field] is Long && field == "boot")
            val ids = (row["completed"] as List<*>).map { it as String }
            if (row[field] == key) ids.toMutableSet() else mutableSetOf()
        } ?: mutableSetOf()

        fun record(id: String) {
            completed.add(id)
            file?.saveJson(mapOf(field to key, "completed" to completed))
        }
    }

    private class Hook(val script: InstalledScript, val name: String, val delivery: Delivery?) : Invocation()

    init {
        event {
            awaitReady()
            for (id in repository.pendingDeletions()) {
                runCatching { repository.completeDeletion(id, storage, logs) }.onFailure { error(null, it) }
            }
        }
    }

    private fun event(block: () -> Unit) {
        try {
            events.execute { runCatching(block).onFailure { error(null, it) } }
        } catch (e: RejectedExecutionException) {
            if (!events.isShutdown) throw e
        }
    }

    private fun error(script: InstalledScript?, failure: Throwable) {
        runCatching {
            logs.append(LogLevel.Error, script?.manifest?.name ?: "SCRIPT",
                failure.message ?: failure.toString(), script?.manifest?.id)
        }
    }

    // Serialize hooks for one script without occupying a worker while it waits its turn.
    private fun dispatch(script: InstalledScript, name: String, delivery: Delivery? = null) {
        val id = script.manifest.id
        if (delivery != null && id in delivery.completed) return
        val queue = pending.getOrPut(id) { ArrayDeque() }
        val hook = Hook(script, name, delivery)
        queue.addLast(hook)
        if (queue.size == 1) launch(hook)
    }

    private fun launch(hook: Hook) {
        val id = hook.script.manifest.id
        hooks.execute {
            hook.execute { run(hook.script, hook.name, hook) }
            event {
                val queue = pending[id] ?: return@event
                if (queue.firstOrNull() !== hook) return@event
                queue.removeFirst()
                try {
                    if (!hook.cancelled.get()) hook.delivery?.record(id)
                } finally {
                    if (queue.isEmpty()) pending.remove(id) else launch(queue.first())
                }
            }
        }
    }

    fun onScriptEnabledChanged(scriptId: String, enabled: Boolean) = event {
        stop(scriptId)
        if (!enabled) cancelSessions(scriptId)
        val script = repository.get(scriptId) ?: return@event
        dispatch(script, if (enabled) "on_activate" else "on_deactivate")
        if (enabled) start(script)
    }

    fun refreshBackground(id: String) = event {
        background.remove(id)?.cancel()
        repository.get(id)?.let(::start)
    }

    fun onServerConnected(sessionKey: String, bootCount: Int = -1) = event {
        val bootKey = bootCount.takeIf { it >= 0 }?.toLong()
        if (connected && startup?.key == sessionKey && boot?.key == bootKey) return@event
        val scripts = repository.list().filter { it.enabled }
        if (connected) stopAll()
        if (startup?.key != sessionKey) startup = Delivery(sessionFile, "session", sessionKey)
        if (boot?.key != bootKey) {
            boot = bootKey?.let { Delivery(sessionFile?.resolveSibling("boot_session.json"), "boot", it) }
        }
        connected = true
        for (script in scripts) {
            if (ScriptTriggers.ON_START in script.enabledTriggers) dispatch(script, "on_start", startup)
            if (ScriptTriggers.ON_BOOT in script.enabledTriggers) boot?.let { dispatch(script, "on_boot", it) }
            start(script)
        }
    }

    fun onServerDisconnected() = event {
        connected = false
        stopAll()
    }

    fun onDeviceUnlocked() = event {
        for (script in repository.list()) {
            if (script.enabled && ScriptTriggers.ON_UNLOCK in script.enabledTriggers) dispatch(script, "on_unlock")
        }
    }

    private class UiSession(val id: String, val publish: (ScriptUiSessionState) -> Unit) : Invocation() {
        val closing = AtomicBoolean()
        private val queue = LinkedBlockingDeque<Map<String, Any?>>(64)
        private val close = mapOf("type" to "close", "id" to "", "value" to null)
        val revisions = mutableMapOf<String, Long>()
        @Volatile var state = ScriptUiSessionState(id, id)

        fun update(next: ScriptUiSessionState) {
            state = next
            if (!closing.get() && !cancelled.get()) publish(next)
        }

        @Synchronized fun enqueue(type: String, id: String, value: Any?) {
            if (closing.get() || cancelled.get()) return
            val last = queue.peekLast()
            if (type == "change" && last?.get("type") == type && last["id"] == id) {
                queue.removeLastOccurrence(last)
            }
            queue.offer(mapOf("type" to type, "id" to id, "value" to value))
        }

        @Synchronized fun beginClose() {
            closing.set(true)
            queue.clear()
            queue.offer(close)
        }

        fun waitEvent(timeout: Number?): Map<String, Any?> {
            if (closing.get()) return close
            val event = if (timeout == null) queue.take() else {
                queue.poll((timeout.toDouble().coerceIn(0.05, 30.0) * 1000).toLong(), TimeUnit.MILLISECONDS)
            }
            if (closing.get()) return close
            val edit = event?.get("value") as? ScriptInputEdit
            if (edit != null) {
                revisions[event["id"] as String] = edit.revision
                return event + ("value" to edit.text)
            }
            return event ?: mapOf("type" to "timeout", "id" to "", "value" to null)
        }
    }

    @Synchronized
    fun openUiSession(scriptId: String, onState: (ScriptUiSessionState) -> Unit) {
        closeUiSession()
        val ui = UiSession(scriptId, onState)
        activeUi = ui
        sessions.add(ui)
        uiWorker.execute {
            try {
                ui.execute session@{
                    awaitReady()
                    if (ui.closing.get()) return@session
                    val script = checkNotNull(repository.get(scriptId)) { "Script is no longer installed" }
                    ui.state = ui.state.copy(scriptName = script.manifest.name,
                        packageDirPath = repository.packageDir(scriptId).path)
                    if (script.enabled) run(script, "on_user_open", ui, ui)
                }
            } catch (failure: Exception) {
                ui.state = ui.state.copy(error = failure.message ?: failure.toString())
            } finally {
                synchronized(this) { sessions.remove(ui) }
                ui.update(ui.state.copy(loading = false, running = false))
            }
        }
    }

    @Synchronized
    fun sendUiEvent(scriptId: String, type: String, id: String, value: Any? = null) {
        activeUi?.takeIf { it.id == scriptId }?.enqueue(type, id, value)
    }

    @Synchronized
    fun closeUiSession(scriptId: String? = null) {
        val ui = activeUi ?: return
        if (scriptId != null && scriptId != ui.id) return
        activeUi = null
        ui.beginClose()
        if (deadlines.isShutdown) {
            ui.cancel()
            return
        }
        try {
            deadlines.schedule({ ui.cancel() }, 2, TimeUnit.SECONDS)
        } catch (_: RejectedExecutionException) {
            ui.cancel()
        }
    }

    @Synchronized private fun cancelSessions(id: String) {
        sessions.filter { it.id == id }.forEach { it.cancel() }
    }

    fun runManual(scriptId: String) = event {
        repository.get(scriptId)?.takeIf { it.enabled }?.let { dispatch(it, "on_start") }
    }

    fun deleted(id: String) {
        closeUiSession(id)
        event {
            stop(id)
            cancelSessions(id)
            repository.completeDeletion(id, storage, logs)
        }
    }

    private fun stop(id: String) {
        background.remove(id)?.cancel()
        pending.remove(id)?.forEach { it.cancel() }
    }

    private fun stopAll() {
        (background.keys + pending.keys).forEach(::stop)
    }

    private fun start(script: InstalledScript) {
        val id = script.manifest.id
        if (!script.enabled || ScriptTriggers.BACKGROUND !in script.enabledTriggers || id in background) return
        if (background.size >= backgroundLimit) {
            error(script, IllegalStateException("Background script limit reached ($backgroundLimit)"))
            return
        }
        val task = Invocation()
        background[id] = task
        workers.execute {
            try {
                task.execute { run(script, "background", task) }
            } finally {
                event { background.remove(id, task) }
            }
        }
    }

    private fun run(script: InstalledScript, hook: String, task: Invocation, ui: UiSession? = null) {
        val m = script.manifest
        try {
            val callback = object : ScriptRpcCallback {
                override fun isCancelled() = task.cancelled.get() || Thread.currentThread().isInterrupted
                override fun onRpc(method: String, payloadJson: String): String = try {
                    check(!isCancelled()) { "Script cancelled" }
                    route(script, method, payloadJson, task, ui)
                } catch (e: Exception) {
                    ScriptJson.stringify(mapOf("ok" to false, "error" to (e.message ?: e.toString())))
                }
            }
            val result = engine.runHook(repository.packageDir(m.id).path, m.entry, hook,
                ScriptJson.stringify(mapOf("id" to m.id, "hook" to hook)), callback)
            synchronized(logs) {
                if (task.cancelled.get()) return
                if (result.stdout.isNotBlank()) logs.append(LogLevel.Info, m.name, result.stdout, m.id)
                if (!result.ok) {
                    ui?.state = ui.state.copy(error = result.error)
                    logs.append(LogLevel.Error, m.name, result.error, m.id)
                }
            }
        } catch (failure: Throwable) {
            synchronized(logs) {
                if (task.cancelled.get()) return
                ui?.state = ui.state.copy(error = failure.message ?: failure.toString())
                error(script, failure)
            }
        }
    }

    private fun route(script: InstalledScript, method: String, json: String, task: Invocation, ui: UiSession?): String {
        if (method.substringBefore('.') in setOf("shell", "settings", "input", "radio", "binder", "java")) {
            return privileged(method, json)
        }
        when (method) {
            "clipboard.set", "files.export_dir", "files.share_zip" ->
                check(ui != null && !ui.closing.get()) { "This action requires an active script UI" }
        }
        val a = ScriptJson.parse(json) as Map<*, *>
        val m = script.manifest
        val value: Any? = when (method) {
            "log.notify", "log.info", "log.warn", "log.error" -> {
                val level = when (method) {
                    "log.notify" -> LogLevel.Notify
                    "log.error" -> LogLevel.Error
                    "log.warn" -> LogLevel.Warn
                    else -> LogLevel.Info
                }
                val entry = synchronized(logs) {
                    check(!task.cancelled.get())
                    logs.append(level, m.name, a["message"] as String, m.id)
                }
                if (level == LogLevel.Notify) onNotify(m.id, m.name, entry.message)
                null
            }
            "storage.get" -> storage.get(m.id, a["key"] as String, a["default"])
            "storage.set", "storage.delete" -> synchronized(storage) {
                check(!task.cancelled.get())
                val key = a["key"] as String
                if (method == "storage.set") storage.set(m.id, key, a["value"]) else storage.delete(m.id, key)
                null
            }
            "host.locale" -> host.locale()
            "clipboard.set" -> {
                host.copyToClipboard((a["text"] as String).take(65536))
                null
            }
            "files.export_dir" -> {
                val dir = repository.packageDir(m.id)
                val files = ScriptHostFiles.parseExportFiles(a["files"], dir)
                val exported = host.exportToDirectory(dir, files) { task.cancelled.get() || ui?.closing?.get() == true }
                mapOf("exported" to exported.orEmpty(), "cancelled" to (exported == null))
            }
            "files.share_zip" -> {
                val dir = repository.packageDir(m.id)
                val files = ScriptHostFiles.parseExportFiles(a["files"], dir)
                val archiveName = a["archive_name"] as String
                val title = (a["title"] as? String).orEmpty().take(120)
                host.shareZip(m.id, dir, archiveName, files, title) {
                    task.cancelled.get() || ui?.closing?.get() == true
                }
                mapOf("shared" to true)
            }
            "http.request" -> request(a, task)
            "ui.render" -> {
                checkNotNull(ui)
                val customTitle = (a["title"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.take(80)
                if (!ui.closing.get()) ui.update(ui.state.copy(
                    scriptName = customTitle ?: ui.state.scriptName,
                    loading = false, running = true, hasCustomUi = true,
                    inputRevisions = ui.revisions.toMap(),
                    nodes = ScriptUiNodeParser.parseNodes(a["nodes"]),
                ))
                null
            }
            "ui.wait_event" -> checkNotNull(ui).waitEvent(ScriptJson.numberValue(a["timeout"]))
            else -> error("Unknown RPC method: $method")
        }
        return ScriptJson.stringify(mapOf("ok" to true, "result" to value))
    }

    private fun request(args: Map<*, *>, task: Invocation): Map<String, Any?> {
        val url = URL(args["url"] as String)
        require(url.protocol == "http" || url.protocol == "https")
        val connection = url.openConnection() as HttpURLConnection
        task.connection = connection
        try {
            check(!task.cancelled.get())
            val timeout = (ScriptJson.numberValue(args["timeout_ms"])?.toLong() ?: 10000L)
                .coerceIn(1, 30000).toInt()
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            connection.requestMethod = args["method"] as String
            (args["headers"] as? Map<*, *>)?.forEach { (k, v) -> connection.setRequestProperty(k as String, v as String) }
            args["body"]?.let {
                connection.doOutput = true
                connection.outputStream.use { stream -> stream.write((it as String).toByteArray()) }
            }
            val status = connection.responseCode
            val input = if (status >= 400) connection.errorStream else connection.inputStream
            val bytes = input?.use {
                ScriptPackageValidator.readBounded(it, 262144)
                    ?: throw IllegalArgumentException("HTTP body exceeds 256 KiB")
            } ?: byteArrayOf()
            val headers = connection.headerFields.filterKeys { it != null }.mapValues { it.value.joinToString(", ") }
            return mapOf("status" to status, "headers" to headers, "body" to bytes.decodeToString())
        } finally {
            task.connection = null
            connection.disconnect()
        }
    }

    override fun close() {
        closeUiSession()
        uiWorker.shutdown()
        deadlines.shutdownNow()
        event {
            stopAll()
            workers.shutdownNow()
            hooks.shutdownNow()
        }
        events.shutdown()
        events.awaitTermination(5, TimeUnit.SECONDS)
        logs.close()
    }
}
