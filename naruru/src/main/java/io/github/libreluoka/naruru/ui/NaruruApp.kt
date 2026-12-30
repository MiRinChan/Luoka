@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.libreluoka.naruru.ui

import android.view.MotionEvent
import android.view.Window
import android.widget.Toast
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.waterfall
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.libreluoka.naruru.ApiCompat
import io.github.libreluoka.naruru.PermissionTouchGuard
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.libreluoka.naruru.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.github.libreluoka.naruru.ui.components.settingsCanvasColor
import io.github.libreluoka.naruru.ui.theme.NaruruCorners
import io.github.libreluoka.naruru.ui.theme.SmoothCornerShape
import io.github.libreluoka.naruru.ui.theme.NaruruTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal val BarInsets: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.waterfall)

/** Root composable: Material 3 theme, single-stack navigation, dialogs, and diagnostics sheet. */
@Composable
fun NaruruApp(
    state: NaruruUiState,
    actions: NaruruActions,
    initialRoute: NavRoute = NavRoute.Home,
    followStartupConnection: Boolean = false,
    barInsets: WindowInsets = BarInsets,
    initialDetailId: String? = null,
) {
    NaruruTheme(themeMode = state.settings.themeMode, dynamicColor = state.settings.dynamicColor) {
        var route by rememberSaveable {
            mutableStateOf(if (initialRoute == NavRoute.Apps) NavRoute.Home else initialRoute)
        }
        var detailId by rememberSaveable { mutableStateOf(initialDetailId) }
        var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
        val scriptActions = remember(actions) {
            object : NaruruActions by actions {
                override fun openScriptDetails(scriptId: String) {
                    actions.closeScriptUi()
                    detailId = scriptId
                    route = NavRoute.ScriptDetail
                }

                override fun deleteScript(scriptId: String) {
                    deleteId = scriptId
                }

                override fun openStartupDetails() {
                    route = NavRoute.StartupDetails
                }

                override fun openAdbTcpDetails() {
                    route = NavRoute.AdbTcpDetails
                }
            }
        }
        val pager = rememberPagerState(initialPage = if (initialRoute == NavRoute.Apps) 1 else 0) { 2 }
        val pageProgress = remember(pager) {
            { (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, 1f) }
        }
        val density = LocalDensity.current
        val enterDistance = with(density) { 96.dp.roundToPx() }
        var headerHeight by remember { mutableStateOf(60.dp) }
        val scope = rememberCoroutineScope()
        val snap = remember { spring<Float>(dampingRatio = 0.92f, stiffness = 380f) }
        val showPage: (Int) -> Unit = { page ->
            scope.launch { pager.animateScrollToPage(page, animationSpec = snap) }
        }
        // A late Binder can arrive after the splash deadline. User input cancels this effect.
        if (followStartupConnection) {
            val connected by rememberUpdatedState(state.server.connected)
            LaunchedEffect(Unit) {
                val ready = withTimeoutOrNull(5500L) { snapshotFlow { connected }.first { it } }
                if (ready == true && route == NavRoute.Home && !pager.isScrollInProgress) {
                    pager.animateScrollToPage(1, animationSpec = snap)
                }
            }
        }
        val goHome: () -> Unit = {
            if (route == NavRoute.ScriptUi) actions.closeScriptUi()
            if (route == NavRoute.Home) showPage(0) else route = backDestination(route)
        }
        var method by rememberSaveable { mutableStateOf<StartMethod?>(null) }
        var showStopDialog by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(state.server.connected) {
            if (state.server.connected) {
                method = null
            } else {
                showStopDialog = false
            }
        }

        LaunchedEffect(state.activeScriptUi?.scriptId, route) {
            if (state.activeScriptUi != null) {
                method = null
                route = NavRoute.ScriptUi
            } else if (route == NavRoute.ScriptUi) route = NavRoute.Home
        }
        val screen = method ?: route
        val back: () -> Unit = { if (method != null) method = null else goHome() }
        PagerBackHandler(pager, enabled = screen == NavRoute.Home && !state.showLogSheet)
        val corners = NaruruCorners.current.page
        val pages = backTransition(
            screen, parentOf = ::backDestination,
            enabled = screen != NavRoute.Home && !state.showLogSheet,
            onBack = back,
        )
        val logs = backTransition(
            state.showLogSheet, parentOf = { false },
            enabled = state.showLogSheet,
        ) {
            actions.setLogSheetVisible(false)
        }
        val pageStates = rememberSaveableStateHolder()
        val barColor = MaterialTheme.colorScheme.surfaceContainer
        val surface = MaterialTheme.colorScheme.surface
        val safeInsets = barInsets.union(NaruruCorners.current.safeInsets)
        val top = safeInsets.asPaddingValues().calculateTopPadding()
        val bottom = safeInsets.asPaddingValues().calculateBottomPadding()
        val topInsets = safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
        val sideInsets = safeInsets.only(WindowInsetsSides.Horizontal)
        var clearFiles by rememberSaveable { mutableStateOf(false) }
        // Only the residual drag from a child list crosses a page boundary.
        // Direct drags on the brand bar stay with the pager at full speed.
        val resistance = remember(pager, density) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (source != NestedScrollSource.UserInput || pageProgress() !in 0.0001f..0.9999f) return Offset.Zero
                    val moved = -pager.dispatchRawDelta(-available.y * .58f)
                    return Offset(0f, moved / .58f)
                }

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (source != NestedScrollSource.UserInput) return Offset(0f, available.y)
                    return Offset(0f, available.y * .42f)
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    val fraction = pageProgress()
                    if (fraction <= .0001f || fraction >= .9999f) return Velocity.Zero
                    val target = when {
                        available.y < -density.density * 750 -> 1
                        available.y > density.density * 750 -> 0
                        fraction > .5f -> 1
                        else -> 0
                    }
                    showPage(target)
                    return Velocity(0f, available.y)
                }
            }
        }
        // Never expose the platform window between two animated surfaces.
        Box(Modifier.fillMaxSize().drawBehind {
            val dim = maxOf(pages.scrim(), logs.scrim())
            drawRect(lerp(surface, Color.Black, dim))
        }) {
            pages.transition.AnimatedContent(
                modifier = logs.layer(false, corners),
                transitionSpec = {
                    val returning = targetState == backDestination(initialState)
                    val transform = if (returning) {
                        EnterTransition.None togetherWith pages.exit()
                    } else {
                        pageEnter(enterDistance) togetherWith ExitTransition.KeepUntilTransitionsFinished
                    }
                    transform.apply {
                        targetContentZIndex = when (targetState) {
                            NavRoute.Home -> 0f
                            NavRoute.StartupDetails, NavRoute.AdbTcpDetails -> 2f
                            else -> 1f
                        }
                    }
                },
            ) { target ->
                pageStates.SaveableStateProvider(target) {
                    // Keep parent scroll positions, but never reuse a script's input in another session.
                    if (target != NavRoute.Home && target != NavRoute.Settings) {
                        DisposableEffect(target) { onDispose { pageStates.removeState(target) } }
                    }
                    // Closing a session clears the live model before the exit animation finishes.
                    val scriptUi = if (target == NavRoute.ScriptUi) {
                        var lastFrame by remember { mutableStateOf(state.activeScriptUi) }
                        state.activeScriptUi?.also { SideEffect { lastFrame = it } } ?: lastFrame
                    } else null
                    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
                    val title = when (target) {
                        is StartMethod -> target.title
                        NavRoute.ScriptDetail -> R.string.script_details
                        NavRoute.Settings -> R.string.settings_title
                        NavRoute.StartupDetails -> R.string.settings_startup_details
                        NavRoute.AdbTcpDetails -> R.string.settings_adb_tcp
                        else -> null
                    }
                    val useSettingsCanvas = target == NavRoute.ScriptDetail ||
                        target == NavRoute.Settings ||
                        target == NavRoute.StartupDetails ||
                        target == NavRoute.AdbTcpDetails
                    val scaffoldBg = if (useSettingsCanvas) settingsCanvasColor() else MaterialTheme.colorScheme.surface
                    val hasTopBar = title != null || target == NavRoute.ScriptUi
                    Scaffold(
                        modifier = pages.layer(target, corners).fillMaxSize().then(
                            if (hasTopBar) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection) else Modifier,
                        ),
                        topBar = {
                            if (target == NavRoute.ScriptUi) {
                                scriptUi?.let { ScriptUiBar(it, scriptActions, goHome, topInsets, scrollBehavior) }
                            } else if (title != null) {
                                TopAppBar(
                                    windowInsets = topInsets,
                                    title = { Text(stringResource(title)) },
                                    navigationIcon = {
                                        IconButton(onClick = back) {
                                            Icon(
                                                Icons.AutoMirrored.Rounded.ArrowBack,
                                                contentDescription = stringResource(R.string.action_back),
                                            )
                                        }
                                    },
                                    colors = TopAppBarDefaults.topAppBarColors(
                                        containerColor = scaffoldBg,
                                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ),
                                    scrollBehavior = scrollBehavior,
                                )
                            }
                        },
                        containerColor = scaffoldBg,
                        contentWindowInsets = if (!hasTopBar) WindowInsets(0, 0, 0, 0) else safeInsets.only(WindowInsetsSides.Vertical),
                    ) { contentPadding ->
                        // Draw bar backgrounds edge to edge. Only their contents avoid side cutouts.
                        Box(if (hasTopBar) Modifier.windowInsetsPadding(sideInsets) else Modifier) {
                            when (target) {
                                is StartMethod -> StartGuide(
                                    method = target, state = state, actions = actions, contentPadding = contentPadding,
                                )
                                NavRoute.Home, NavRoute.Apps -> VerticalPager(
                                    state = pager,
                                    pageSpacing = -(headerHeight + top + bottom),
                                    pageNestedScrollConnection = resistance,
                                    modifier = Modifier.fillMaxSize()
                                        .drawWithContent {
                                            drawContent()
                                            val progress = pageProgress()
                                            drawRect(lerp(surface, barColor, progress), size = Size(size.width, top.toPx()))
                                            val barHeight = bottom.toPx()
                                            if (barHeight > 0f && progress < 1f) {
                                                drawRect(barColor, topLeft = Offset(0f, size.height - barHeight),
                                                    size = Size(size.width, barHeight),
                                                    alpha = (1f - progress * size.height / barHeight).coerceIn(0f, 1f))
                                            }
                                        },
                                    flingBehavior = PagerDefaults.flingBehavior(
                                        state = pager,
                                        snapAnimationSpec = snap,
                                        snapPositionalThreshold = 0.32f,
                                    ),
                                ) { page ->
                                    if (page == 0) {
                                        HomeScreen(
                                            state = state,
                                            actions = actions,
                                            active = pager.settledPage == 0,
                                            onSelect = { method = it },
                                            onStop = { clearFiles = false; showStopDialog = true },
                                            modifier = Modifier.windowInsetsPadding(sideInsets)
                                                .padding(top = top, bottom = headerHeight + bottom),
                                        )
                                    } else {
                                        Column(Modifier.fillMaxSize().padding(top = top)) {
                                            AppsHeader(
                                                state = state,
                                                sideInsets = sideInsets,
                                                progress = pageProgress,
                                                showingApps = pager.currentPage == 1,
                                                onOpenSettings = { route = NavRoute.Settings },
                                                onClick = { showPage(1 - pager.currentPage) },
                                                modifier = Modifier.onSizeChanged { size ->
                                                    headerHeight = with(density) { size.height.toDp() }
                                                },
                                            )
                                            AppsScreen(
                                                state = state,
                                                actions = scriptActions,
                                                contentPadding = PaddingValues(bottom = bottom),
                                                fadeHeight = headerHeight * 1.5f,
                                                modifier = Modifier.weight(1f).windowInsetsPadding(sideInsets),
                                            )
                                        }
                                    }
                                }
                                NavRoute.ScriptUi -> scriptUi?.let {
                                    ScriptUiScreen(it, state, scriptActions, contentPadding)
                                }
                                NavRoute.ScriptDetail -> state.scripts.find { it.id == detailId }?.let {
                                    ScriptDetailScreen(it, state.scriptLogEntries, scriptActions, contentPadding)
                                }
                                NavRoute.Settings -> SettingsScreen(
                                    state = state,
                                    actions = scriptActions,
                                    onRequestStopServer = { clearFiles = it; showStopDialog = true },
                                    contentPadding = contentPadding,
                                )
                                NavRoute.StartupDetails -> StartupDetailsScreen(
                                    state = state,
                                    actions = scriptActions,
                                    contentPadding = contentPadding,
                                )
                                NavRoute.AdbTcpDetails -> AdbTcpDetailsScreen(
                                    state = state,
                                    actions = scriptActions,
                                    contentPadding = contentPadding,
                                )
                            }
                        }
                    }
                }
            }

            state.pendingScriptImport?.let { ScriptImportDialog(it, actions) }
            state.scripts.find { it.id == deleteId }?.let { script ->
                ConfirmationDialog(
                    clear = true,
                    deleteName = script.name,
                    onConfirm = {
                        deleteId = null
                        if (route == NavRoute.ScriptDetail) goHome()
                        actions.deleteScript(script.id)
                    },
                    onDismiss = { deleteId = null },
                )
            }
            if (showStopDialog) {
                ConfirmationDialog(
                    clear = clearFiles,
                    onConfirm = {
                        showStopDialog = false
                        actions.stopServer(clearFiles)
                    },
                    onDismiss = { showStopDialog = false },
                )
            }
            logs.transition.AnimatedVisibility(
                visible = { it },
                enter = pageEnter(enterDistance),
                exit = logs.exit(),
                modifier = Modifier.zIndex(1f),
            ) {
                DiagnosticsSheet(
                    modifier = logs.layer(true, corners),
                    state = state,
                    onCopy = actions::copyText,
                    onOpenScript = actions::openScript,
                    onDismiss = { actions.setLogSheetVisible(false) },
                )
            }
        }
    }
}

