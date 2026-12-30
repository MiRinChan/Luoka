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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class WirelessAdbControllerTest {
    private static final String EXISTING_GUID = "adb-existing-device-guid";

    @Test
    public void pairingStartsOnceOnTheNewConnectionPortWithoutGoingIdle() throws Exception {
        Fixture fixture = new Fixture();
        fixture.pairBehavior = (host, port, code, identity) -> "new-guid";
        fixture.connection = "127.0.0.1:42001";
        WirelessAdbController.Engine engine = fixture.newEngine();
        engine.initialize();
        AtomicInteger starts = new AtomicInteger();
        fixture.duringSearch = () -> assertTrue(engine.snapshot().busy);
        fixture.connectBehavior = (host, port, identity, command) -> {
            assertEquals(42001, port);
            assertTrue(command.contains("--if-stopped"));
            assertEquals("new-guid", engine.snapshot().pairedGuid);
            assertTrue(engine.snapshot().busy);
            starts.incrementAndGet();
            return new WirelessAdbConnection.Result(0, "", "");
        };
        engine.pair("127.0.0.1:37111", "123456");
        assertEquals(1, starts.get());
        assertFalse(engine.snapshot().busy);
        assertTrue(engine.notificationState()[4].startsWith("Wireless start command completed"));
    }

    @Test
    public void pairingKeepsIdentityOnTimeoutAndSkipsCancelledOrRunningStarts() throws Exception {
        Fixture fixture = new Fixture();
        WirelessAdbController.Engine engine = fixture.newEngine();
        fixture.connectBehavior = (host, port, identity, command) -> {
            throw new AssertionError("unexpected start");
        };
        engine.pair("127.0.0.1:37111", "123456");
        assertEquals("Paired device not found", engine.notificationState()[4]);
        assertEquals(EXISTING_GUID, engine.snapshot().pairedGuid);
        fixture.connection = "127.0.0.1:42001";
        fixture.duringSearch = engine::cancelPairing;
        engine.pair("127.0.0.1:37111", "123456");
        assertFalse(engine.snapshot().busy);
        fixture.connected = true;
        fixture.duringSearch = () -> { throw new AssertionError("unexpected discovery"); };
        engine.pair("127.0.0.1:37111", "123456");
        assertTrue(engine.snapshot().status.startsWith("Paired with device"));
        assertEquals("", engine.notificationState()[4]);
    }

    @Test
    public void isRpcOkChecksNestedShellExitCode() {
        assertTrue(WirelessAdbController.isRpcOk("{\"ok\":true,\"result\":{\"exit_code\":0}}", true));
        assertFalse(WirelessAdbController.isRpcOk("{\"ok\":true,\"result\":{\"exit_code\":1}}", true));
        assertFalse(WirelessAdbController.isRpcOk("{\"ok\":true,\"result\":{}}", true));
        assertFalse(WirelessAdbController.isRpcOk("{\"ok\":false,\"result\":{\"exit_code\":0}}", true));
        assertFalse(WirelessAdbController.isRpcOk("not-json", true));
        assertTrue(WirelessAdbController.isRpcOk("{\"ok\":true,\"result\":null}", false));
        assertFalse(WirelessAdbController.isRpcOk("{\"ok\":false}", false));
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
    public void pairingRequiredErrorSurfacesClearStatus() throws Exception {
        Fixture fixture = new Fixture();
        fixture.connectBehavior = (host, port, identity, command) -> {
            throw new WirelessAdbConnection.AdbPairingRequiredException("pair again");
        };
        WirelessAdbController.Engine engine = fixture.newEngine();
        engine.initialize();
        engine.start("127.0.0.1:37001");

        WirelessAdbController.WirelessSnapshot snap = engine.snapshot();
        assertTrue(snap.status.contains("Pairing required"));
        assertFalse(snap.busy);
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

        WirelessAdbController.WirelessSnapshot snap = engine.snapshot();
        assertTrue(snap.status.contains("Pairing failed: Pairing timed out"));
        assertFalse(snap.busy);
        assertEquals(EXISTING_GUID, snap.pairedGuid);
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
                if (!engine.snapshot().busy) finished.countDown();
            });
            engine.pair("127.0.0.1:37112", "654321");
            assertTrue(enteredPair.await(5, TimeUnit.SECONDS));

            engine.cancelPairing();
            releasePair.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));

            WirelessAdbController.WirelessSnapshot snap = engine.snapshot();
            assertTrue(snap.status.contains("cancelled"));
            assertFalse(snap.busy);
            assertEquals(EXISTING_GUID, snap.pairedGuid);
            fixture.assertPersistedCredentialsUnchanged();
        } finally {
            async.shutdownNow();
        }
    }

    @Test
    public void settingsCanOpenOnlyAfterPairingServiceLaunch() throws Exception {
        Fixture fixture = new Fixture();
        WirelessAdbController.Engine engine = fixture.newEngine();
        assertTrue(engine.requestDiscovery());
        assertTrue(fixture.pairingServiceStarted);
        assertEquals(0, fixture.pairCalls.get());
    }

    @Test
    public void disabledNotificationsReportClearErrorAndDoNotStartPairing() throws Exception {
        Fixture fixture = new Fixture();
        fixture.notificationsEnabled = false;
        WirelessAdbController.Engine engine = fixture.newEngine();
        engine.initialize();

        assertFalse(engine.requestDiscovery());

        WirelessAdbController.WirelessSnapshot snap = engine.snapshot();
        assertTrue(snap.status.contains("Enable notifications for pairing"));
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
            assertFalse(command.contains("start.sh"));
            return new WirelessAdbConnection.Result(0, "started", "");
        };

        WirelessAdbController.Engine engine = fixture.newEngine();
        engine.initialize();
        long epoch = engine.discovery.reset();
        long staleTicket = engine.discovery.found(epoch, EXISTING_GUID, false);
        engine.onServiceResolved(epoch, staleTicket, EXISTING_GUID, "127.0.0.1:37001", false);

        engine.start(engine.snapshot().connectEndpoint);
        assertTrue(engine.snapshot().status.contains("Connection refused"));
        assertFalse(engine.snapshot().busy);

        engine.onServiceLost(epoch, EXISTING_GUID, false);
        long freshTicket = engine.discovery.found(epoch, EXISTING_GUID, false);
        engine.onServiceResolved(epoch, freshTicket, EXISTING_GUID, "127.0.0.1:42999", false);
        assertEquals("127.0.0.1:42999", engine.snapshot().connectEndpoint);

        engine.start(engine.snapshot().connectEndpoint);
        assertTrue(engine.snapshot().status.contains("Wireless start command completed successfully"));
        assertFalse(engine.snapshot().busy);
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

        assertTrue(firstEngine.snapshot().status.contains("SPAKE2 verification failed"));
        assertFalse(firstEngine.snapshot().busy);
        assertEquals(EXISTING_GUID, firstEngine.snapshot().pairedGuid);
        fixture.assertPersistedCredentialsUnchanged();

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch neverCommitted = new CountDownLatch(1);
        fixture.pairBehavior = (host, port, code, identity) -> {
            started.countDown();
            neverCommitted.await(5, TimeUnit.SECONDS);
            return "adb-uncommitted";
        };
        ExecutorService killedWorker = Executors.newSingleThreadExecutor();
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
        assertFalse(restartedEngine.snapshot().busy);
        assertEquals(EXISTING_GUID, restartedEngine.snapshot().pairedGuid);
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
        final File starter;
        final File keyFile;
        final File certFile;
        final byte[] initialKeyBytes;
        final byte[] initialCertBytes;
        final AtomicReference<String> persistedGuid = new AtomicReference<>(EXISTING_GUID);
        final AtomicInteger pairCalls = new AtomicInteger();
        boolean notificationsEnabled = true;
        boolean pairingServiceStarted;
        boolean connected;
        String connection;
        Runnable duringSearch = () -> {};

        @Override public boolean isServerConnected() { return connected; }

        @Override public String awaitConnection(String guid, java.util.function.BooleanSupplier cancelled) {
            assertEquals(persistedGuid.get(), guid);
            duringSearch.run();
            return connection;
        }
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
            starter = new File(tempDir, "libluoka_starter.so");
            Files.write(starter.toPath(), "ELF".getBytes(StandardCharsets.UTF_8));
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
        public File starterFile() {
            return starter;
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
        public void logError(String message, Throwable error) {}
    }
}
