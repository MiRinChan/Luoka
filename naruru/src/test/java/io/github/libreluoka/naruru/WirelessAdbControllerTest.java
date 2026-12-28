package io.github.libreluoka.naruru;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class WirelessAdbControllerTest {
    private static final String EXISTING_GUID = "adb-existing-device-guid";

    @Test
    public void inputEditsAreConsumedOnceAndCanClearAField() {
        WirelessAdbController.setInputEdit(0, "127.0.0.1:37001");
        String[] edit = WirelessAdbController.snapshot();
        assertEquals("0", edit[5]);
        assertEquals("127.0.0.1:37001", edit[6]);
        assertEquals("", WirelessAdbController.snapshot()[5]);
        WirelessAdbController.setInputEdit(2, "");
        edit = WirelessAdbController.snapshot();
        assertEquals("2", edit[5]);
        assertEquals("", edit[6]);
    }

    @Test
    public void invalidInputEditsDoNotReplacePendingText() {
        WirelessAdbController.setInputEdit(1, "123456");
        WirelessAdbController.setInputEdit(3, "invalid");
        WirelessAdbController.setInputEdit(0, null);
        String[] edit = WirelessAdbController.snapshot();
        assertEquals("1", edit[5]);
        assertEquals("123456", edit[6]);
    }

    @Test
    public void parsesIpv4DnsAndBracketedIpv6Endpoints() throws Exception {
        WirelessAdbController.Endpoint ipv4 = WirelessAdbController.Endpoint.parse("127.0.0.1:37001");
        assertEquals("127.0.0.1", ipv4.host);
        assertEquals(37001, ipv4.port);

        WirelessAdbController.Endpoint dns = WirelessAdbController.Endpoint.parse("device.local:5555");
        assertEquals("device.local", dns.host);
        assertEquals(5555, dns.port);

        WirelessAdbController.Endpoint ipv6 = WirelessAdbController.Endpoint.parse("[fe80::1%wlan0]:40123");
        assertEquals("fe80::1%wlan0", ipv6.host);
        assertEquals(40123, ipv6.port);
        assertEquals("[fe80::1%wlan0]:40123", WirelessAdbController.Endpoint.format(ipv6.host, ipv6.port));
    }

    @Test
    public void rejectsAmbiguousOrInvalidEndpoints() {
        assertThrows(IOException.class, () -> WirelessAdbController.Endpoint.parse("fe80::1:5555"));
        assertThrows(IOException.class, () -> WirelessAdbController.Endpoint.parse("host:0"));
        assertThrows(IOException.class, () -> WirelessAdbController.Endpoint.parse("host:65536"));
        assertThrows(IOException.class, () -> WirelessAdbController.Endpoint.parse("host:nope"));
    }

    @Test
    public void pairingTimeoutPreservesPersistedKeyMaterialAndGuid() throws Exception {
        Fixture fixture = new Fixture();
        fixture.pairBehavior = (host, port, code, identity) -> {
            throw new SocketTimeoutException("Pairing timed out");
        };

        WirelessAdbController.Engine engine = fixture.newEngine();
        engine.initialize();
        engine.pair("127.0.0.1:37111", "123456");

        String[] snap = engine.snapshot();
        assertTrue(snap[0].contains("Pairing failed: Pairing timed out"));
        assertEquals("0", snap[4]);
        assertEquals(EXISTING_GUID, snap[3]);
        fixture.assertPersistedCredentialsUnchanged();
    }

    @Test
    public void userCancellationDuringPairingPreservesPersistedKeyMaterialAndGuid()
            throws Exception {
        Fixture fixture = new Fixture();
        CountDownLatch enteredPair = new CountDownLatch(1);
        CountDownLatch releasePair = new CountDownLatch(1);
        fixture.pairBehavior = (host, port, code, identity) -> {
            enteredPair.countDown();
            releasePair.await(5, TimeUnit.SECONDS);
            return "adb-new-cancelled-guid";
        };

        ExecutorService async = Executors.newSingleThreadExecutor();
        try {
            WirelessAdbController.Engine engine = new WirelessAdbController.Engine(fixture, async);
            engine.initialize();
            CountDownLatch finished = new CountDownLatch(1);
            engine.observeNotifications(() -> {
                if ("0".equals(engine.snapshot()[4])) finished.countDown();
            });
            engine.pair("127.0.0.1:37112", "654321");
            assertTrue(enteredPair.await(5, TimeUnit.SECONDS));

            engine.cancelPairing();
            releasePair.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));

            String[] snap = engine.snapshot();
            assertTrue(snap[0].contains("cancelled"));
            assertEquals("0", snap[4]);
            assertEquals(EXISTING_GUID, snap[3]);
            fixture.assertPersistedCredentialsUnchanged();
        } finally {
            async.shutdownNow();
        }
    }

    @Test
    public void disabledNotificationsReportClearErrorAndDoNotStartPairing() throws Exception {
        Fixture fixture = new Fixture();
        fixture.notificationsEnabled = false;
        WirelessAdbController.Engine engine = fixture.newEngine();
        engine.initialize();

        engine.requestDiscovery();

        String[] snap = engine.snapshot();
        assertTrue(snap[0].contains("Enable notifications for pairing"));
        assertFalse(fixture.pairingServiceStarted);
        assertEquals(0, fixture.pairCalls.get());
        fixture.assertPersistedCredentialsUnchanged();
    }

    @Test
    public void rediscoveryAfterPortChangeReconnectsWithSameIdentity() throws Exception {
        Fixture fixture = new Fixture();
        fixture.connectBehavior = (host, port, identity, command) -> {
            if (port == 37001) throw new IOException("Connection refused");
            assertEquals("127.0.0.1", host);
            assertEquals(42999, port);
            assertArrayEquals(fixture.initialKeyBytes, identity.privateKey.getEncoded());
            assertArrayEquals(fixture.initialCertBytes, identity.certificate.getEncoded());
            assertTrue(command.contains("--background --all"));
            return new WirelessAdbConnection.Result(0, "started", "");
        };

        // Simulate prior process exit and fresh app launch after device reboot.
        WirelessAdbController.Engine engine = fixture.newEngine();
        engine.initialize();
        long epoch = engine.discovery.reset();
        long staleTicket = engine.discovery.found(epoch, EXISTING_GUID, false);
        engine.onServiceResolved(epoch, staleTicket, EXISTING_GUID, "127.0.0.1:37001", false);

        engine.start(engine.snapshot()[2]);
        assertTrue(engine.snapshot()[0].contains("Connection refused"));
        assertEquals("0", engine.snapshot()[4]);

        // NSD reports old port lost and rediscovers the new connect port for the paired GUID.
        engine.onServiceLost(epoch, EXISTING_GUID, false);
        long freshTicket = engine.discovery.found(epoch, EXISTING_GUID, false);
        engine.onServiceResolved(epoch, freshTicket, EXISTING_GUID, "127.0.0.1:42999", false);
        assertEquals("127.0.0.1:42999", engine.snapshot()[2]);

        engine.start(engine.snapshot()[2]);
        assertTrue(engine.snapshot()[0].contains("Wireless start command completed successfully"));
        assertEquals("0", engine.snapshot()[4]);
        fixture.assertPersistedCredentialsUnchanged();
    }

    @Test
    public void midPairingExceptionAndProcessRestartPreservePersistedKeyMaterialAndGuid()
            throws Exception {
        Fixture fixture = new Fixture();
        fixture.pairBehavior = (host, port, code, identity) -> {
            throw new GeneralSecurityException("SPAKE2 verification failed");
        };

        WirelessAdbController.Engine firstEngine = fixture.newEngine();
        firstEngine.initialize();
        firstEngine.pair("127.0.0.1:37113", "111222");

        assertTrue(firstEngine.snapshot()[0].contains("SPAKE2 verification failed"));
        assertEquals("0", firstEngine.snapshot()[4]);
        assertEquals(EXISTING_GUID, firstEngine.snapshot()[3]);
        fixture.assertPersistedCredentialsUnchanged();

        // Simulate background process kill during pairing and restart on a brand-new Engine.
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch neverCommitted = new CountDownLatch(1);
        fixture.pairBehavior = (host, port, code, identity) -> {
            started.countDown();
            neverCommitted.await(5, TimeUnit.SECONDS);
            return "adb-uncommitted";
        };
        ExecutorService killedWorker = Executors.newSingleThreadExecutor();
        Future<?> pending = null;
        try {
            WirelessAdbController.Engine dyingEngine =
                    new WirelessAdbController.Engine(fixture, killedWorker);
            dyingEngine.initialize();
            dyingEngine.pair("127.0.0.1:37114", "222333");
            assertTrue(started.await(5, TimeUnit.SECONDS));
            killedWorker.shutdownNow();
            killedWorker.awaitTermination(5, TimeUnit.SECONDS);
        } finally {
            neverCommitted.countDown();
        }

        WirelessAdbController.Engine restartedEngine = fixture.newEngine();
        restartedEngine.initialize();
        assertEquals("0", restartedEngine.snapshot()[4]);
        assertEquals(EXISTING_GUID, restartedEngine.snapshot()[3]);
        fixture.assertPersistedCredentialsUnchanged();
    }

    @FunctionalInterface
    private interface PairFunction {
        String pair(String host, int port, String code, AdbKeyMaterial identity) throws Exception;
    }

    @FunctionalInterface
    private interface ConnectFunction {
        WirelessAdbConnection.Result connect(
                String host, int port, AdbKeyMaterial identity, String command) throws Exception;
    }

    private static final class Fixture implements WirelessAdbController.Host {
        final File tempDir;
        final File keyDir;
        final File startScript;
        final File keyFile;
        final File certFile;
        final byte[] initialKeyBytes;
        final byte[] initialCertBytes;
        final AtomicReference<String> persistedGuid = new AtomicReference<>(EXISTING_GUID);
        final AtomicInteger pairCalls = new AtomicInteger();
        boolean notificationsEnabled = true;
        boolean pairingServiceStarted;
        PairFunction pairBehavior = (host, port, code, identity) -> EXISTING_GUID;
        ConnectFunction connectBehavior =
                (host, port, identity, command) -> new WirelessAdbConnection.Result(0, "", "");

        Fixture() throws Exception {
            tempDir = Files.createTempDirectory("wireless-adb-ctrl-test").toFile();
            keyDir = new File(tempDir, "wireless-adb");
            AdbKeyMaterial.loadOrCreate(keyDir);
            keyFile = new File(keyDir, "wireless-adb-key.pk8");
            certFile = new File(keyDir, "wireless-adb-cert.der");
            initialKeyBytes = Files.readAllBytes(keyFile.toPath());
            initialCertBytes = Files.readAllBytes(certFile.toPath());
            startScript = new File(tempDir, "start.sh");
            Files.write(startScript.toPath(), "#!/bin/sh\nexit 0\n".getBytes(StandardCharsets.UTF_8));
        }

        WirelessAdbController.Engine newEngine() {
            return new WirelessAdbController.Engine(this, Runnable::run);
        }

        void assertPersistedCredentialsUnchanged() throws IOException {
            assertEquals(EXISTING_GUID, persistedGuid.get());
            assertArrayEquals(initialKeyBytes, Files.readAllBytes(keyFile.toPath()));
            assertArrayEquals(initialCertBytes, Files.readAllBytes(certFile.toPath()));
        }

        @Override
        public String loadPairedGuid() {
            return persistedGuid.get();
        }

        @Override
        public boolean savePairedGuid(String guid) {
            persistedGuid.set(guid);
            return true;
        }

        @Override
        public File keyDirectory() {
            return keyDir;
        }

        @Override
        public File startScriptFile() {
            return startScript;
        }

        @Override
        public boolean areNotificationsEnabled() {
            return notificationsEnabled;
        }

        @Override
        public void startPairingService() {
            pairingServiceStarted = true;
        }

        @Override
        public String pair(String host, int port, String code, AdbKeyMaterial identity)
                throws Exception {
            pairCalls.incrementAndGet();
            return pairBehavior.pair(host, port, code, identity);
        }

        @Override
        public WirelessAdbConnection.Result connectAndStart(
                String host, int port, AdbKeyMaterial identity, String command) throws Exception {
            return connectBehavior.connect(host, port, identity, command);
        }

        @Override
        public void logError(String message, Throwable error) {
            // Avoid android.util.Log in pure JVM unit tests.
        }
    }
}
