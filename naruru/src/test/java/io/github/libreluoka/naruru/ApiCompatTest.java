package io.github.libreluoka.naruru;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.PendingIntent;
import io.github.libreluoka.naruru.ui.WirelessStatus;
import org.junit.Test;

public class ApiCompatTest {
    @Test
    public void api24And25UseLegacyNotificationAndServicePaths() {
        for (int sdk : new int[] {24, 25}) {
            assertFalse(ApiCompat.supportsNotificationChannels(sdk));
            assertFalse(ApiCompat.usesStartForegroundService(sdk));
            assertTrue(ApiCompat.usesLegacyNotificationSettings(sdk));
            assertFalse(ApiCompat.supportsLongVersionCode(sdk));
            assertFalse(ApiCompat.supportsMainExecutor(sdk));
            assertFalse(ApiCompat.supportsDisplayCutoutMode(sdk));
            assertFalse(ApiCompat.supportsSemanticAction(sdk));
            assertFalse(ApiCompat.supportsNavigationBarContrastEnforced(sdk));
            assertFalse(ApiCompat.supportsIntentIdentifier(sdk));
            assertFalse(ApiCompat.supportsTlsWirelessDebugging(sdk, false));
            assertFalse(ApiCompat.supportsHideOverlayWindows(sdk));
            assertFalse(ApiCompat.supportsForegroundServiceImmediate(sdk));
            assertFalse(ApiCompat.supportsActionAuthRequired(sdk));
            assertFalse(ApiCompat.supportsDynamicColor(sdk));
            assertFalse(ApiCompat.supportsPostNotificationsPermission(sdk));
            assertFalse(ApiCompat.supportsBatchComponentEnabledSettings(sdk));
            assertFalse(ApiCompat.supportsParcelObtainForBinder(sdk));
            assertFalse(ApiCompat.supportsRuntimeShaderBlur(sdk));
            assertFalse(ApiCompat.supportsTypedStartForeground(sdk));
            assertEquals(0, ApiCompat.pendingIntentMutableFlag(sdk));
        }
    }

    @Test
    public void api26Through37GateBoundariesAccurately() {
        assertTrue(ApiCompat.supportsNotificationChannels(26));
        assertTrue(ApiCompat.usesStartForegroundService(26));
        assertFalse(ApiCompat.usesLegacyNotificationSettings(26));
        assertFalse(ApiCompat.supportsLongVersionCode(26));

        assertFalse(ApiCompat.supportsLongVersionCode(27));
        assertTrue(ApiCompat.supportsLongVersionCode(28));
        assertTrue(ApiCompat.supportsMainExecutor(28));
        assertTrue(ApiCompat.supportsDisplayCutoutMode(28));
        assertTrue(ApiCompat.supportsSemanticAction(28));
        assertFalse(ApiCompat.supportsNavigationBarContrastEnforced(28));

        assertTrue(ApiCompat.supportsNavigationBarContrastEnforced(29));
        assertTrue(ApiCompat.supportsIntentIdentifier(29));
        assertFalse(ApiCompat.supportsTlsWirelessDebugging(29, false));

        assertTrue(ApiCompat.supportsTlsWirelessDebugging(30, false));
        assertFalse(ApiCompat.supportsTlsWirelessDebugging(30, true));
        assertFalse(ApiCompat.supportsDynamicColor(30));
        assertEquals(0, ApiCompat.pendingIntentMutableFlag(30));

        assertTrue(ApiCompat.supportsHideOverlayWindows(31));
        assertTrue(ApiCompat.supportsForegroundServiceImmediate(31));
        assertTrue(ApiCompat.supportsActionAuthRequired(31));
        assertTrue(ApiCompat.supportsDynamicColor(31));
        assertEquals(PendingIntent.FLAG_MUTABLE, ApiCompat.pendingIntentMutableFlag(31));
        assertFalse(ApiCompat.supportsPostNotificationsPermission(31));

        assertFalse(ApiCompat.supportsPostNotificationsPermission(32));
        assertTrue(ApiCompat.supportsPostNotificationsPermission(33));
        assertTrue(ApiCompat.supportsBatchComponentEnabledSettings(33));
        assertTrue(ApiCompat.supportsParcelObtainForBinder(33));
        assertTrue(ApiCompat.supportsRuntimeShaderBlur(33));
        assertFalse(ApiCompat.supportsTypedStartForeground(33));

        for (int sdk : new int[] {34, 35, 36, 37}) {
            assertTrue(ApiCompat.supportsTypedStartForeground(sdk));
            assertTrue(ApiCompat.supportsTlsWirelessDebugging(sdk, false));
            assertFalse(ApiCompat.supportsTlsWirelessDebugging(sdk, true));
            assertTrue(ApiCompat.supportsRuntimeShaderBlur(sdk));
            assertEquals(PendingIntent.FLAG_MUTABLE, ApiCompat.pendingIntentMutableFlag(sdk));
        }
    }

    @Test
    public void wirelessStatusMapsAndroid11RequirementMessage() {
        WirelessStatus status = WirelessStatus.Companion.fromSnapshot(
                "TLS Wireless debugging requires Android 11 or later. Use ADB TCP, USB ADB, or Root instead.");
        assertEquals(WirelessStatus.RequiresAndroid11, status);
        assertTrue(status.getError());
    }

    @Test
    public void rootStartupTimeoutWrapperProbesBinaryBeforeFallback() {
        String wrapped = RootStartup.wrapWithTimeout(35, "'/data/app/lib/arm64/libluoka_starter.so' --background");
        assertTrue(wrapped.contains("if [ -x /system/bin/timeout ]; then /system/bin/timeout 35 "));
        assertTrue(wrapped.contains("elif command -v timeout >/dev/null 2>&1; then timeout 35 "));
        assertTrue(wrapped.contains("; else '/data/app/lib/arm64/libluoka_starter.so' --background; fi"));
    }
}
