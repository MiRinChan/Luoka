package io.github.libreluoka.naruru.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.scripts.ScriptInputEdit
import io.github.libreluoka.naruru.scripts.assetSampleSize
import io.github.libreluoka.naruru.scripts.ScriptUiNode as Node
import io.github.libreluoka.naruru.scripts.ScriptUiSessionState
import io.github.libreluoka.naruru.ui.components.CodeBlock
import io.github.libreluoka.naruru.ui.components.CopyButton
import io.github.libreluoka.naruru.ui.components.LuokaCard
import io.github.libreluoka.naruru.ui.components.LuokaSwitch
import io.github.libreluoka.naruru.ui.components.SectionTitle
import io.github.libreluoka.naruru.ui.components.ShapeBadge
import io.github.libreluoka.naruru.ui.components.StatusBanner
import io.github.libreluoka.naruru.ui.theme.*
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScriptUiBar(
    ui: ScriptUiSessionState,
    actions: NaruruActions,
    back: () -> Unit,
    topInsets: WindowInsets,
    scrollBehavior: TopAppBarScrollBehavior? = null,
) {
    TopAppBar(
        windowInsets = topInsets,
        navigationIcon = {
            IconButton(onClick = back) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back))
            }
        },
        title = {
            Text(ui.scriptName, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        actions = {
            IconButton(onClick = { actions.setLogSheetVisible(true) }) {
                Icon(Icons.Outlined.Terminal, stringResource(R.string.logs_title))
            }
            IconButton(onClick = { actions.openScriptDetails(ui.scriptId) }) {
                Icon(Icons.Outlined.Info, stringResource(R.string.script_details))
            }
        },
        scrollBehavior = scrollBehavior,
    )
}

