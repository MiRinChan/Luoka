package io.github.libreluoka.naruru;

import android.app.Activity;
import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.util.Log;

import io.github.libreluoka.naruru.scripts.ScriptJson;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Owns phone-local Wireless debugging discovery, pairing identity, and one-shot startup. */
final class WirelessAdbController {
    private static final String TAG = "WirelessAdb";
    private static final String PAIRING_TYPE = "_adb-tls-pairing._tcp";
    private static final String CONNECT_TYPE = "_adb-tls-connect._tcp";
    private static final String PREFS = "wireless_adb";
    private static final String PREF_GUID = "paired_guid";
    private static final int MAX_STATUS = 4096;

    enum TcpCloseStatus { ALREADY_CLOSED, CLOSED, FAILED }

    static final class TcpCloseResult {
        final TcpCloseStatus status;
        final int port;
        final String detail;

        TcpCloseResult(TcpCloseStatus status, int port, String detail) {
            this.status = status;
            this.port = port;
            this.detail = detail == null ? "" : detail;
        }
    }

    static final class WirelessSnapshot {
        final String status;
        final String pairingEndpoint;
        final String connectEndpoint;
        final String pairedGuid;
        final boolean busy;

        WirelessSnapshot(String status, String pairingEndpoint, String connectEndpoint,
                String pairedGuid, boolean busy) {
            this.status = status == null ? "" : status;
            this.pairingEndpoint = pairingEndpoint == null ? "" : pairingEndpoint;
            this.connectEndpoint = connectEndpoint == null ? "" : connectEndpoint;
            this.pairedGuid = pairedGuid == null ? "" : pairedGuid;
            this.busy = busy;
        }
    }

    interface Host {
        String loadPairedGuid();

        boolean savePairedGuid(String guid);

        boolean isServerConnected();

        String awaitConnection(String guid, BooleanSupplier cancelled) throws InterruptedException;

        File keyDirectory() throws IOException;

        File starterFile() throws IOException;

        boolean areNotificationsEnabled();

        void startPairingService();

        String pair(String host, int port, String code, AdbKeyMaterial identity) throws Exception;

        WirelessAdbConnection.Result connectAndStart(
                String host, int port, AdbKeyMaterial identity, String command) throws Exception;

        void logError(String message, Throwable error);

        default long appVersionCode() {
            return -1L;
        }

