package io.github.libreluoka.naruru.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class LogLevel(val rank: Int) { Info(0), Warn(1), Error(2), Notify(3) }
enum class LogFilterLevel { Notify, WarnAndAbove, All }

sealed interface RelativeTimeLabel {
    data object JustNow : RelativeTimeLabel
    data class MinutesAgo(val count: Long) : RelativeTimeLabel
    data class HoursAgo(val count: Long) : RelativeTimeLabel
    data class DaysAgo(val count: Long) : RelativeTimeLabel
}

internal fun relativeTimeFor(timestampMs: Long, nowMs: Long): RelativeTimeLabel {
    val elapsedSeconds = ((nowMs - timestampMs).coerceAtLeast(0L)) / 1000L
    return when {
        elapsedSeconds < 60L -> RelativeTimeLabel.JustNow
        elapsedSeconds < 3600L -> RelativeTimeLabel.MinutesAgo(elapsedSeconds / 60L)
        elapsedSeconds < 86400L -> RelativeTimeLabel.HoursAgo(elapsedSeconds / 3600L)
        else -> RelativeTimeLabel.DaysAgo(elapsedSeconds / 86400L)
    }
}

data class LogEntry(
    val source: String,
    val message: String,
    val time: String = "",
    val level: LogLevel = inferLevel(source, message),
    val scriptId: String? = null,
    val timestampMs: Long? = null,
) {
    val error: Boolean get() = level == LogLevel.Error
    val warn: Boolean get() = level == LogLevel.Warn
    val isNotify: Boolean get() = level == LogLevel.Notify
    fun formatted() = listOf(time, level.name.uppercase(), source, message)
        .filter(String::isNotBlank)
        .joinToString("  ")

    companion object {
        private fun inferLevel(source: String, message: String) = when {
            source == "APPS" || source == "STATS" -> LogLevel.Info
            failure.containsMatchIn(message) -> LogLevel.Error
            warning.containsMatchIn(message) -> LogLevel.Warn
            else -> LogLevel.Info
        }

        private val failure = Regex("\\b(error|failed|failure|exception|denied|timeout|rejected)\\b", RegexOption.IGNORE_CASE)
        private val warning = Regex("\\b(warn|warning|retry|retrying|deprecated|stale|fallback)\\b", RegexOption.IGNORE_CASE)
    }
}

private val serviceTimeFormat = ThreadLocal.withInitial {
    SimpleDateFormat("HH:mm:ss.SSS", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }
}

internal fun parseServiceLine(line: String): LogEntry {
    val epoch = line.take(13).toLongOrNull()?.takeIf { line.getOrNull(13) == ' ' }
    val body = if (epoch == null) line else line.drop(14)
    val time = epoch?.let { serviceTimeFormat.get()?.format(Date(it)) }.orEmpty()
    return LogEntry("SERVER", body.removePrefix("LibreLuokaHybrid: "), time, timestampMs = epoch)
}

internal fun NaruruUiState.logEntries(): List<LogEntry> = buildList {
    startupLog.lineSequence().filter(String::isNotBlank).forEach { add(LogEntry("START", it)) }
    if (wireless.status.isNotBlank()) add(LogEntry("ADB", wireless.status))
    if (server.connected) {
        add(LogEntry("BINDER", "API ${server.version}   UID ${server.uid}   ${server.seLinuxContext}"))
        add(LogEntry("APPS", "allowed=$allowedCount   denied=$deniedCount   undecided=$undecidedCount"))
    }
    diagnosticText.lineSequence().filter(String::isNotBlank).forEach { line ->
        if (line.startsWith("server pid=")) {
            line.removePrefix("server ").split(' ').chunked(3).forEach {
                add(LogEntry("STATS", it.joinToString("  ")))
            }
        } else {
            add(parseServiceLine(line))
        }
    }
    addAll(scriptLogEntries)
}.sortedBy { it.timestampMs }

internal fun List<LogEntry>.matching(query: String, filterLevel: LogFilterLevel) = filter {
    val included = when (filterLevel) {
        LogFilterLevel.Notify -> it.isNotify
        LogFilterLevel.WarnAndAbove -> it.level.rank >= LogLevel.Warn.rank
        LogFilterLevel.All -> true
    }
    included && (query.isBlank() || it.formatted().contains(query.trim(), ignoreCase = true))
}

internal fun List<LogEntry>.matching(query: String, errorsOnly: Boolean) = filter {
    (!errorsOnly || it.error) && (query.isBlank() || it.formatted().contains(query.trim(), ignoreCase = true))
}

internal data class LogGroup(val first: Int, val end: Int)

// Indices refer to the filtered newest-first view. Copy always keeps the original lines.
internal fun List<LogEntry>.groups(): List<LogGroup> {
    val output = ArrayList<LogGroup>()
    var i = 0
    while (i < size) {
        val start = i++
        while (i < size && this[start].source == this[i].source && this[start].message == this[i].message &&
            this[start].level == this[i].level && this[start].scriptId == this[i].scriptId) i++
        output.add(LogGroup(start, i))
    }
    return output
}