@Composable
internal fun ScriptUiScreen(ui: ScriptUiSessionState, state: NaruruUiState, actions: NaruruActions, padding: PaddingValues) {
    val nowMs = rememberClockMillis(active = !ui.hasCustomUi)
    val recentLogs = remember(state.scriptLogEntries, ui.scriptId) {
        state.scriptLogEntries.asReversed().filter { it.scriptId == ui.scriptId }.take(20)
    }
    Box(Modifier.fillMaxSize().consumeWindowInsets(padding).imePadding(), Alignment.TopCenter) {
        if (ui.loading) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
            return@Box
        }
        LazyColumn(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                ui.error != null -> item {
                    StatusBanner(ui.error, isError = true)
                    Button({ actions.retryScriptUi(ui.scriptId) }, Modifier.padding(top = 12.dp).heightIn(min = 48.dp), shape = NaruruCorners.action) {
                        Text(stringResource(R.string.permission_action_retry))
                    }
                }
                ui.hasCustomUi -> itemsIndexed(
                    ui.nodes,
                    key = { index, node ->
                        when (node) {
                            is Node.Button -> "btn:${node.id}:$index"
                            is Node.Switch -> "sw:${node.id}:$index"
                            is Node.Input -> "in:${node.id}:$index"
                            is Node.ListItem -> "li:${node.id}:$index"
                            is Node.CopyButton -> "cp:${node.id}:$index"
                            else -> "${node::class.simpleName}:$index"
                        }
                    },
                ) { _, node -> Widget(node, ui, actions) }
                else -> {
                    val enabled = state.scripts.any { it.id == ui.scriptId && it.enabled }
                    item {
                        Text(stringResource(if (enabled) R.string.script_ui_enabled else R.string.script_ui_disabled),
                            style = MaterialTheme.typography.titleMedium)
                        Text(ui.scriptId, fontFamily = MonoFontFamily, fontSize = MonoSizes.small)
                    }
                    item {
                        Button({ actions.runScriptNow(ui.scriptId) }, Modifier.heightIn(min = 48.dp), enabled = enabled, shape = NaruruCorners.action) {
                            Text(stringResource(R.string.script_ui_run))
                        }
                    }
                    item { SectionTitle(stringResource(R.string.script_recent)) }
                    if (recentLogs.isEmpty()) item { Text(stringResource(R.string.script_empty)) }
                    itemsIndexed(
                        recentLogs,
                        key = { index, entry -> "${entry.timestampMs ?: 0}:$index:${entry.level}:${entry.message.hashCode()}" },
                    ) { _, entry ->
                        LogLine(entry = entry, showRelativeTime = true, nowMs = nowMs, showLevel = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun Asset(root: String, path: String, modifier: Modifier) {
    val bitmap by produceState<ImageBitmap?>(null, root, path) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                require(root.isNotBlank())
                val dir = File(root).canonicalFile
                val file = File(dir, path).canonicalFile
                require(file.path.startsWith(dir.path + File.separator) && file.length() in 1..2097152L)
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, options)
                require(options.outWidth in 1..32768 && options.outHeight in 1..32768)
                options.inSampleSize = assetSampleSize(options.outWidth, options.outHeight)
                options.inJustDecodeBounds = false
                BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()
            }.getOrNull()
        }
    }
    bitmap?.let { Image(it, null, modifier.clip(SmoothCornerShape(16.dp))) }
}

@Composable
private fun Labels(title: String, subtitle: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun scriptMaterialIcon(name: String?): ImageVector? = when (name) {
    "terminal" -> Icons.Rounded.Terminal
    "folder_open" -> Icons.Rounded.FolderOpen
    "share" -> Icons.Rounded.Share
    "copy" -> Icons.Rounded.ContentCopy
    "play" -> Icons.Rounded.PlayArrow
    "refresh" -> Icons.Rounded.Refresh
    "delete" -> Icons.Rounded.DeleteOutline
    "download" -> Icons.Rounded.Download
    "upload" -> Icons.Rounded.Upload
    "check" -> Icons.Rounded.Check
    "info" -> Icons.Rounded.Info
    "settings" -> Icons.Rounded.Settings
    else -> null
}

@Composable
private fun Widget(node: Node, ui: ScriptUiSessionState, actions: NaruruActions) {
    val colors = MaterialTheme.colorScheme
    val touch = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    fun emit(type: String, id: String, value: Any? = null) = actions.sendScriptUiEvent(ui.scriptId, type, id, value)
    when (node) {
        is Node.Card -> LuokaCard(shape = NaruruCorners.current.scriptCard) {
            Column(
                modifier = Modifier.padding(NaruruCorners.current.scriptInset),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                node.children.forEach { child -> Widget(child, ui, actions) }
            }
        }
        is Node.CardHeader -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            scriptMaterialIcon(node.icon)?.let { vector ->
                ShapeBadge(
                    icon = vector,
                    shape = if (node.icon == "terminal") LuokaShapes.terminal else LuokaShapes.script,
                    containerColor = colors.secondaryContainer,
                    contentColor = colors.primary,
                    size = 44.dp,
                    iconSize = 22.dp,
                )
            }
            Text(
                text = node.title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
        }
        is Node.Banner -> Surface(shape = NaruruCorners.current.card, color = colors.surfaceContainer) {
            Row(Modifier.fillMaxWidth().padding(20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                node.icon?.let { Asset(ui.packageDirPath, it, Modifier.size(44.dp)) }
                Labels(node.title, node.subtitle, Modifier.weight(1f))
            }
        }
        is Node.StatusBanner -> StatusBanner(
            text = node.text,
            isError = node.isError,
            title = node.title.ifBlank { null },
        )
        is Node.CodeBlock -> CodeBlock(text = node.text)
        is Node.CopyButton -> CopyButton(
            enabled = ui.running,
            label = node.label,
            onCopy = {
                actions.copyText(node.text)
                emit("click", node.id)
            },
            modifier = Modifier.fillMaxWidth(),
        )
        is Node.Image -> Column {
            Asset(ui.packageDirPath, node.src, Modifier.fillMaxWidth().height(node.heightDp.dp))
            if (node.caption.isNotBlank()) Text(node.caption, style = MaterialTheme.typography.bodySmall)
        }
        is Node.Section -> SectionTitle(node.title)
        is Node.Text -> Text(node.text, fontFamily = if (node.mono) MonoFontFamily else null,
            color = when (node.style) {
                "error" -> colors.error
                "caption", "muted" -> colors.onSurfaceVariant
                else -> colors.onSurface
            },
            style = when (node.style) {
                "title_large" -> MaterialTheme.typography.titleLarge
                "title_small" -> MaterialTheme.typography.titleSmall
                "title" -> MaterialTheme.typography.titleMedium
                "caption" -> MaterialTheme.typography.bodySmall
                else -> MaterialTheme.typography.bodyMedium
            },
            modifier = if (node.style in listOf("title_large", "title_small", "title")) {
                Modifier.semantics { heading() }
            } else {
                Modifier
            })
        is Node.Switch -> {
            val enabled = node.enabled && ui.running
            Row(touch.toggleable(node.checked, enabled, Role.Switch) { emit("change", node.id, it) },
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Labels(node.title, node.subtitle, Modifier.weight(1f))
                LuokaSwitch(node.checked, null, enabled = enabled)
            }
        }
        is Node.Button -> {
            val click = { emit("click", node.id) }
            val shape = NaruruCorners.action
            val enabled = node.enabled && ui.running
            val icon = scriptMaterialIcon(node.icon)
            val contentPadding = if (icon != null) ButtonDefaults.ButtonWithIconContentPadding else ButtonDefaults.ContentPadding
            val buttonContent: @Composable RowScope.() -> Unit = {
                if (icon != null) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                }
                Text(node.label)
            }
            if (node.primary || node.destructive) {
                Button(
                    onClick = click,
                    modifier = touch,
                    enabled = enabled,
                    shape = shape,
                    contentPadding = contentPadding,
                    colors = if (node.destructive) {
                        ButtonDefaults.buttonColors(colors.error, colors.onError)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    content = buttonContent,
                )
            } else {
                FilledTonalButton(
                    onClick = click,
                    modifier = touch,
                    enabled = enabled,
                    shape = shape,
                    contentPadding = contentPadding,
                    content = buttonContent,
                )
            }
        }
        is Node.Row -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
            val columns = ((maxWidth.value + 10) / (130f * fontScale)).toInt().coerceAtLeast(1)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                node.children.chunked(columns).forEach { group ->
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                        group.forEach { Box(Modifier.weight(1f)) { Widget(it, ui, actions) } }
                    }
                }
            }
        }
        is Node.ListItem -> Row(
            if (node.clickable) touch.clickable(enabled = ui.running, role = Role.Button) { emit("click", node.id) } else touch,
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Labels(node.title, node.subtitle, Modifier.weight(1f))
            if (node.trailing.isNotEmpty()) Text(node.trailing, Modifier.weight(0.7f), color = colors.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.End)
            if (node.clickable) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
        }
        is Node.Link -> Row(touch.clickable(role = Role.Button) { actions.openUrl(node.url) }, verticalAlignment = Alignment.CenterVertically) {
            Text(node.label, Modifier.weight(1f), color = colors.primary)
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, tint = colors.primary)
        }
        is Node.Input -> {
            var text by rememberSaveable(ui.scriptId, node.id) { mutableStateOf(node.value) }
            val delivered = ui.inputRevisions[node.id] ?: 0L
            var revision by rememberSaveable(ui.scriptId, node.id) { mutableLongStateOf(delivered) }
            LaunchedEffect(node.value) {
                if (delivered >= revision) text = node.value
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, {
                    text = it.take(4096)
                    revision++
                    emit("change", node.id, ScriptInputEdit(revision, text))
                }, Modifier.fillMaxWidth(), enabled = ui.running, label = { Text(node.label) },
                    shape = NaruruCorners.field, placeholder = { Text(node.placeholder) })
                node.submitLabel?.let {
                    FilledTonalButton({ emit("submit", node.id, text) }, touch, enabled = ui.running, shape = NaruruCorners.action) { Text(it) }
                }
            }
        }
        Node.Divider -> HorizontalDivider(thickness = androidx.compose.ui.unit.Dp.Hairline)
        is Node.Output -> Surface(Modifier.fillMaxWidth(), shape = NaruruCorners.innerCard, color = colors.surfaceContainerLow) {
            SelectionContainer {
                Text(node.lines.joinToString("\n"), Modifier.padding(16.dp), fontFamily = MonoFontFamily,
                    fontSize = MonoSizes.small, lineHeight = MonoSizes.line)
            }
        }
    }
}
