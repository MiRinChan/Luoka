package io.github.libreluoka.naruru.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.ui.theme.MonoFontFamily
import io.github.libreluoka.naruru.ui.theme.MonoSizes
import io.github.libreluoka.naruru.ui.theme.NaruruCorners
import kotlinx.coroutines.delay

@Composable
internal fun rememberEntries(state: NaruruUiState) = remember(
    state.server, state.previousDiagnostics, state.startupLog, state.wireless.status, state.apps, state.scriptLogEntries,
) { state.logEntries() }

@Composable
internal fun rememberClockMillis(active: Boolean): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        while (true) {
            now = System.currentTimeMillis()
            delay(30_000L)
        }
    }
    return now
}

@Composable
internal fun formatRelativeTime(timestampMs: Long, nowMs: Long): String = when (val rel = relativeTimeFor(timestampMs, nowMs)) {
    RelativeTimeLabel.JustNow -> stringResource(R.string.time_just_now)
    is RelativeTimeLabel.MinutesAgo -> stringResource(R.string.time_minutes_ago, rel.count)
    is RelativeTimeLabel.HoursAgo -> stringResource(R.string.time_hours_ago, rel.count)
    is RelativeTimeLabel.DaysAgo -> stringResource(R.string.time_days_ago, rel.count)
}

@Composable
internal fun logLevelLabel(level: LogLevel): String = stringResource(
    when (level) {
        LogLevel.Info -> R.string.logs_level_info
        LogLevel.Warn -> R.string.logs_level_warn
        LogLevel.Error -> R.string.logs_level_error
        LogLevel.Notify -> R.string.logs_level_notify
    },
)

@Composable
internal fun LogLine(
    entry: LogEntry,
    onOpenScript: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    showRelativeTime: Boolean = false,
    nowMs: Long = System.currentTimeMillis(),
    showLevel: Boolean = true,
    highlightNotifyBackground: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val id = entry.scriptId?.takeIf { entry.isNotify && it.isNotBlank() }
    val clickable = id != null && onOpenScript != null
    val timeText = when {
        showRelativeTime && entry.timestampMs != null -> formatRelativeTime(entry.timestampMs, nowMs)
        else -> entry.time
    }
    val levelTag = if (showLevel) logLevelLabel(entry.level) else ""
    val headerLabel = listOf(levelTag, entry.source).filter(String::isNotBlank).joinToString("  ")
    val headerColor = when (entry.level) {
        LogLevel.Error -> colors.error
        LogLevel.Warn -> colors.tertiary
        LogLevel.Info, LogLevel.Notify -> colors.primary
    }
    val rowBg = if (entry.isNotify && highlightNotifyBackground) {
        lerp(colors.surface, colors.primaryContainer, .55f)
    } else {
        Color.Transparent
    }
    Row(
        modifier.fillMaxWidth()
            .background(rowBg)
            .then(if (clickable) Modifier.clickable { onOpenScript(id) } else Modifier)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    headerLabel,
                    modifier = Modifier.weight(1f),
                    fontFamily = MonoFontFamily,
                    fontSize = MonoSizes.small,
                    lineHeight = MonoSizes.line,
                    fontWeight = FontWeight.Medium,
                    color = headerColor,
                )
                if (timeText.isNotBlank()) {
                    Text(
                        timeText,
                        fontFamily = MonoFontFamily,
                        fontSize = MonoSizes.small,
                        lineHeight = MonoSizes.line,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            Text(
                entry.message, fontFamily = MonoFontFamily, fontSize = MonoSizes.body, lineHeight = MonoSizes.line,
                color = if (entry.error) colors.error else colors.onSurface,
            )
        }
        if (clickable) {
            Spacer(Modifier.width(6.dp))
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp), tint = colors.outline)
        }
    }
}

@Composable
fun DiagnosticsSheet(
    state: NaruruUiState,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
    onOpenScript: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val edgeInsets = BarInsets.union(NaruruCorners.current.safeInsets)
    val bottomPadding = edgeInsets.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding()
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        ServiceLogView(
            state = state,
            onCopy = onCopy,
            modifier = Modifier.windowInsetsPadding(
                edgeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
            onDismiss = onDismiss,
            active = state.showLogSheet,
            onOpenScript = onOpenScript,
            listBottomPadding = bottomPadding,
        )
    }
}