@Composable
private fun ConfirmationDialog(
    clear: Boolean,
    deleteName: String? = null,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val actionShape = SmoothCornerShape(12.dp)
    val actionPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.padding(horizontal = 12.dp),
        shape = NaruruCorners.current.prompt,
        containerColor = colors.surfaceContainerHigh,
        title = {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            DisposableEffect(window) {
                val previousDim = window?.attributes?.dimAmount
                window?.setDimAmount(0.32f)
                onDispose { if (previousDim != null) window.setDimAmount(previousDim) }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(if (deleteName != null) Icons.Rounded.DeleteOutline else Icons.Rounded.PowerSettingsNew, contentDescription = null, tint = colors.onSurfaceVariant)
                Text(
                    if (deleteName != null) stringResource(R.string.script_delete_title, deleteName)
                    else stringResource(if (clear) R.string.clear_confirm else R.string.settings_stop_confirm_title),
                    style = typography.titleLarge.copy(
                        fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Normal,
                    ),
                )
            }
        },
        text = {
            Text(
                if (deleteName != null) stringResource(R.string.script_delete_body)
                else stringResource(if (clear) R.string.clear_warning else R.string.settings_stop_confirm_body),
                style = typography.bodyLarge.copy(lineBreak = LineBreak.Heading),
                color = colors.onSurfaceVariant,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.widthIn(min = 80.dp),
                shape = actionShape,
                contentPadding = actionPadding,
                colors = if (clear) ButtonDefaults.buttonColors(
                    containerColor = colors.error,
                    contentColor = colors.onError,
                ) else ButtonDefaults.buttonColors(),
            ) {
                Text(stringResource(when {
                    deleteName != null -> R.string.item_delete
                    clear -> R.string.clear_stop
                    else -> R.string.settings_stop_confirm
                }))
            }
        },
        dismissButton = {
            FilledTonalButton(
                onClick = onDismiss,
                modifier = Modifier.widthIn(min = 80.dp),
                shape = actionShape,
                contentPadding = actionPadding,
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
private fun ScriptImportDialog(pending: PendingScriptImport, actions: NaruruActions) {
    Dialog(
        onDismissRequest = actions::cancelScriptImport,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return@Dialog
        DisposableEffect(window) {
            ApiCompat.setHideOverlayWindows(window, true)
            window.setDimAmount(0.32f)
            val original = window.callback
            val guard = PermissionTouchGuard()
            window.callback = object : Window.Callback by original {
                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    when (guard.check(event.actionMasked, event.flags)) {
                        PermissionTouchGuard.Result.Pass -> return original.dispatchTouchEvent(event)
                        PermissionTouchGuard.Result.Block -> {
                            val cancel = MotionEvent.obtain(event)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            original.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            Toast.makeText(window.context, R.string.permission_obscured, Toast.LENGTH_SHORT).show()
                        }
                        PermissionTouchGuard.Result.Ignore -> Unit
                    }
                    return true
                }
            }
            onDispose { window.callback = original }
        }
        Box(
            Modifier.fillMaxSize().safeDrawingPadding()
                .windowInsetsPadding(NaruruCorners.current.safeInsets)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            PermissionDialogCard(
                state = PermissionDialogUiState(
                    packageName = pending.id, appLabel = pending.name, userId = 0, icon = pending.icon,
                    phase = pending.phase, mode = PermissionPromptMode.ScriptImport,
                    isUpdate = pending.isUpdate,
                    existingVersion = pending.existingVersion,
                    incomingVersion = pending.incomingVersion,
                    addedTriggers = pending.addedTriggers,
                ),
                onAllow = actions::confirmScriptImport,
                onDeny = actions::cancelScriptImport,
                onRetry = actions::confirmScriptImport,
                onCancel = actions::cancelScriptImport,
            )
        }
    }
}
