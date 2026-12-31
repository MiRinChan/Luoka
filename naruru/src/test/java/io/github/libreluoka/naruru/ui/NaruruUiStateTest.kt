package io.github.libreluoka.naruru.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NaruruUiStateTest {

    @Test
    fun previewAndBackUseTheSameParent() {
        assertEquals(NavRoute.Settings, backDestination(NavRoute.StartupDetails))
        assertEquals(NavRoute.Settings, backDestination(NavRoute.AdbTcpDetails))
        for (screen in StartMethod.entries + listOf(NavRoute.Settings, NavRoute.ScriptDetail, NavRoute.ScriptUi)) {
            assertEquals(NavRoute.Home, backDestination(screen))
        }
    }

    @Test
    fun backPreviewAndCommitUseSeparateCurves() {
        assertEquals(.85f, BackTiming.minScale, .0001f)
        assertTrue(BackTiming.gesture.transform(.4f) > .75f)
        assertEquals(.4f, BackTiming.emphasized(.166666f), .0001f)
        assertEquals(.5f, BackTiming.fraction(.5f), .0001f)
        assertEquals(450, BackTiming.duration)
    }

    @Test
    fun homePagerPositionStaysContinuousWhenCurrentPageChanges() {
        assertEquals(.49f, homePagerPosition(0, .49f), .0001f)
        assertEquals(.51f, homePagerPosition(1, -.49f), .0001f)
        assertEquals(0f, homePagerPosition(0, -.2f), .0001f)
        assertEquals(1f, homePagerPosition(1, .2f), .0001f)
    }

    @Test
    fun appsHeaderStopsAboveBottomInset() {
        val viewport = 800.dp
        val topInset = 30.dp
        val headerHeight = 60.dp
        for (bottom in listOf(0.dp, 24.dp, 48.dp)) {
            val travel = viewport + homePagerSpacing(headerHeight, topInset, bottom)
            assertEquals(viewport - bottom, topInset + travel + headerHeight)
        }
    }

    @Test
    fun homeDockFillSpreadsBeforeArrivalAndRetracesOnReversal() {
        val gaps = listOf(500, 200, 100, 0, 100, 200)
        assertEquals(listOf(0f, 0f, 36f, 48f, 36f, 0f), gaps.map { homeDockReach(48f, it, 1000) })
        val firstPixel = 48f + 1 - homeDockReach(48f, 1, 1000)
        assertTrue(firstPixel >= 1f)
    }

    @Test
    fun flingAddsScaleWithoutChangingDurationOrOvershooting() {
        fun scale(t: Float, speed: Float) = BackTiming.flingScale(t, .6f, speed)
        assertEquals(1f, scale(.15f, 0f), .0001f)
        assertTrue(scale(.15f, 9f) < scale(.15f, 2f))
        assertEquals(scale(.15f, 40f), scale(.15f, 200f), .0001f)
        assertTrue(BackTiming.flingScale(.15f, .05f, 0f) < 1f)
        assertTrue((0..100).all { scale(it / 100f, 12f) in 0f..1f })
        assertEquals(1f, scale(1f, 12f), .0001f)
    }

    @Test
    fun unknownPreferenceDefaultsToWireless() {
        assertEquals(StartMethod.Wireless, StartMethod.stored(-1))
    }

    @Test
    fun rememberOnlyConfirmedLaunchMethod() {
        val root = ServerStatusState(connected = true, uid = 0)
        assertEquals(StartMethod.Root, root.preferredMethod(StartMethod.Wireless))
        assertEquals(StartMethod.Root, ServerStatusState().preferredMethod(StartMethod.Root))
        val computer = root.copy(uid = 2000, diagnostics = "server pid=1 launch=computer clients=0")
        assertEquals(StartMethod.Computer, computer.preferredMethod(StartMethod.Root))
        assertEquals(StartMethod.Wireless, computer.copy(diagnostics = "server launch=wireless clients=1")
            .preferredMethod(StartMethod.Computer))
    }

    @Test
    fun serverModeDerivedFromUid() {
        assertEquals(ServerMode.Root, ServerStatusState(connected = true, uid = 0).mode)
        assertEquals(ServerMode.Shell, ServerStatusState(connected = true, uid = 2000).mode)
        assertEquals(ServerMode.Other, ServerStatusState(connected = true, uid = 1000).mode)
        assertEquals(
            42L,
            ServerStatusState(diagnostics = "server pid=1 uid=0 mode=root build=42 launch=root").buildCode,
        )
        assertEquals(-1L, ServerStatusState(diagnostics = "server pid=1 uid=0").buildCode)
    }

    @Test
    fun appCountsReflectAllGrantStates() {
        val allowed = AuthorizedAppItem(
            key = "0:10231:io.example.alpha:aa:0",
            packageName = "io.example.alpha",
            label = "Alpha Terminal",
            uid = 10231,
            userId = 0,
            mode = GrantMode.Shell,
            rawMode = 0,
            signingDigest = "aa",
            grant = GrantState.Allowed,
        )
        val denied = allowed.copy(
            key = "10:1010400:io.example.beta:bb:1",
            packageName = "io.example.beta",
            label = "Beta Cleaner",
            uid = 1010400,
            userId = 10,
            mode = GrantMode.Root,
            rawMode = 1,
            grant = GrantState.Denied,
        )
        val undecided = allowed.copy(
            key = "0:10555:io.example.gamma:cc:0",
            packageName = "io.example.gamma",
            label = "Gamma Backup",
            uid = 10555,
            grant = GrantState.Undecided,
        )

        val state = NaruruUiState(apps = listOf(allowed, denied, undecided))
        assertEquals(4, state.copy(scripts = listOf(ScriptItem("test", "Test"))).totalItemCount)
        assertEquals(1, state.allowedCount)
        assertEquals(1, state.deniedCount)
        assertEquals(1, state.undecidedCount)
    }

    @Test
    fun wirelessAndCombinedLogBehavePredictably() {
        assertTrue(WirelessAdbState(status = "Pairing failed: timeout").statusIsError)
        assertFalse(WirelessAdbState(status = "Discovered Wireless debugging service").statusIsError)

        val empty = NaruruUiState()
        assertFalse(empty.hasLogs)
        assertEquals("", empty.combinedLog())

        val populated = NaruruUiState(
            startupLog = "Root shell OK\n",
            server = ServerStatusState(diagnostics = "server running; pid=4242\n"),
        )
        assertTrue(populated.hasLogs)
        val combined = populated.combinedLog()
        assertTrue(combined.contains("--- startup log ---\nRoot shell OK"))
        assertTrue(combined.contains("--- server diagnostics ---\nserver running; pid=4242"))
    }

    @Test
    fun discoverySuppressesOnlyTheAlreadyDisplayedDevice() {
        val same = WirelessAdbState(
            status = "Discovered Wireless debugging service adb-failed-device",
            pairedGuid = "adb-failed-device",
        )
        assertFalse(same.statusIsError)
        assertTrue(same.repeatsPairedDevice)
        assertFalse(same.copy(pairedGuid = "adb-another").repeatsPairedDevice)
        val waiting = same.copy(status = "Paired with device adb-failed-device; waiting for its connect service")
        assertEquals(WirelessStatus.Waiting, waiting.statusKind)
        assertFalse(waiting.repeatsPairedDevice)
    }

    @Test
    fun discoveryAndPermissionErrorsRemainVisibleAfterLocalization() {
        assertTrue(WirelessAdbState(status = "Wireless debugging discovery could not start (3)").statusIsError)
        assertTrue(WirelessAdbState(status = "Local network permission denied; enter endpoints manually").statusIsError)
        assertTrue(WirelessAdbState(status = "Cannot start background pairing: unavailable").statusIsError)
        assertFalse(WirelessAdbState(status = "Discovering Wireless debugging pairing and connect services…").statusIsError)
    }

    @Test
    fun rawPairingFailureRemainsAvailableInDiagnostics() {
        val failure = "Pairing failed: timeout"
        val state = NaruruUiState(wireless = WirelessAdbState(status = failure))
        assertTrue(state.hasLogs)
        assertTrue(state.combinedLog().contains(failure))
        assertFalse(state.copy(wireless = WirelessAdbState(status = "Paired with device abc")).hasLogs)
    }

    @Test
    fun pairingDependsOnNotificationAndCurrentService() {
        val waiting = WirelessAdbState(notificationActive = true)
        assertEquals(PairingStage.Searching, waiting.pairingStage)
        val found = waiting.copy(pairingEndpoint = "127.0.0.1:35001")
        assertEquals(PairingStage.Found, found.pairingStage)
        assertEquals(PairingStage.Notifications, found.copy(notificationsEnabled = false).pairingStage)
        assertEquals(PairingStage.Retry, found.copy(notificationActive = false).pairingStage)
        assertEquals(PairingStage.Busy, found.copy(busy = true).pairingStage)
        val paired = WirelessAdbState(pairedGuid = "adb-test", status = "Paired with device adb-test")
        assertEquals(PairingStage.Paired, paired.pairingStage)
        assertTrue(paired.isPaired)
        assertFalse(paired.canStart)
        assertTrue(paired.copy(connectEndpoint = "127.0.0.1:35002").canStart)
        assertFalse(found.copy(connectEndpoint = "127.0.0.1:35002").canStart)
    }

    @Test
    fun homeShowsOnlyCurrentProgressAndFailures() {
        val completed = WirelessAdbState(status = "Wireless start command completed successfully")
        assertFalse(completed.showProgressOrError)
        assertFalse(completed.copy(status = "Paired with device abc").showProgressOrError)
        assertTrue(completed.copy(status = "Wireless start failed: timeout").showProgressOrError)
        assertTrue(completed.copy(status = "Looking for paired device", busy = true).showProgressOrError)
    }

    @Test
    fun serverIdentityRemainsInDiagnostics() {
        val state = NaruruUiState(server = ServerStatusState(
            connected = true, uid = 2000, seLinuxContext = "u:r:shell:s0",
        ))
        assertTrue(state.hasLogs)
        assertTrue(state.combinedLog().contains("UID: 2000"))
        assertTrue(state.combinedLog().contains("SELinux: u:r:shell:s0"))
    }

    @Test
    fun logGroupsDuplicatesWithoutLosingRawResults() {
        val first = parseServiceLine("1700000000000 LibreLuokaHybrid: delivery")
        val last = parseServiceLine("1700000001000 LibreLuokaHybrid: delivery")
        val items = listOf(first, LogEntry("APPS", "allowed=3 denied=2"), LogEntry("ADB", "Pairing failed"), last)
        assertEquals(listOf(LogGroup(0, 2), LogGroup(2, 3), LogGroup(3, 4)),
            listOf(first, last, items[2], first).groups())
        assertEquals("delivery", first.message)
        assertTrue(last.time != first.time)
        assertEquals(2, items.matching("DELIVERY", false).size)
        assertEquals(listOf(items[2]), items.matching("", true))
        assertEquals("", parseServiceLine("LibreLuokaHybrid: legacy").time)
    }

    @Test
    fun logsMergeByEpochWithStableTiesAndLegacyLinesFirst() {
        val state = NaruruUiState(
            previousDiagnostics = "0000000002000 server\nlegacy",
            scriptLogEntries = listOf(
                LogEntry("Script", "early", timestampMs = 1000),
                LogEntry("Script", "old"),
                LogEntry("Script", "tie", timestampMs = 2000),
            ),
        )
        assertEquals(listOf("tie", "server", "early", "old", "legacy"),
            state.logEntries().asReversed().map { it.message })
    }

    @Test
    fun scriptLogsKeepExplicitLevelsAndMetadata() {
        val notice = LogEntry("Focus", "failed", "13:05", LogLevel.Notify, "dev.focus")
        val error = LogEntry("SERVER", "failed")
        val warn = LogEntry("ADB", "Retrying wireless discovery")
        val info = LogEntry("APPS", "denied=1")
        assertTrue(notice.isNotify)
        assertFalse(notice.error)
        assertEquals(LogLevel.Error, error.level)
        assertEquals(LogLevel.Warn, warn.level)
        assertEquals(LogLevel.Info, info.level)
        assertEquals(LogLevel.Info, LogEntry("STATS", "timeout").level)
        val entries = listOf(info, warn, error, notice)
        val state = NaruruUiState(scriptLogEntries = entries)
        assertTrue(state.hasLogs)
        assertEquals(entries, state.logEntries())
        assertEquals(listOf(notice), entries.matching("", LogFilterLevel.Notify))
        assertEquals(listOf(warn, error, notice), entries.matching("", LogFilterLevel.WarnAndAbove))
        assertEquals(entries, entries.matching("", LogFilterLevel.All))
        assertEquals(listOf(notice), entries.matching("focus", LogFilterLevel.WarnAndAbove))
        assertEquals(listOf(error), entries.matching("", errorsOnly = true))
    }

    @Test
    fun repeatedMessagesStaySeparateAcrossLevelsAndScripts() {
        val entry = LogEntry("Focus", "ready", level = LogLevel.Notify, scriptId = "a")
        val entries = listOf(entry, entry.copy(time = "12:00"), entry.copy(scriptId = "b"),
            entry.copy(scriptId = "b", level = LogLevel.Info))
        assertEquals(listOf(LogGroup(0, 2), LogGroup(2, 3), LogGroup(3, 4)), entries.groups())
    }

    @Test
    fun permissionDialogDefaultsToAppAccess() {
        val prompt = PermissionDialogUiState("dev.focus", "Focus", 0)
        assertEquals(PermissionPromptMode.AppAccess, prompt.mode)
        assertEquals(PermissionPromptMode.ScriptImport, prompt.copy(mode = PermissionPromptMode.ScriptImport).mode)
    }

    @Test
    fun relativeTimeCoversJustNowMinutesHoursAndDays() {
        val now = 1_800_000_000_000L
        assertEquals(RelativeTimeLabel.JustNow, relativeTimeFor(now + 5_000L, now))
        assertEquals(RelativeTimeLabel.JustNow, relativeTimeFor(now - 59_000L, now))
        assertEquals(RelativeTimeLabel.MinutesAgo(1), relativeTimeFor(now - 60_000L, now))
        assertEquals(RelativeTimeLabel.MinutesAgo(42), relativeTimeFor(now - 42 * 60_000L, now))
        assertEquals(RelativeTimeLabel.HoursAgo(3), relativeTimeFor(now - 3 * 3_600_000L, now))
        assertEquals(RelativeTimeLabel.DaysAgo(2), relativeTimeFor(now - 2 * 86_400_000L, now))
    }

    @Test
    fun formattedLogIncludesLevelForSearchAndCopy() {
        val info = LogEntry("START", "Root shell OK", "09:41:00.000", LogLevel.Info)
        val warn = LogEntry("ADB", "Retrying discovery", "09:41:00.500", LogLevel.Warn)
        val err = LogEntry("SERVER", "Connection failed", "09:41:01.000", LogLevel.Error)
        val notify = LogEntry("Pixel IMS", "IMS registered", "09:41:03.025", LogLevel.Notify, "dev.example.ims")
        assertTrue(info.formatted().contains("INFO"))
        assertTrue(warn.formatted().contains("WARN"))
        assertTrue(err.formatted().contains("ERROR"))
        assertTrue(notify.formatted().contains("NOTIFY"))
    }
}