@Composable
internal fun ServiceLogView(
    state: NaruruUiState,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
    active: Boolean = true,
    onOpenFullLogs: (() -> Unit)? = null,
    onOpenScript: ((String) -> Unit)? = null,
    listBottomPadding: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val live = rememberEntries(state)
    var frozen by remember { mutableStateOf<List<LogEntry>?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val isHome = onDismiss == null
    var filterLevel by rememberSaveable {
        mutableStateOf(if (isHome) LogFilterLevel.Notify else LogFilterLevel.All)
    }
    val entries = frozen ?: live
    val visible = remember(entries, query, filterLevel) {
        entries.matching(query, filterLevel).asReversed()
    }
    val groups = remember(visible) { visible.groups() }
    val list = rememberLazyListState()
    val nowMs = rememberClockMillis(active && isHome)
    val isHomeNotifyOnly = isHome && filterLevel == LogFilterLevel.Notify
    LaunchedEffect(query, filterLevel) { list.scrollToItem(0) }
    BackHandler(enabled = active && searching) {
        searching = false
        query = ""
    }
    Column(modifier.fillMaxSize()) {
        if (isHome) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                LevelMenu(filterLevel) { filterLevel = it }
                Row(
                    Modifier
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { onOpenFullLogs?.invoke() }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val tint = MaterialTheme.colorScheme.onSurfaceVariant
                    Text(stringResource(R.string.logs_title), style = MaterialTheme.typography.labelLarge, color = tint)
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = tint)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back))
                }
                Text(stringResource(R.string.logs_title),
                    Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                    Icon(Icons.Rounded.Search, stringResource(R.string.logs_search))
                }
                IconButton(onClick = { frozen = if (frozen == null) live else null }) {
                    Icon(if (frozen == null) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        stringResource(if (frozen == null) R.string.logs_pause else R.string.logs_resume))
                }
                IconButton(enabled = visible.isNotEmpty(), onClick = {
                    onCopy(visible.asReversed().joinToString("\n") { it.formatted() })
                }) { Icon(Icons.Rounded.ContentCopy, stringResource(R.string.logs_copy)) }
            }
            AnimatedVisibility(searching) {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    shape = NaruruCorners.field, singleLine = true, placeholder = { Text(stringResource(R.string.logs_search)) })
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LevelMenu(filterLevel) { filterLevel = it }
                val statusLabel = when {
                    frozen != null -> stringResource(R.string.logs_paused_label)
                    !state.server.connected && state.previousDiagnostics.isNotBlank() -> stringResource(R.string.logs_previous_label)
                    else -> ""
                }
                if (statusLabel.isNotEmpty()) {
                    Text(
                        statusLabel,
                        modifier = Modifier.padding(end = 4.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        HorizontalDivider()
        if (visible.isEmpty()) {
            Text(stringResource(when {
                filterLevel == LogFilterLevel.Notify && query.isBlank() -> R.string.logs_empty_notify
                entries.isEmpty() -> R.string.logs_empty_body
                else -> R.string.logs_no_matches
            }),
                Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            SelectionContainer(Modifier.weight(1f)) {
                LazyColumn(
                    state = list,
                    contentPadding = PaddingValues(bottom = listBottomPadding),
                ) {
                    items(
                        groups,
                        key = { group ->
                            val e = visible[group.first]
                            "${e.timestampMs ?: 0}:${group.first}:${e.source}:${e.message.hashCode()}"
                        },
                    ) { group ->
                        val first = group.first
                        val count = group.end - first
                        val entry = visible[first]
                        var expanded by remember(entry, query, filterLevel) { mutableStateOf(false) }
                        LogLine(
                            entry = entry,
                            onOpenScript = onOpenScript,
                            showRelativeTime = isHome,
                            nowMs = nowMs,
                            showLevel = !isHomeNotifyOnly,
                            highlightNotifyBackground = !isHomeNotifyOnly,
                        )
                        if (count > 1) {
                            val label = stringResource(
                                if (expanded) R.string.logs_collapse else R.string.logs_repeated,
                                count,
                            )
                            val expansion = stringResource(if (expanded) R.string.expanded else R.string.collapsed)
                            Text(
                                label,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { expanded = !expanded }
                                    .semantics { stateDescription = expansion }
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelLarge,
                            )
                            if (expanded) {
                                for (i in first + 1 until group.end) {
                                    LogLine(
                                        entry = visible[i],
                                        onOpenScript = onOpenScript,
                                        showRelativeTime = isHome,
                                        nowMs = nowMs,
                                        showLevel = !isHomeNotifyOnly,
                                        highlightNotifyBackground = !isHomeNotifyOnly,
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                    }
                }
            }
        }
    }
}

private val LogFilterLevel.label: Int
    get() = when (this) {
        LogFilterLevel.Notify -> R.string.logs_notify
        LogFilterLevel.WarnAndAbove -> R.string.logs_warn_and_above
        LogFilterLevel.All -> R.string.logs_filter_all
    }

@Composable
private fun LevelMenu(level: LogFilterLevel, select: (LogFilterLevel) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val expansion = stringResource(if (expanded) R.string.expanded else R.string.collapsed)
    Box {
        Row(
            Modifier
                .clickable(role = androidx.compose.ui.semantics.Role.DropdownList) { expanded = true }
                .semantics { stateDescription = expansion }
                .heightIn(min = 48.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(level.label), style = MaterialTheme.typography.titleSmall)
            Icon(Icons.Rounded.KeyboardArrowDown, null)
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }, shape = NaruruCorners.menu) {
            LogFilterLevel.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.label)) },
                    onClick = { expanded = false; select(option) },
                )
            }
        }
    }
}
