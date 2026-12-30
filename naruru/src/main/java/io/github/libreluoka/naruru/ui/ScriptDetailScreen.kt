package io.github.libreluoka.naruru.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.scripts.ScriptTriggers
import io.github.libreluoka.naruru.ui.components.LuokaSwitch
import io.github.libreluoka.naruru.ui.components.SectionTitle
import io.github.libreluoka.naruru.ui.components.SettingsItemCard
import io.github.libreluoka.naruru.ui.theme.NaruruCorners

@Composable
internal fun ScriptDetailScreen(
    script: ScriptItem,
    logs: List<LogEntry>,
    actions: NaruruActions,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val colors = MaterialTheme.colorScheme
    val recent = logs.asReversed().filter { it.scriptId == script.id }.take(20)
    val nowMs = rememberClockMillis(active = true)

    Box(
        Modifier
            .fillMaxSize()
            .consumeWindowInsets(contentPadding),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = contentPadding.calculateTopPadding() + 8.dp,
                bottom = contentPadding.calculateBottomPadding() + 28.dp,
            ),
        ) {
            item(key = "header") {
                Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ScriptIcon(script, 44.dp)
                        Column(Modifier.padding(start = 14.dp)) {
                            Text(script.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                            Text(
                                script.id,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    val metadata = listOf(script.version, script.author).filter(String::isNotBlank).joinToString(" · ")
                    for (line in listOf(metadata, script.description).filter(String::isNotBlank)) {
                        Text(
                            line,
                            Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }

            if (script.triggers.isNotEmpty()) {
                item(key = "triggers-title") {
                    SectionTitle(
                        stringResource(R.string.script_triggers),
                        Modifier.padding(top = 12.dp, bottom = 4.dp),
                    )
                }
                itemsIndexed(script.triggers, key = { _, t -> "trigger:$t" }) { index, trigger ->
                    val checked = trigger in script.enabledTriggers
                    val label = when (trigger) {
                        ScriptTriggers.ON_START -> stringResource(R.string.script_start)
                        ScriptTriggers.ON_UNLOCK -> stringResource(R.string.script_unlock)
                        ScriptTriggers.ON_BOOT -> stringResource(R.string.script_boot)
                        ScriptTriggers.BACKGROUND -> stringResource(R.string.script_background)
                        else -> trigger
                    }
                    if (index > 0) Spacer(Modifier.height(2.dp))
                    SettingsItemCard(
                        first = index == 0,
                        last = index == script.triggers.lastIndex,
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .toggleable(checked, role = Role.Switch) {
                                    actions.setScriptTriggerEnabled(script.id, trigger, it)
                                }
                                .heightIn(min = NaruruCorners.current.settingsRowMinHeight)
                                .padding(
                                    start = 20.dp,
                                    end = NaruruCorners.current.settingsSwitchInset,
                                    top = NaruruCorners.current.settingsSwitchInset,
                                    bottom = NaruruCorners.current.settingsSwitchInset,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f).padding(end = 12.dp),
                            )
                            LuokaSwitch(checked = checked, onCheckedChange = null)
                        }
                    }
                }
            }

            item(key = "recent-title") {
                SectionTitle(
                    stringResource(R.string.script_recent),
                    Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
            }
            if (recent.isEmpty()) {
                item(key = "recent-empty") {
                    SettingsItemCard(first = true, last = true) {
                        Text(
                            stringResource(R.string.script_empty),
                            Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            } else {
                itemsIndexed(recent, key = { index, entry -> "log:$index:${entry.timestampMs}:${entry.message.hashCode()}" }) { index, entry ->
                    if (index > 0) Spacer(Modifier.height(2.dp))
                    SettingsItemCard(
                        first = index == 0,
                        last = index == recent.lastIndex,
                    ) {
                        LogLine(
                            entry = entry,
                            showRelativeTime = true,
                            nowMs = nowMs,
                            showLevel = true,
                            highlightNotifyBackground = false,
                        )
                    }
                }
            }

            item(key = "actions-title") {
                SectionTitle(
                    stringResource(R.string.script_actions),
                    Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
            }
            item(key = "actions-group") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    ScriptActionCard(
                        icon = Icons.Rounded.PlayArrow,
                        label = R.string.script_open,
                        first = true,
                        last = false,
                        enabled = script.enabled,
                        onClick = { actions.openScript(script.id) },
                    )
                    ScriptActionCard(
                        icon = Icons.Rounded.FileUpload,
                        label = R.string.script_reimport,
                        first = false,
                        last = false,
                        onClick = { actions.reimportScript(script.id) },
                    )
                    ScriptActionCard(
                        icon = Icons.Rounded.DeleteOutline,
                        label = R.string.script_delete,
                        first = false,
                        last = true,
                        destructive = true,
                        onClick = { actions.deleteScript(script.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ScriptActionCard(
    icon: ImageVector,
    label: Int,
    first: Boolean,
    last: Boolean,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tint = when {
        !enabled -> colors.onSurface.copy(alpha = 0.38f)
        destructive -> colors.error
        else -> colors.onSurface
    }
    val iconTint = when {
        !enabled -> colors.onSurface.copy(alpha = 0.38f)
        destructive -> colors.error
        else -> colors.onSurfaceVariant
    }
    SettingsItemCard(
        first = first,
        last = last,
        enabled = enabled,
        onClick = onClick,
    ) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(icon, contentDescription = null, tint = iconTint) },
            content = { Text(stringResource(label), color = tint) },
        )
    }
}
