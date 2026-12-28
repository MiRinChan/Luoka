package io.github.libreluoka.naruru;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.os.IBinder;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class NaruruBridgeDispatchTest {
    @Test
    public void failedHandshakeCannotClearLaterRefresh() throws Exception {
        NaruruBridge.BinderCache cache = new NaruruBridge.BinderCache();
        IBinder live = (IBinder) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IBinder.class}, (proxy, method, args) -> true);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var failed = pool.submit(() -> cache.acquire(true, () -> {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return null;
            }));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var refreshed = pool.submit(() -> cache.acquire(true, () -> live));
            release.countDown();
            assertNull(failed.get(5, TimeUnit.SECONDS));
            assertSame(live, refreshed.get(5, TimeUnit.SECONDS));
            assertSame(live, cache.acquire(false, () -> null));
            cache.clear();
            assertNull(cache.acquire(false, () -> null));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    public void exactGrantDecisionRejectsInvalidInputs() {
        assertFalse(NaruruBridge.requestExactGrantDecision(
                -1, 10200, "com.example.app", "sha256:abc", 0, NaruruBridge.WIRE_FLAG_ALLOWED));
        assertFalse(NaruruBridge.requestExactGrantDecision(
                0, -1, "com.example.app", "sha256:abc", 0, NaruruBridge.WIRE_FLAG_ALLOWED));
        assertFalse(NaruruBridge.requestExactGrantDecision(
                0, 10200, "", "sha256:abc", 0, NaruruBridge.WIRE_FLAG_ALLOWED));
        assertFalse(NaruruBridge.requestExactGrantDecision(
                0, 10200, "com.example.app", "", 0, NaruruBridge.WIRE_FLAG_ALLOWED));
        assertFalse(NaruruBridge.requestExactGrantDecision(
                0, 10200, "com.example.app", "sha256:abc", 9, NaruruBridge.WIRE_FLAG_ALLOWED));
        assertFalse(NaruruBridge.requestExactGrantDecision(
                0, 10200, "com.example.app", "sha256:abc", 0, NaruruBridge.WIRE_FLAG_UNKNOWN));
    }

    @Test
    public void permissionQueueTracksOldestAndAdvancesOnCompletion() {
        PermissionRequest first = NaruruBridge.enqueuePermissionRequest(
                10301, 5001, 0, "com.example.one", "sha256:111", 10, 0, "tok-1");
        PermissionRequest second = NaruruBridge.enqueuePermissionRequest(
                10302, 5002, 0, "com.example.two", "sha256:222", 20, 0, "tok-2");
        try {
            assertTrue(NaruruBridge.hasPendingPermissionRequest());
            assertTrue(NaruruBridge.isOldestPendingRequest(first));
            assertFalse(NaruruBridge.isOldestPendingRequest(second));
            assertSame(first, NaruruBridge.getRequest(first.presentationId, first.presentationNonce));

            PermissionRequest next = NaruruBridge.completeRequestAndGetNext(
                    first.presentationId, first.presentationNonce);
            assertSame(second, next);
            assertTrue(NaruruBridge.isOldestPendingRequest(second));
        } finally {
            NaruruBridge.completeRequestAndGetNext(first.presentationId, first.presentationNonce);
            NaruruBridge.completeRequestAndGetNext(second.presentationId, second.presentationNonce);
        }
        assertNull(NaruruBridge.getRequest(first.presentationId, first.presentationNonce));
    }

    @Test
    public void systemUiNullContextReturnsDefaultSetting() {
        assertEquals(42, NaruruSystemUi.getSetting(null, "theme_mode", 42));
        assertEquals(7, NaruruSystemUi.getSetting(null, null, 7));
        assertFalse(NaruruSystemUi.getSystemLanguage().isEmpty());
    }

    @Test
    public void formatRootStartResultSurfacesHandoffAndModeSwitchErrors() {
        String handoffFail = NaruruBridge.formatRootStartResult(
                false,
                5,
                Collections.singletonList("[Luoka] ERROR: shell handoff requires uid=0"),
                Collections.emptyList());
        assertTrue(handoffFail.contains("Root shell FAILED (code=5)"));
        assertTrue(handoffFail.contains("Shell handoff cleanup failed (--handoff-shell)."));
        assertTrue(handoffFail.contains("[Luoka] ERROR: shell handoff requires uid=0"));

        String modeSwitchFail = NaruruBridge.formatRootStartResult(
                false,
                5,
                Collections.singletonList("[Luoka] ERROR: existing server did not stop"),
                Collections.emptyList());
        assertTrue(modeSwitchFail.contains("Could not stop existing server or complete mode handoff."));
        assertTrue(modeSwitchFail.contains("[Luoka] ERROR: existing server did not stop"));

        String denied = NaruruBridge.formatRootStartResult(
                false, 1, Collections.emptyList(), Collections.emptyList());
        assertTrue(denied.contains("Is naruru granted root permission?"));

        String ok = NaruruBridge.formatRootStartResult(
                true,
                0,
                Arrays.asList("[Luoka] Switching server uid from 2000 to 0",
                        "[Luoka] Server ready in background: pid=999"),
                Collections.emptyList());
        assertTrue(ok.contains("Root shell OK"));
        assertTrue(ok.contains("Switching server uid from 2000 to 0"));
    }

    @Test
    public void runRootStartupCommandRejectsNonRootSessionBeforeExecutingScript() {
        AtomicInteger execCalls = new AtomicInteger();
        RootStartup.ShellSession nonRoot = new RootStartup.ShellSession() {
            @Override
            public boolean isRoot() {
                return false;
            }

            @Override
            public int exec(String command, java.util.List<String> output) {
                execCalls.incrementAndGet();
                return 4;
            }

            @Override
            public void close() {}
        };

        assertFalse(NaruruBridge.runRootStartupCommand(nonRoot, "sh /tmp/start.sh"));
        assertEquals(0, execCalls.get());
        String log = NaruruBridge.getStartupLog();
        assertTrue(log.contains("Root shell FAILED (code=1)"));
        assertTrue(log.contains("Is naruru granted root permission?"));

        RootStartup.ShellSession rootSession = new RootStartup.ShellSession() {
            @Override
            public boolean isRoot() {
                return true;
            }

            @Override
            public int exec(String command, java.util.List<String> output) {
                execCalls.incrementAndGet();
                output.add("[Luoka] Server ready in background: pid=1234");
                return 0;
            }

            @Override
            public void close() {}
        };

        assertTrue(NaruruBridge.runRootStartupCommand(rootSession, "sh /tmp/start.sh"));
        assertEquals(1, execCalls.get());
        assertTrue(NaruruBridge.getStartupLog().contains("Root shell OK"));
    }
}
