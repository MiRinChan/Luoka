package io.github.libreluoka.naruru.scripts

import io.github.libreluoka.naruru.ui.LogEntry
import io.github.libreluoka.naruru.ui.LogLevel
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class ScriptLogStore(rootDir: File) {
    private val file = File(rootDir, "logs.json")
    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())
    private val state = MutableStateFlow<List<LogEntry>>(emptyList())
    val updates = state.asStateFlow()
    private var loaded = false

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

    private fun save(rows: List<LogEntry>) {
        file.saveJson(rows.map {
            mapOf("source" to it.source, "message" to it.message, "time" to it.time,
                "timestampMs" to it.timestampMs, "level" to it.level.name, "id" to it.scriptId)
        })
        state.value = rows
    }

    @Synchronized fun append(level: LogLevel, source: String, message: String, scriptId: String?,
                             timestampMs: Long = System.currentTimeMillis()): LogEntry {
        val entry = LogEntry(source, message.take(8192),
            clock.format(Instant.ofEpochMilli(timestampMs)), level, scriptId, timestampMs)
        save((entries() + entry).takeLast(200))
        return entry
    }

    @Synchronized fun clearForScript(scriptId: String) = save(entries().filterNot { it.scriptId == scriptId })
}
