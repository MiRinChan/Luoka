package io.github.libreluoka.naruru.scripts

import io.github.libreluoka.naruru.ui.LogEntry
import io.github.libreluoka.naruru.ui.LogLevel
import java.io.Closeable
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class ScriptLogStore(rootDir: File, private val debounceMs: Long = 0L) : Closeable {
    private val file = File(rootDir, "logs.json")
    private val state = MutableStateFlow<List<LogEntry>>(emptyList())
    val updates = state.asStateFlow()
    private var loaded = false
    private var dirty = false
    private var pendingFlush: ScheduledFuture<*>? = null
    private val writer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "luoka-script-logs").apply { isDaemon = true }
    }
    private val clockFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }
    }

    @Synchronized fun entries(): List<LogEntry> {
        if (!loaded) state.value = file.readJsonOrNull { raw ->
            (raw as List<*>).takeLast(200).map {
                val row = it as Map<*, *>
                LogEntry(row["source"] as String, row["message"] as String, row["time"] as String,
                    LogLevel.valueOf(row["level"] as String), row["id"] as String?, row["timestampMs"] as? Long)
            }
        }.orEmpty()
        loaded = true
        return state.value
    }

    private fun writeDisk(rows: List<LogEntry>) {
        file.saveJson(rows.map {
            mapOf("source" to it.source, "message" to it.message, "time" to it.time,
                "timestampMs" to it.timestampMs, "level" to it.level.name, "id" to it.scriptId)
        })
    }

    private fun schedulePersist(rows: List<LogEntry>) {
        state.value = rows
        if (debounceMs <= 0L) {
            dirty = false
            pendingFlush?.cancel(false)
            pendingFlush = null
            writeDisk(rows)
            return
        }
        dirty = true
        if (pendingFlush == null && !writer.isShutdown) {
            pendingFlush = writer.schedule({ flush() }, debounceMs, TimeUnit.MILLISECONDS)
        }
    }

    @Synchronized fun flush() {
        pendingFlush?.cancel(false)
        pendingFlush = null
        if (!dirty) return
        dirty = false
        writeDisk(state.value)
    }

    @Synchronized fun append(level: LogLevel, source: String, message: String, scriptId: String?,
                             timestampMs: Long = System.currentTimeMillis()): LogEntry {
        val formatted = clockFormat.get()?.format(Date(timestampMs)).orEmpty()
        val entry = LogEntry(source, message.take(8192), formatted, level, scriptId, timestampMs)
        schedulePersist((entries() + entry).takeLast(200))
        return entry
    }

    @Synchronized fun clearForScript(scriptId: String) {
        val filtered = entries().filterNot { it.scriptId == scriptId }
        state.value = filtered
        dirty = false
        pendingFlush?.cancel(false)
        pendingFlush = null
        writeDisk(filtered)
    }

    override fun close() {
        flush()
        writer.shutdown()
    }
}
