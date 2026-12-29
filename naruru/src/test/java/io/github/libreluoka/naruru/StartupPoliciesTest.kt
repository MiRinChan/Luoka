package io.github.libreluoka.naruru

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupPoliciesTest {
    private fun baseContext() = BootStartContext(
        enabled = true,
        isPrimaryUser = true,
        isUserUnlocked = true,
        isLockedBootBroadcast = false,
        serverRunning = false,
        lastStartMethod = LastStartMethod.Root,
        currentBootId = "boot:10",
        lastAttemptedBootId = "boot:9",
        adbTcpEnabled = false,
        currentAdbTcpPort = -1,
        tvTcpPort = 5555,
        isTvDevice = false,
        isWifiConnected = true,
        isPaired = true,
    )

    @Test
    fun bootStartupRespectsDisabledSecondaryUserDuplicateAndRunning() {
        assertEquals(
            BootStartPlan.Skip(BootSkipReason.Disabled),
            BootStartupPolicy.decide(baseContext().copy(enabled = false)),
        )
        assertEquals(
            BootStartPlan.Skip(BootSkipReason.SecondaryUser),
            BootStartupPolicy.decide(baseContext().copy(isPrimaryUser = false)),
        )
        assertEquals(
            BootStartPlan.Skip(BootSkipReason.AlreadyAttemptedThisBoot),
            BootStartupPolicy.decide(baseContext().copy(lastAttemptedBootId = "boot:10")),
        )
        assertEquals(
            BootStartPlan.Skip(BootSkipReason.AlreadyRunning),
            BootStartupPolicy.decide(baseContext().copy(serverRunning = true)),
        )
    }

    @Test
    fun bootStartupBranchesAcrossRootAdbTcpTvAndWireless() {
        assertEquals(
            BootStartPlan.Fail(BootFailureReason.NeverStartedBefore),
            BootStartupPolicy.decide(baseContext().copy(lastStartMethod = LastStartMethod.None)),
        )
        assertEquals(
            BootStartPlan.StartRoot,
            BootStartupPolicy.decide(baseContext().copy(isLockedBootBroadcast = true, isUserUnlocked = false)),
        )
        assertEquals(
            BootStartPlan.DeferUntilUnlock,
            BootStartupPolicy.decide(
                baseContext().copy(
                    lastStartMethod = LastStartMethod.Adb,
                    isLockedBootBroadcast = true,
                    isUserUnlocked = false,
                ),
            ),
        )
        assertEquals(
            BootStartPlan.StartAdbTcp(5555),
            BootStartupPolicy.decide(
                baseContext().copy(
                    lastStartMethod = LastStartMethod.Adb,
                    adbTcpEnabled = true,
                    currentAdbTcpPort = 5555,
                    isWifiConnected = false,
                ),
            ),
        )
        assertEquals(
            BootStartPlan.StartAdbTcp(6666),
            BootStartupPolicy.decide(
                baseContext().copy(
                    lastStartMethod = LastStartMethod.Adb,
                    isTvDevice = true,
                    tvTcpPort = 6666,
                    currentAdbTcpPort = -1,
                ),
            ),
        )
        assertEquals(
            BootStartPlan.Fail(BootFailureReason.NotPaired),
            BootStartupPolicy.decide(
                baseContext().copy(lastStartMethod = LastStartMethod.Adb, isPaired = false),
            ),
        )
        assertEquals(
            BootStartPlan.Fail(BootFailureReason.WifiRequired),
            BootStartupPolicy.decide(
                baseContext().copy(
                    lastStartMethod = LastStartMethod.Adb,
                    isWifiConnected = false,
                    waitForWifiAllowed = false,
                ),
            ),
        )
        assertEquals(
            BootStartPlan.StartAdbWirelessWaitingWifi,
            BootStartupPolicy.decide(
                baseContext().copy(
                    lastStartMethod = LastStartMethod.Adb,
                    isWifiConnected = false,
                    waitForWifiAllowed = true,
                ),
            ),
        )
        assertEquals(
            BootStartPlan.StartAdbWireless,
            BootStartupPolicy.decide(baseContext().copy(lastStartMethod = LastStartMethod.Adb)),
        )
    }

    @Test
    fun stopAfterBootAdbTcpRequiresEveryCondition() {
        assertTrue(
            BootStartupPolicy.shouldStopAfterBootAdbTcp(
                isBootStart = true,
                startedViaAdbTcp = true,
                adbTcpEnabled = true,
                stopAfterBootAdbTcp = true,
                activeTcpPort = 5555,
                watchdogEnabled = false,
            ),
        )
        assertFalse(BootStartupPolicy.shouldStopAfterBootAdbTcp(false, true, true, true, 5555, false))
        assertFalse(BootStartupPolicy.shouldStopAfterBootAdbTcp(true, false, true, true, 5555, false))
        assertFalse(BootStartupPolicy.shouldStopAfterBootAdbTcp(true, true, false, true, 5555, false))
        assertFalse(BootStartupPolicy.shouldStopAfterBootAdbTcp(true, true, true, false, 5555, false))
        assertFalse(BootStartupPolicy.shouldStopAfterBootAdbTcp(true, true, true, true, -1, false))
        assertFalse(BootStartupPolicy.shouldStopAfterBootAdbTcp(true, true, true, true, 5555, true))
    }

    @Test
    fun adbTcpPortValidationSwitchingClosingAndTvRestart() {
        assertNull(parseValidPort("1023"))
        assertNull(parseValidPort("65536"))
        assertNull(parseValidPort("abc"))
        assertEquals(1024, parseValidPort("1024"))
        assertEquals(65535, parseValidPort("65535"))

        assertEquals(
            AdbTcpPolicy.SwitchAction.ReuseExisting(4321),
            AdbTcpPolicy.planSwitch(4321, AdbTcpPortMode.Default, 5555) { 22222 },
        )
        assertEquals(
            AdbTcpPolicy.SwitchAction.SwitchTo(5555),
            AdbTcpPolicy.planSwitch(-1, AdbTcpPortMode.Default, 9999) { 22222 },
        )
        assertEquals(
            AdbTcpPolicy.SwitchAction.SwitchTo(22222),
            AdbTcpPolicy.planSwitch(-1, AdbTcpPortMode.Random, 9999) { 22222 },
        )
        assertEquals(
            AdbTcpPolicy.SwitchAction.SwitchTo(12345),
            AdbTcpPolicy.planSwitch(-1, AdbTcpPortMode.Custom, 12345) { 22222 },
        )
        assertTrue(AdbTcpPolicy.shouldPromptClosePortOnDisable(5555))
        assertFalse(AdbTcpPolicy.shouldPromptClosePortOnDisable(-1))

        assertTrue(AdbTcpPolicy.shouldPromptRestartOnTvPortChange(5566, 5555, true))
        assertFalse(AdbTcpPolicy.shouldPromptRestartOnTvPortChange(5555, 5555, true))
        assertTrue(AdbTcpPolicy.shouldPromptRestartOnTvPortChange(5566, -1, true))
        assertFalse(AdbTcpPolicy.shouldPromptRestartOnTvPortChange(5566, -1, false))
    }

    @Test
    fun serviceUpdatePolicyCoversAllBranches() {
        assertEquals(
            ServiceUpdatePolicy.UpdatePlan.Skip,
            ServiceUpdatePolicy.decide(false, true, true, 0, 5, 6),
        )
        assertEquals(
            ServiceUpdatePolicy.UpdatePlan.Skip,
            ServiceUpdatePolicy.decide(true, false, true, 0, 5, 6),
        )
        assertEquals(
            ServiceUpdatePolicy.UpdatePlan.StayStopped,
            ServiceUpdatePolicy.decide(true, true, false, 0, 5, 6),
        )
        assertEquals(
            ServiceUpdatePolicy.UpdatePlan.UpToDate,
            ServiceUpdatePolicy.decide(true, true, true, 0, 6, 6),
        )
        assertEquals(
            ServiceUpdatePolicy.UpdatePlan.Replace(viaRoot = true),
            ServiceUpdatePolicy.decide(true, true, true, 0, 5, 6),
        )
        assertEquals(
            ServiceUpdatePolicy.UpdatePlan.Replace(viaRoot = false),
            ServiceUpdatePolicy.decide(true, true, true, 2000, -1, 6),
        )
    }

    @Test
    fun watchdogPolicyEnforcesBackoffIntentionalStopAndCap() {
        assertNull(WatchdogPolicy.shouldAutoRestart(false, true, false, LastStartMethod.Root, 10_000, emptyList()))
        assertNull(WatchdogPolicy.shouldAutoRestart(true, false, false, LastStartMethod.Root, 10_000, emptyList()))
        assertNull(WatchdogPolicy.shouldAutoRestart(true, true, true, LastStartMethod.Root, 10_000, emptyList()))
        assertNull(WatchdogPolicy.shouldAutoRestart(true, true, false, LastStartMethod.None, 10_000, emptyList()))

        assertEquals(3_000L, WatchdogPolicy.shouldAutoRestart(true, true, false, LastStartMethod.Root, 100_000, emptyList()))
        assertEquals(10_000L, WatchdogPolicy.shouldAutoRestart(true, true, false, LastStartMethod.Root, 100_000, listOf(90_000)))
        assertEquals(30_000L, WatchdogPolicy.shouldAutoRestart(true, true, false, LastStartMethod.Root, 100_000, listOf(80_000, 90_000)))
        assertNull(WatchdogPolicy.shouldAutoRestart(true, true, false, LastStartMethod.Root, 100_000, listOf(70_000, 80_000, 90_000)))
        // Old timestamp outside the 5-minute window is ignored.
        assertEquals(30_000L, WatchdogPolicy.shouldAutoRestart(true, true, false, LastStartMethod.Root, 400_000, listOf(50_000, 380_000, 390_000)))
    }

    @Test
    fun wirelessDisablePolicyRetriesAndFailsGracefully() {
        var directAttempts = 0
        var serverAttempts = 0
        val sleeps = mutableListOf<Long>()
        val outcome = WirelessDisablePolicy.tryDisableWithRetry(
            hasWriteSecureSettings = { true },
            writeDirect = {
                directAttempts++
                false
            },
            isServerConnected = { ++serverAttempts >= 3 },
            writeViaServer = { true },
            sleepMillis = { sleeps.add(it) },
            maxAttempts = 5,
            delayMs = 200L,
        )
        assertEquals(WirelessDisableOutcome.DisabledViaServer, outcome)
        assertEquals(3, directAttempts)
        assertEquals(listOf(200L, 200L), sleeps)

        val unavailable = WirelessDisablePolicy.tryDisableWithRetry(
            hasWriteSecureSettings = { false },
            writeDirect = { error("should not be called") },
            isServerConnected = { false },
            writeViaServer = { error("should not be called") },
            sleepMillis = {},
            maxAttempts = 2,
            delayMs = 1L,
        )
        assertEquals(WirelessDisableOutcome.Unavailable, unavailable)
    }

    @Test
    fun backgroundReminderPolicyReflectsActiveFeaturesAndChannels() {
        assertEquals(
            BackgroundReminders(showBatteryWarning = false, showNotificationWarning = false),
            BackgroundReminderPolicy.evaluate(false, false, false, false, false, false),
        )
        assertEquals(
            BackgroundReminders(showBatteryWarning = true, showNotificationWarning = false),
            BackgroundReminderPolicy.evaluate(true, false, false, true, true, false),
        )
        assertEquals(
            BackgroundReminders(showBatteryWarning = false, showNotificationWarning = false),
            BackgroundReminderPolicy.evaluate(false, true, true, true, true, false),
        )
        assertEquals(
            BackgroundReminders(showBatteryWarning = false, showNotificationWarning = true),
            BackgroundReminderPolicy.evaluate(true, true, true, true, false, true),
        )
        assertEquals(
            BackgroundReminders(showBatteryWarning = false, showNotificationWarning = true),
            BackgroundReminderPolicy.evaluate(true, false, true, false, true, true),
        )
    }
}