        default void onStartSucceeded(String host, int port) {}
    }

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "naruru-wireless-adb");
        thread.setDaemon(true);
        return thread;
    });

    private static volatile Context appContext;
    private static volatile NsdManager nsdManager;
    private static volatile NsdManager.DiscoveryListener pairingListener;
    private static volatile NsdManager.DiscoveryListener connectListener;
    private static volatile Activity activeDiscoveryActivity;

    static final Engine DEFAULT_ENGINE = new Engine(new Host() {
        @Override
        public String loadPairedGuid() {
            if (appContext == null) return "";
            return appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(PREF_GUID, "");
        }

        @Override
        public boolean savePairedGuid(String guid) {
            if (appContext == null) return false;
            return appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(PREF_GUID, guid)
                    .commit();
        }

        @Override
        public boolean isServerConnected() {
            return NaruruBridge.isConnected();
        }

        @Override
        public String awaitConnection(String guid, BooleanSupplier cancelled) throws InterruptedException {
            long generation = findPairedConnection(appContext);
            long deadline = android.os.SystemClock.elapsedRealtime() + 12_000L;
            try {
                while (!cancelled.getAsBoolean()) {
                    String endpoint = pairedConnection(generation, guid);
                    if (endpoint == null || !endpoint.isEmpty()) return endpoint;
                    if (android.os.SystemClock.elapsedRealtime() >= deadline) break;
                    Thread.sleep(200);
                }
                return null;
            } finally {
                endConnectionSearch(generation, false);
            }
        }

        @Override
        public File keyDirectory() throws IOException {
            if (appContext == null) throw new IOException("Wireless ADB context is unavailable");
            return new File(appContext.getNoBackupFilesDir(), "wireless-adb");
        }

        @Override
        public File starterFile() throws IOException {
            if (appContext == null) throw new IOException("Wireless ADB context is unavailable");
            File starter = NaruruAssets.getStarterFile(appContext);
            if (starter == null) throw new IOException("Native starter binary is unavailable");
            return starter;
        }

        @Override
        public long appVersionCode() {
            return SystemEnvironment.currentAppVersionCode(appContext);
        }

        @Override
        public boolean areNotificationsEnabled() {
            return appContext != null && WirelessPairingService.canNotify(appContext);
        }

        @Override
        public void startPairingService() {
            Activity activity = activeDiscoveryActivity;
            if (activity == null) {
                throw new IllegalStateException("Foreground activity unavailable");
            }
            ApiCompat.startForegroundServiceCompat(
                    activity,
                    new android.content.Intent(activity, WirelessPairingService.class));
        }

        @Override
        public String pair(String host, int port, String code, AdbKeyMaterial identity)
                throws Exception {
            return WirelessAdbPairing.pair(host, port, code, identity);
        }

        @Override
        public WirelessAdbConnection.Result connectAndStart(
                String host, int port, AdbKeyMaterial identity, String command) throws Exception {
            return WirelessAdbConnection.start(host, port, identity, command);
        }

        @Override
        public void logError(String message, Throwable error) {
            Log.e(TAG, message, error);
        }

        @Override
        public void onStartSucceeded(String host, int port) {
            Context context = appContext;
            if (context == null) return;
            StartupConfigStore.recordLastStartMethod(context, LastStartMethod.Adb);
            StartupConfigSnapshot config = StartupConfigStore.snapshot(context);
            if (config.getAdbTcpEnabled()) {
                try {
                    switchToTcpAndRecord(context, host, port, true);
                } catch (Exception error) {
                    Log.w(TAG, "Could not switch ADB to TCP mode after start", error);
                }
            }
            if (config.getDisableWirelessAfterStart()) {
                disableWirelessDebuggingAfterStart(context);
            }
        }
    }, WORKER);

    private static String buildStarterCommand(File starter, long versionCode, boolean ifStopped) {
        StringBuilder cmd = new StringBuilder("LUOKA_START_METHOD=wireless ")
                .append(RootStartup.quote(starter.getAbsolutePath()))
                .append(" --background --all");
        if (ifStopped) cmd.append(" --if-stopped");
        if (versionCode > 0) cmd.append(" --version-code=").append(versionCode);
        return cmd.toString();
    }

    private static File requireStarter(Context context) throws IOException {
        File starter = NaruruAssets.getStarterFile(context);
        if (starter == null || !starter.isFile()) {
            throw new IOException("Native starter binary is unavailable");
        }
        return starter;
    }

    static WirelessAdbConnection.Result startDirectTcp(Context context, int port, boolean ifStopped)
            throws Exception {
        if (context == null) throw new IOException("Context unavailable");
        if (port < 1 || port > StartupPoliciesKt.MAX_ADB_TCP_PORT) {
            throw new IOException("Invalid ADB TCP port: " + port);
        }
        File starter = requireStarter(context);
        AdbKeyMaterial identity = AdbKeyMaterial.loadOrCreate(
                new File(context.getNoBackupFilesDir(), "wireless-adb"));
        String command = buildStarterCommand(
                starter, SystemEnvironment.currentAppVersionCode(context), ifStopped);
        WirelessAdbConnection.Result result =
                WirelessAdbConnection.startTcp("127.0.0.1", port, identity, command);
        if (result.exitCode == 0) {
            StartupConfigStore.recordLastStartMethod(context, LastStartMethod.Adb);
            StartupConfigStore.setAdbTcpLastPort(context, port);
        }
        return result;
    }

    static WirelessAdbConnection.Result startWirelessBlocking(
            Context context, String host, int port, boolean ifStopped) throws Exception {
        if (context == null) throw new IOException("Context unavailable");
        File starter = requireStarter(context);
        AdbKeyMaterial identity = AdbKeyMaterial.loadOrCreate(
                new File(context.getNoBackupFilesDir(), "wireless-adb"));
        String command = buildStarterCommand(
                starter, SystemEnvironment.currentAppVersionCode(context), ifStopped);
        WirelessAdbConnection.Result result =
                WirelessAdbConnection.start(host, port, identity, command);
        if (result.exitCode == 0) {
            StartupConfigStore.recordLastStartMethod(context, LastStartMethod.Adb);
            StartupConfigSnapshot config = StartupConfigStore.snapshot(context);
            if (config.getAdbTcpEnabled()) {
                try {
                    switchToTcpAndRecord(context, host, port, true);
                } catch (Exception error) {
                    Log.w(TAG, "Could not switch ADB to TCP mode after wireless start", error);
                }
            }
            if (config.getDisableWirelessAfterStart()) {
                disableWirelessDebuggingAfterStart(context);
            }
        }
        return result;
    }

    static int switchToTcpAndRecord(Context context, String host, int port, boolean useTls)
            throws Exception {
        StartupConfigSnapshot config = StartupConfigStore.snapshot(context);
        int currentActive = SystemEnvironment.readAdbTcpPort();
        AdbTcpPolicy.SwitchAction action = AdbTcpPolicy.INSTANCE.planSwitch(
                currentActive,
                config.getAdbTcpPortMode(),
                config.getAdbTcpCustomPort(),
                () -> StartupPoliciesKt.RANDOM_TCP_PORT_MIN
                        + new java.security.SecureRandom().nextInt(
                        StartupPoliciesKt.RANDOM_TCP_PORT_MAX
                                - StartupPoliciesKt.RANDOM_TCP_PORT_MIN + 1));
        if (action instanceof AdbTcpPolicy.SwitchAction.ReuseExisting) {
            int existing = ((AdbTcpPolicy.SwitchAction.ReuseExisting) action).getPort();
            StartupConfigStore.setAdbTcpLastPort(context, existing);
            Log.i(TAG, "Reusing active ADB TCP port " + existing);
            return existing;
        }
        int targetPort = ((AdbTcpPolicy.SwitchAction.SwitchTo) action).getPort();
        AdbKeyMaterial identity = AdbKeyMaterial.loadOrCreate(
                new File(context.getNoBackupFilesDir(), "wireless-adb"));
        String response = WirelessAdbConnection.switchToTcp(host, port, identity, targetPort, useTls);
        StartupConfigStore.setAdbTcpLastPort(context, targetPort);
        Log.i(TAG, "Switched ADB to TCP port " + targetPort + ": " + response);
        return targetPort;
    }

    static boolean switchActiveTcpPort(Context context, int newPort) throws Exception {
        if (newPort < StartupPoliciesKt.MIN_ADB_TCP_PORT
                || newPort > StartupPoliciesKt.MAX_ADB_TCP_PORT) return false;
        int currentActive = SystemEnvironment.readAdbTcpPort();
        if (currentActive <= 0) return false;
        AdbKeyMaterial identity = AdbKeyMaterial.loadOrCreate(
                new File(context.getNoBackupFilesDir(), "wireless-adb"));
        WirelessAdbConnection.switchToTcp("127.0.0.1", currentActive, identity, newPort, false);
        StartupConfigStore.setAdbTcpLastPort(context, newPort);
        return true;
    }

    static boolean isRpcOk(String reply, boolean requireExitCodeZero) {
        if (reply == null || reply.isEmpty()) return false;
        try {
            Object parsed = ScriptJson.INSTANCE.parse(reply);
            if (!(parsed instanceof Map<?, ?> map) || !Boolean.TRUE.equals(map.get("ok"))) {
                return false;
            }
            if (!requireExitCodeZero) return true;
            Object result = map.get("result");
            if (!(result instanceof Map<?, ?> resMap)) return false;
            Object exitCode = resMap.get("exit_code");
            return exitCode instanceof Long && ((Long) exitCode) == 0L;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static TcpCloseResult disableTcpNow(Context context) {
        int activePort = SystemEnvironment.readAdbTcpPort();
        if (activePort <= 0) {
            StartupConfigStore.setAdbTcpLastPort(context, -1);
            return new TcpCloseResult(TcpCloseStatus.ALREADY_CLOSED, -1, "");
        }
        try {
            AdbKeyMaterial identity = AdbKeyMaterial.loadOrCreate(
                    new File(context.getNoBackupFilesDir(), "wireless-adb"));
            String response = WirelessAdbConnection.disableTcp("127.0.0.1", activePort, identity);
            StartupConfigStore.setAdbTcpLastPort(context, -1);
            return new TcpCloseResult(TcpCloseStatus.CLOSED, activePort, response);
        } catch (Exception tcpError) {
            Log.w(TAG, "Direct usb: switch failed; attempting server shell fallback", tcpError);
            if (NaruruBridge.isConnected() && NaruruBridge.getServerUid() == 0) {
                String reply = NaruruBridge.invokeScriptRpc(
                        "shell.run",
                        "{\"cmd\":\"setprop service.adb.tcp.port -1 && setprop ctl.restart adbd\"}");
                if (isRpcOk(reply, true)) {
                    StartupConfigStore.setAdbTcpLastPort(context, -1);
                    return new TcpCloseResult(TcpCloseStatus.CLOSED, activePort, "");
                }
            }
            return new TcpCloseResult(TcpCloseStatus.FAILED, activePort, safeMessage(tcpError));
        }
    }

    static WirelessDisableOutcome disableWirelessDebuggingAfterStart(Context context) {
        return WirelessDisablePolicy.INSTANCE.tryDisableWithRetry(
                () -> SystemEnvironment.hasWriteSecureSettings(context),
                () -> SystemEnvironment.disableWirelessDebuggingDirect(context),
                NaruruBridge::isConnected,
                () -> {
                    String reply = NaruruBridge.invokeScriptRpc(
                            "settings.put",
                            "{\"namespace\":\"global\",\"key\":\"adb_wifi_enabled\",\"value\":\"0\"}");
                    return isRpcOk(reply, false);
                },
                millis -> {
                    try {
                        Thread.sleep(millis);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    return kotlin.Unit.INSTANCE;
                },
                10,
                500L);
    }

    static void observeNotifications(Runnable observer) {
        DEFAULT_ENGINE.observeNotifications(observer);
    }

    static String[] notificationState() {
        return DEFAULT_ENGINE.notificationState();
    }

    static void cancelPairing() {
        DEFAULT_ENGINE.cancelPairing();
    }

    static synchronized void stopForegroundDiscovery(long generation) {
        if (!DEFAULT_ENGINE.discovery.isCurrent(generation)) return;
        stopDiscovery();
        if (DEFAULT_ENGINE.status.startsWith("Discovering Wireless debugging")
                || DEFAULT_ENGINE.status.startsWith("Discovered Wireless debugging service ")) {
            DEFAULT_ENGINE.setStatus("");
        }
    }

    static synchronized long beginForegroundDiscovery() {
        startDiscovery(true);
        return DEFAULT_ENGINE.currentGeneration();
    }

    private static boolean requestDiscovery(Activity activity) {
        activeDiscoveryActivity = activity;
        try {
            return DEFAULT_ENGINE.requestDiscovery();
        } finally {
            activeDiscoveryActivity = null;
        }
    }

    static void initialize(Context context) {
        if (context == null) return;
        appContext = context.getApplicationContext();
        DEFAULT_ENGINE.initialize();
    }

    static WirelessSnapshot snapshot() {
        return DEFAULT_ENGINE.snapshot();
    }

    static boolean discover(Activity activity) {
        initialize(activity);
        if (!SystemEnvironment.supportsTlsWirelessDebugging(activity)) {
            DEFAULT_ENGINE.setStatus(
                    "TLS Wireless debugging requires Android 11 or later. Use ADB TCP, USB ADB, or Root instead.");
            return false;
        }
        return requestDiscovery(activity);
    }

    static void pair(Context context, String endpointText, String code) {
        initialize(context);
        DEFAULT_ENGINE.pair(endpointText, code);
    }

    static void start(Context context, String endpointText) {
        initialize(context);
        DEFAULT_ENGINE.start(endpointText);
    }

    // A user-initiated restart needs only the saved device's connection service.
    static synchronized long findPairedConnection(Context context) {
        initialize(context);
        if (!SystemEnvironment.supportsTlsWirelessDebugging(context)) {
            DEFAULT_ENGINE.setStatus(
                    "TLS Wireless debugging requires Android 11 or later. Use ADB TCP, USB ADB, or Root instead.");
            return DEFAULT_ENGINE.currentGeneration();
        }
        startDiscovery(false);
        return DEFAULT_ENGINE.currentGeneration();
    }

    static synchronized String pairedConnection(long generation, String guid) {
        if (!DEFAULT_ENGINE.discovery.isCurrent(generation) || guid.isEmpty()
                || !guid.equals(DEFAULT_ENGINE.pairedGuid)) return null;
        return DEFAULT_ENGINE.discovery.connectEndpoint();
    }

    static synchronized void endConnectionSearch(long generation, boolean timedOut) {
        if (!DEFAULT_ENGINE.discovery.isCurrent(generation)) return;
        stopDiscovery();
        if (DEFAULT_ENGINE.status.equals("Looking for paired device")
                || DEFAULT_ENGINE.status.startsWith("Discovered Wireless debugging service ")) {
            DEFAULT_ENGINE.setStatus(timedOut ? "Paired device not found" : "");
        }
    }

    static void localNetworkDenied() {
        DEFAULT_ENGINE.setStatus(
                "Local network permission denied; grant it in Settings");
    }

    @SuppressWarnings("deprecation")
    private static synchronized void startDiscovery(boolean forPairing) {
        if (appContext == null) {
            DEFAULT_ENGINE.setStatus("Wireless debugging discovery is unavailable");
            return;
        }
        stopDiscovery();
        DEFAULT_ENGINE.clearCompletedStartupStatus();
        nsdManager = (NsdManager) appContext.getSystemService(Context.NSD_SERVICE);
        if (nsdManager == null) {
            DEFAULT_ENGINE.setStatus("Android network service discovery is unavailable");
            return;
        }
        long generation = DEFAULT_ENGINE.currentGeneration();
        NsdManager manager = nsdManager;
        pairingListener = forPairing ? listener(manager, generation, PAIRING_TYPE, true) : null;
        connectListener = forPairing ? null : listener(manager, generation, CONNECT_TYPE, false);
        try {
            if (forPairing) {
                nsdManager.discoverServices(PAIRING_TYPE, NsdManager.PROTOCOL_DNS_SD, pairingListener);
            } else {
                nsdManager.discoverServices(CONNECT_TYPE, NsdManager.PROTOCOL_DNS_SD, connectListener);
            }
            DEFAULT_ENGINE.setStatus(forPairing
                    ? "Discovering Wireless debugging pairing service…"
                    : "Looking for paired device");
        } catch (RuntimeException e) {
            Log.e(TAG, "Discovery start failed", e);
            DEFAULT_ENGINE.setStatus("Wireless debugging discovery failed: " + safeMessage(e));
            stopDiscovery();
        }
    }

    @SuppressWarnings("deprecation")
    private static NsdManager.DiscoveryListener listener(
            NsdManager manager, long generation, String type, boolean pairing) {
        return new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String serviceType) {}
            @Override public void onDiscoveryStopped(String serviceType) {}

            @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                if (DEFAULT_ENGINE.discovery.isCurrent(generation)) {
                    DEFAULT_ENGINE.setStatus(
                            "Wireless debugging discovery could not start (" + errorCode + ")");
                }
            }

            @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {
                Log.w(TAG, "Discovery stop failed for " + serviceType + ": " + errorCode);
            }

            @Override public void onServiceFound(NsdServiceInfo serviceInfo) {
                if (!sameType(type, serviceInfo.getServiceType())) return;
                String name = serviceInfo.getServiceName();
                long ticket = DEFAULT_ENGINE.discovery.found(generation, name, pairing);
                if (ticket == 0) return;
                try {
                    manager.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                        @Override public void onResolveFailed(NsdServiceInfo info, int errorCode) {
                            Log.w(TAG, "Cannot resolve " + info.getServiceName() + ": " + errorCode);
                        }

                        @Override public void onServiceResolved(NsdServiceInfo info) {
                            recordService(info, generation, ticket, name, pairing);
                        }
                    });
                } catch (RuntimeException e) {
                    Log.w(TAG, "Cannot resolve Wireless debugging service", e);
                }
            }

            @Override public void onServiceLost(NsdServiceInfo serviceInfo) {
                DEFAULT_ENGINE.onServiceLost(generation, serviceInfo.getServiceName(), pairing);
            }
        };
    }

    @SuppressWarnings("deprecation")
    private static void recordService(NsdServiceInfo info, long generation,
            long ticket, String requestedName, boolean pairing) {
        InetAddress host = info.getHost();
        int port = info.getPort();
        String name = info.getServiceName();
        if (host == null || port < 1 || port > 65535 || name == null || name.isEmpty()) return;
        String endpoint = Endpoint.format(host.getHostAddress(), port);
        if (!name.equals(requestedName)) return;
        DEFAULT_ENGINE.onServiceResolved(generation, ticket, name, endpoint, pairing);
    }

    @SuppressWarnings("deprecation")
    private static synchronized void stopDiscovery() {
        DEFAULT_ENGINE.resetDiscovery();
        if (nsdManager != null) {
            stopListener(pairingListener);
            stopListener(connectListener);
        }
        pairingListener = null;
        connectListener = null;
    }

    @SuppressWarnings("deprecation")
    private static void stopListener(NsdManager.DiscoveryListener listener) {
        if (listener == null) return;
        try {
            nsdManager.stopServiceDiscovery(listener);
        } catch (RuntimeException ignored) {
        }
    }

    private static boolean sameType(String expected, String actual) {
        if (actual == null) return false;
        return expected.equals(actual) || (expected + ".").equals(actual);
    }

    private static String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.isEmpty() ? error.getClass().getSimpleName() : message;
    }

    static final class Engine {
        private final Host host;
        private final Executor worker;
        private final AtomicBoolean busy = new AtomicBoolean(false);
        final WirelessDiscoveryState discovery = new WirelessDiscoveryState();
        private long discoveryGeneration;
        private volatile String status = "Wireless debugging discovery is idle";
        private volatile String pairedGuid = "";
        private volatile Runnable notificationObserver;
        private volatile String completedStartupStatus = "";
        private volatile boolean pairingSucceeded;
        private final AtomicLong pairingRevision = new AtomicLong();
        private final AtomicLong pairingCancellation = new AtomicLong();
        private final Object credentialLock = new Object();

        Engine(Host host, Executor worker) {
            this.host = host;
            this.worker = worker;
        }

        void observeNotifications(Runnable observer) {
            notificationObserver = observer;
        }

        String[] notificationState() {
            String[] endpoints = discovery.snapshot();
            return new String[] {
                    status, endpoints[1], busy.get() ? "1" : "0",
                    Long.toString(pairingRevision.get()), completedStartupStatus, pairingSucceeded ? "1" : "0"
            };
        }

        void cancelPairing() {
            synchronized (credentialLock) {
                pairingCancellation.incrementAndGet();
            }
        }

        boolean requestDiscovery() {
            if (!host.areNotificationsEnabled()) {
                setStatus("Enable notifications for pairing from the system pairing-code window");
                return false;
            }
            try {
                host.startPairingService();
                return true;
            } catch (RuntimeException error) {
                setStatus("Cannot start background pairing: " + safeMessage(error));
                return false;
            }
        }

        void initialize() {
            String loaded = host.loadPairedGuid();
            pairedGuid = loaded == null ? "" : loaded;
            discovery.setPairedGuid(pairedGuid);
        }

        WirelessSnapshot snapshot() {
            String[] endpoints = discovery.snapshot();
            return new WirelessSnapshot(
                    status,
                    endpoints[1],
                    endpoints[3],
                    pairedGuid,
                    busy.get());
        }

        void pair(String endpointText, String code) {
            if (!busy.compareAndSet(false, true)) {
                setStatus("Another Wireless debugging operation is still running");
                return;
            }
            pairingSucceeded = false;
            completedStartupStatus = "";
            String[] endpoints = discovery.snapshot();
            String expectedGuid = endpointText != null
                    && endpointText.equals(endpoints[1]) ? endpoints[0] : "";
            long cancellation = pairingCancellation.get();
            setStatus("Pairing with Wireless debugging…");
            try {
                worker.execute(() -> {
                    try {
                        Endpoint endpoint = Endpoint.parse(endpointText);
                        AdbKeyMaterial identity = AdbKeyMaterial.loadOrCreate(host.keyDirectory());
                        String guid = host.pair(endpoint.host, endpoint.port, code, identity);
                        if (!expectedGuid.isEmpty() && !expectedGuid.equals(guid)) {
                            throw new IOException(
                                    "Pairing service identity does not match the returned device GUID");
                        }
                        synchronized (credentialLock) {
                            if (cancellation != pairingCancellation.get()) {
                                throw new IOException("Wireless debugging pairing was cancelled");
                            }
                            if (!host.savePairedGuid(guid)) {
                                throw new IOException(
                                        "Cannot save Wireless debugging pairing identity");
                            }
                            pairedGuid = guid;
                            discovery.setPairedGuid(guid);
                            pairingSucceeded = true;
                        }
                        if (host.isServerConnected()) {
                            setStatus("Paired with device " + guid);
                            return;
                        }
                        // Keep the same busy interval while switching from pairing to connect mDNS.
                        setStatus("Looking for paired device");
                        String address = host.awaitConnection(guid, () -> cancellation != pairingCancellation.get());
                        if (cancellation != pairingCancellation.get() || !guid.equals(pairedGuid)) {
                            setStatus("");
                        } else if (host.isServerConnected()) {
                            setStatus("Paired with device " + guid);
                        } else if (address == null || address.isEmpty()) {
                            completedStartupStatus = "Paired device not found";
                            setStatus(completedStartupStatus);
                        } else {
                            runStart(address, guid, true);
                        }
                    } catch (Exception e) {
                        if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                        if (pairingSucceeded) {
                            startFailed(e);
                        } else {
                            host.logError("Pairing failed", e);
                            setStatus("Pairing failed: " + safeMessage(e));
                        }
                    } finally {
                        busy.set(false);
                        notifyObserver();
                    }
                });
            } catch (RuntimeException error) {
                busy.set(false);
                setStatus("Pairing failed: " + safeMessage(error));
            }
        }

        void start(String endpointText) {
            if (!busy.compareAndSet(false, true)) return;
            completedStartupStatus = "";
            String[] endpoints = discovery.snapshot();
            String discoveredName = endpointText != null
                    && endpointText.equals(endpoints[3]) ? endpoints[2] : "";
            try {
                worker.execute(() -> {
                    try {
                        runStart(endpointText, discoveredName, false);
                    } finally {
                        busy.set(false);
                        notifyObserver();
                    }
                });
            } catch (RuntimeException error) {
                busy.set(false);
                completedStartupStatus = "Wireless start failed: " + safeMessage(error);
                setStatus(completedStartupStatus);
            }
        }

        private void runStart(String endpointText, String discoveredName, boolean ifStopped) {
            setStatus("Connecting to the paired Wireless debugging service…");
            try {
                if (pairedGuid.isEmpty()) {
                    throw new IOException("Pair this device before starting the server");
                }
                Endpoint endpoint = Endpoint.parse(endpointText);
                if (!discoveredName.isEmpty() && !pairedGuid.equals(discoveredName)) {
                    throw new IOException(
                            "Discovered connect service is not the paired device");
                }
                AdbKeyMaterial identity = AdbKeyMaterial.loadOrCreate(host.keyDirectory());
                File starter = host.starterFile();
                if (starter == null || !starter.isFile()) {
                    throw new IOException("Native starter binary is unavailable");
                }
                String command = buildStarterCommand(starter, host.appVersionCode(), ifStopped);
                WirelessAdbConnection.Result result = host.connectAndStart(
                        endpoint.host, endpoint.port, identity, command);
                String detail = result.stdout + result.stderr;
                if (result.exitCode != 0) {
                    throw new IOException("Start command exited " + result.exitCode
                            + (detail.isEmpty() ? "" : ": " + detail.trim()));
                }
                completedStartupStatus = "Wireless start command completed successfully"
                        + (detail.isEmpty() ? "" : "\n" + detail.trim());
                setStatus(completedStartupStatus);
                host.onStartSucceeded(endpoint.host, endpoint.port);
            } catch (WirelessAdbConnection.AdbPairingRequiredException e) {
                host.logError("Wireless start requires re-pairing", e);
                completedStartupStatus = "Pairing required: " + safeMessage(e);
                setStatus(completedStartupStatus);
            } catch (Exception e) {
                startFailed(e);
            }
        }

        private void startFailed(Exception e) {
            host.logError("Wireless start failed", e);
            completedStartupStatus = "Wireless start failed: " + safeMessage(e);
            setStatus(completedStartupStatus);
        }

        synchronized long currentGeneration() {
            return discoveryGeneration;
        }

        synchronized void resetDiscovery() {
            discoveryGeneration = discovery.reset();
            pairingRevision.incrementAndGet();
        }

        void clearCompletedStartupStatus() {
            completedStartupStatus = "";
        }

        void onServiceLost(long generation, String serviceName, boolean pairing) {
            discovery.lost(generation, serviceName, pairing);
            if (pairing) pairingRevision.incrementAndGet();
            notifyObserver();
        }

        void onServiceResolved(long generation, long ticket, String name,
                String endpoint, boolean pairing) {
            if (discovery.resolved(generation, ticket, name, endpoint, pairing)) {
                if (pairing) pairingRevision.incrementAndGet();
                if (busy.get() || (!pairing && !pairedGuid.isEmpty() && !pairedGuid.equals(name))) {
                    notifyObserver();
                } else {
                    setStatus("Discovered Wireless debugging service " + name);
                }
            }
        }

        void setStatus(String value) {
            if (value == null) value = "";
            status = value.length() <= MAX_STATUS ? value : value.substring(0, MAX_STATUS);
            notifyObserver();
        }

        private void notifyObserver() {
            Runnable observer = notificationObserver;
            if (observer != null) observer.run();
        }
    }

    static final class Endpoint {
        final String host;
        final int port;

        Endpoint(String host, int port) {
            this.host = host;
            this.port = port;
        }

        static Endpoint parse(String input) throws IOException {
            if (input == null) throw new IOException("Wireless ADB endpoint is empty");
            String value = input.trim();
            String host;
            String portText;
            if (value.startsWith("[")) {
                int end = value.indexOf(']');
                if (end <= 1 || end + 1 >= value.length() || value.charAt(end + 1) != ':') {
                    throw new IOException("Invalid bracketed Wireless ADB endpoint");
                }
                host = value.substring(1, end);
                portText = value.substring(end + 2);
            } else {
                int separator = value.lastIndexOf(':');
                if (separator <= 0 || value.indexOf(':') != separator) {
                    throw new IOException("Wireless ADB endpoint must use HOST:PORT");
                }
                host = value.substring(0, separator);
                portText = value.substring(separator + 1);
            }
            if (host.isEmpty() || host.indexOf('\0') >= 0) {
                throw new IOException("Invalid Wireless ADB host");
            }
            try {
                int port = Integer.parseInt(portText);
                if (port < 1 || port > 65535) throw new IOException("Invalid Wireless ADB port");
                return new Endpoint(host, port);
            } catch (NumberFormatException e) {
                throw new IOException("Invalid Wireless ADB port", e);
            }
        }

        static String format(String host, int port) {
            return (host.indexOf(':') >= 0 ? "[" + host + "]" : host) + ":" + port;
        }
    }
}
