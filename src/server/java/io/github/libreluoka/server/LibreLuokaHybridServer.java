package io.github.libreluoka.server;

// LibreLuoka privileged server entry point (launched via app_process as shell or root).
//
// Hosts the IShizukuService Binder implementation (WrapperBinder), manages client attach
// and grant state, dispatches User Services and IRemoteProcess children, and periodically
// delivers the service Binder to compatible client ShizukuProviders across active users.

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class LibreLuokaHybridServer {
    static boolean sTestRejectRemoteCopyFds;
    private static final String TAG = "LibreLuokaHybrid";
    static final String DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    static final String APPLICATION_DESCRIPTOR = "moe.shizuku.server.IShizukuApplication";
    static final String MANAGER_PACKAGE = "moe.shizuku.privileged.api";
    static final String MANAGER_AUTHORITY = "moe.shizuku.privileged.api.manager";
    static final String MANAGER_SHIZUKU_AUTHORITY = "moe.shizuku.privileged.api.shizuku";
    private static final int ROOT_UID = ServerMode.ROOT_UID;
    private static final int SHELL_UID = ServerMode.SHELL_UID;

    static final int CODE_TRANSACT_REMOTE = 1;
    static final int CODE_BIND_APPLICATION = 2;
    static final int CODE_GET_VERSION = 3;
    static final int CODE_GET_UID = 4;
    static final int CODE_CHECK_PERMISSION = 5;
    static final int CODE_NEW_PROCESS = 8;
    static final int CODE_GET_SELINUX_CONTEXT = 9;
    static final int CODE_GET_SYSTEM_PROPERTY = 10;
    static final int CODE_SET_SYSTEM_PROPERTY = 11;
    static final int CODE_ADD_USER_SERVICE = 12;
    static final int CODE_REMOVE_USER_SERVICE = 13;
    static final int CODE_LEGACY_ATTACH = 14;
    static final int CODE_REQUEST_PERMISSION = 15;
    static final int CODE_CHECK_SELF_PERMISSION = 16;
    static final int CODE_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE = 17;
    static final int CODE_ATTACH_APPLICATION = 18;
    static final int CODE_ATTACH_USER_SERVICE = 102;
    static final int CODE_USER_SERVICE_DESTROY = 16777115;
    static final long USER_SERVICE_DESTROY_GRACE_MS = 1000;

    // IShizukuApplication callback code for the permission result round trip.
    static final int CODE_DISPATCH_REQUEST_PERMISSION_RESULT = 3;

    // Manager-only codes (wire = AIDL + 1):
    static final int CODE_EXIT = 101;
    static final int CODE_CLEAR_AND_STOP = 120;
    static final int CODE_SCRIPT_RPC = 121;
    static final int CODE_DISPATCH_PACKAGE_CHANGED = 103;
    static final int CODE_IS_HIDDEN = 104;
    static final int CODE_DISPATCH_PERMISSION_RESULT = 105;
    static final int CODE_GET_FLAGS_FOR_UID = 106;
    static final int CODE_UPDATE_FLAGS_FOR_UID = 107;
    // LibreLuoka-specific manager extension: bounded server diagnostics (code 109).
    static final int CODE_GET_DIAGNOSTICS = 109;
    static final int CODE_GET_GRANT_SNAPSHOTS = 110;
    static final int CODE_UPDATE_GRANT_SNAPSHOT = 111;
    static final int CODE_MANAGER_HANDSHAKE = 112;
    // LibreLuoka-generated rish client protocol (project-defined base 113).
    static final int CODE_RISH_CREATE = 113;
    static final int CODE_RISH_RESIZE = 114;
    static final int CODE_RISH_EXIT_CODE = 115;
    static final int CODE_RISH_WRITE_STDIN = 118;
    static final int CODE_RISH_CLOSE_STDIN = 119;
    static final int RISH_STREAM_TRANSPORT_MAGIC = 1280461139;
    static final int RISH_STREAM_MAX_CHUNK = 8192;
    static final int RISH_STREAM_STDOUT = 1;
    static final int RISH_STREAM_STDERR = 2;

    // IShizukuServiceConnection callback codes (FIRST_CALL_TRANSACTION + 0/1).
    static final int CONN_CODE_CONNECTED = 1;
    static final int CONN_CODE_DIED = 2;
    static final String CONN_DESCRIPTOR = "moe.shizuku.server.IShizukuServiceConnection";

    static final int SERVER_VERSION = 13;
    static final int SERVER_PATCH_VERSION = 6;
    static final int LEGACY_SERVER_VERSION = 12;

    // Grant decision int constants (delegated to GrantStore).
    static final int DECISION_ALLOWED = GrantStore.DECISION_ALLOWED;
    static final int DECISION_DENIED = GrantStore.DECISION_DENIED;
    static final int DECISION_HIDDEN = GrantStore.DECISION_HIDDEN;

    // Grant flags int constants (delegated to GrantRecord).
    static final int FLAG_ALLOWED = GrantRecord.FLAG_ALLOWED;
    static final int FLAG_DENIED = GrantRecord.FLAG_DENIED;

    // Manager getFlagsForUid/updateFlagsForUid wire bits (delegated to GrantStore).
    static final int MANAGER_WIRE_FLAG_ALLOWED = GrantStore.MANAGER_WIRE_FLAG_ALLOWED;
    static final int MANAGER_WIRE_FLAG_DENIED = GrantStore.MANAGER_WIRE_FLAG_DENIED;
    static final int MANAGER_WIRE_FLAG_HIDDEN = GrantStore.MANAGER_WIRE_FLAG_HIDDEN;

    static final GrantStore sGrantStore = new GrantStore();

    // Initialized from the process's real UID at startup; shell and root grants are separate domains.
    static int sServerMode = -1;

    static final Binder sPermissionRequestLifetime = new Binder();
    static volatile IBinder sWrapperBinder = null;
    private static final java.util.concurrent.ExecutorService sRemoteCleanupExecutor =
            java.util.concurrent.Executors.newFixedThreadPool(4, runnable -> {
                Thread thread = new Thread(runnable, "libreluoka-child-cleanup");
                thread.setDaemon(true);
                return thread;
            });
    static final OwnedChildController sRemoteProcesses =
            new OwnedChildController(sRemoteCleanupExecutor);
    static final OwnedChildController.OwnerToken sLocalRishOwner = sRemoteProcesses.newOwner();

    // Derived from CLASSPATH / java.class.path at startup so User Service processes
    // can locate LibreLuokaStarter regardless of where the server DEX was deployed.
    static volatile String sServerDexPath = null;

    static final BoundedSerialExecutor sManagerRequestExecutor =
            new BoundedSerialExecutor(16, "libreluoka-manager-request");
    static final int MAX_PENDING_PERMISSION_REQUESTS_PER_CLIENT = 8;
    static final int MAX_PENDING_PERMISSION_REQUESTS_GLOBAL = 64;
    private static final long PERMISSION_CALLBACK_GRACE_MS = 500;
    static volatile long sPermissionRequestTimeoutNanos =
            ServerConfig.DEFAULT_PERMISSION_REQUEST_TIMEOUT_NANOS;
    static final ScheduledExecutorService sPermissionRequestScheduler =
            new ScheduledThreadPoolExecutor(1, task -> {
                Thread thread = new Thread(task, "libreluoka-permission-timeout");
                thread.setDaemon(true);
                return thread;
            });
    static final SecureRandom sPermissionRequestRandom = new SecureRandom();
    private static final PendingPermissionRequestStore.Limiter sPermissionRequestLimiter =
            new PendingPermissionRequestStore.Limiter(MAX_PENDING_PERMISSION_REQUESTS_GLOBAL);

    // Pinned at server startup, then revalidated against PackageManager for every
    // privileged app call. Resolution failure never retains a fallback identity.
    static final ManagerIdentity sManagerIdentity = new ManagerIdentity();
    static final PackageIdentityResolver sPackageIdentityResolver =
            new PackageIdentityResolver(
                    new PackageIdentityResolver.PackageSource() {
                        @Override
                        public List<String> packagesForUid(int uid) {
                            return ServerPackageManager.packagesForUid(
                                    uid, LibreLuokaHybridServer::log);
                        }

                        @Override
                        public String signingDigest(String packageName, int userId) {
                            return ServerPackageManager.getSigningDigest(
                                    packageName, userId, LibreLuokaHybridServer::log);
                        }

                        @Override
                        public int packageUid(String packageName, int userId) throws Exception {
                            return ServerPackageManager.getPackageUid(packageName, userId);
                        }

                        @Override
                        public String packageClasspath(String packageName, int userId) {
                            return ServerPackageManager.getPackageClasspath(
                                    packageName, userId, LibreLuokaHybridServer::log);
                        }
                    },
                    LibreLuokaHybridServer::log);

    private static final String DEFAULT_GRANTS_PATH =
            "/data/local/tmp/libreluoka_grants_persist.txt";
    private static String sGrantsPersistPath = DEFAULT_GRANTS_PATH;

    private static final int MAX_DIAGNOSTIC_LOG_CHARS = 65536;
    private static final StringBuilder sDiagnosticLog = new StringBuilder();

    private static GrantPersistence sGrantPersistence;
    static DurableGrantController sDurableGrantController;
    private static final Object sBootstrapLock = new Object();
    private static volatile boolean sManagerIdentityInitialized = false;
    private static volatile boolean sGrantsLoaded = false;

    private static volatile ServerConfig sActiveConfig;
    private static volatile IBinder sActiveServerBinder;

    static final ScheduledExecutorService sUserServiceScheduler =
            new ScheduledThreadPoolExecutor(1, r -> {
                Thread t = new Thread(r, "libreluoka-user-service-scheduler");
                t.setDaemon(true);
                return t;
            });

    static final UserServiceController<IBinder, IBinder, ProcessGroup> sUserServices =
            new UserServiceController<>(
                    sUserServiceScheduler,
                    30,
                    TimeUnit.SECONDS,
                    UserServiceTransactions::retireUserService,
                    IBinder::pingBinder);

    private static final ClientRegistry.DeathLinker<IBinder> sBinderDeathLinker =
            new ClientRegistry.DeathLinker<IBinder>() {
                @Override
                public Object linkToDeath(IBinder callback, Runnable onDeath) throws Exception {
                    IBinder.DeathRecipient recipient = onDeath::run;
                    callback.linkToDeath(recipient, 0);
                    return recipient;
                }

                @Override
                public void unlinkToDeath(IBinder callback, Object token) {
                    if (token instanceof IBinder.DeathRecipient) {
                        callback.unlinkToDeath((IBinder.DeathRecipient) token, 0);
                    }
                }
            };

    // Active rish PTY sessions keyed by exact "uid:pid" for cleanup on disconnect,
    // revocation, or server shutdown.
    static final ConcurrentHashMap<String, RishSession> sRishSessions = new ConcurrentHashMap<>();

    static final ClientRegistry<IBinder> sClientRegistry = new ClientRegistry<>(
            sRemoteProcesses,
            sBinderDeathLinker,
            MAX_PENDING_PERMISSION_REQUESTS_PER_CLIENT,
            () -> sPermissionRequestTimeoutNanos,
            System::nanoTime,
            sPermissionRequestLimiter,
            LibreLuokaHybridServer::removeRishSession,
            LibreLuokaHybridServer::log);

    static final ClientAccessPolicy<IBinder> sClientAccessPolicy =
            new ClientAccessPolicy<>(
                    sClientRegistry,
                    sGrantStore,
                    () -> sDurableGrantController,
                    sRemoteProcesses,
                    sUserServices,
                    sManagerIdentity,
                    MANAGER_PACKAGE,
                    LibreLuokaHybridServer::resolveInstalledManagerIdentity,
                    () -> sServerMode,
                    LibreLuokaHybridServer::removeRishSession,
                    LibreLuokaHybridServer::log);

    static String clientKey(int uid, int pid) {
        return ClientRegistry.keyOf(uid, pid);
    }

    static ClientRegistry.ClientRecord<IBinder> findExactClient(int uid, int pid) {
        return sClientRegistry.findExact(uid, pid);
    }

    static ClientRegistry.ClientRecord<IBinder> requireAttachedClient(int uid, int pid) {
        return sClientAccessPolicy.requireAttachedClient(uid, pid);
    }

    static ClientRegistry.ClientRecord<IBinder> requireAllowedClient(int uid, int pid) {
        return sClientAccessPolicy.requireAllowedClient(uid, pid);
    }

    static void enforceCallingPermission() {
        int callingUid = Binder.getCallingUid();
        if (callingUid != Process.myUid()) {
            requireAllowedClient(callingUid, Binder.getCallingPid());
        }
    }

    static void removeRishSession(int uid, int pid) {
        RishSession session = sRishSessions.remove(clientKey(uid, pid));
        destroyRishSessionQuietly(session);
    }

    static void destroyRishSessionQuietly(RishSession session) {
        if (session == null) return;
        if (!sRemoteProcesses.destroyChild(session)) {
            session.cleanup(true);
        }
    }

    static void cleanupAllRishSessions() {
        for (String key : new ArrayList<>(sRishSessions.keySet())) {
            RishSession session = sRishSessions.remove(key);
            destroyRishSessionQuietly(session);
        }
    }

    static void enforceIdentityQueryPermission() {
        int callingUid = Binder.getCallingUid();
        int callingPid = Binder.getCallingPid();
        if (callingPid == Process.myPid() || isCurrentManagerUid(callingUid)) return;
        requireAllowedClient(callingUid, callingPid);
    }

    static ClientRegistry.Registration<IBinder> registerClient(int uid, int pid,
            int userId, String packageName, String signingDigest, int apiVersion,
            IBinder callback) throws android.os.RemoteException {
        try {
            return sClientRegistry.register(uid, pid, userId, packageName, signingDigest,
                    apiVersion, callback);
        } catch (android.os.RemoteException | RuntimeException error) {
            throw error;
        } catch (ClientRegistry.RetiringException error) {
            throw new android.os.RemoteException(error.getMessage());
        } catch (Exception error) {
            throw new android.os.RemoteException(error.getMessage());
        }
    }

    static void retireClientRecord(ClientRegistry.ClientRecord<IBinder> record,
            boolean unlinkDeath) {
        sClientRegistry.retire(record, unlinkDeath);
    }

    static void resetReplyForException(Parcel reply, Exception error) {
        if (reply == null) return;
        reply.setDataSize(0);
        reply.setDataPosition(0);
        reply.writeException(error instanceof RuntimeException
                ? (RuntimeException) error : new IllegalStateException(error));
    }

    static String currentSelinuxContext() {
        try (BufferedReader reader = new BufferedReader(
                new FileReader("/proc/self/attr/current"))) {
            String context = reader.readLine();
            if (context != null) {
                int terminator = context.indexOf('\0');
                if (terminator >= 0) context = context.substring(0, terminator);
            }
            if (context != null && !context.isEmpty()) return context;
        } catch (IOException error) {
            log("unable to read current SELinux context: " + error.getMessage());
        }
        return "";
    }

    static void persistGrantForUidWithIdentity(int userId, int uid, int flags) {
        persistGrantForUidWithIdentity(userId, uid, flags, 0);
    }

    static void persistGrantForUidWithIdentity(int userId, int uid, int flags, long retryAfter) {
        java.util.List<GrantRecord> records = sPackageIdentityResolver.resolveGrantRecordsForUid(
                userId, uid, sServerMode, flags, sClientRegistry.values());
        if (retryAfter != 0) {
            records.replaceAll(r -> new GrantRecord(r.userId, r.uid, r.packageName,
                    r.signingDigest, r.serverMode, r.flags, retryAfter));
        }
        for (GrantRecord record : records) {
            log("persistGrantForUidWithIdentity: uid=" + uid + " pkg=" + record.packageName
                    + " digest=" + record.signingDigest + " flags=" + flags);
        }
        try {
            sDurableGrantController.replaceForUidMode(userId, uid, sServerMode, records);
        } catch (IOException e) {
            throw new IllegalStateException("durable grant commit failed", e);
        }
    }

    static void clearGrantForUidMode(int userId, int uid) {
        try {
            sDurableGrantController.replaceForUidMode(
                    userId, uid, sServerMode, Collections.emptyList());
        } catch (IOException e) {
            throw new IllegalStateException("durable grant clear failed", e);
        }
    }

    static void enforceManagerPermission() {
        int callingUid = Binder.getCallingUid();
        int callingPid = Binder.getCallingPid();
        if (callingPid == Process.myPid()) return;
        if (isShellOrRootUid(callingUid)) return;
        if (isCurrentManagerUid(callingUid)) return;
        throw new SecurityException("caller uid " + callingUid
                + " is not the current trusted manager uid "
                + sManagerIdentity.trustedUid());
    }

    static boolean isShellOrRootUid(int uid) {
        return uid == SHELL_UID || uid == ROOT_UID;
    }

    // Dispatches IShizukuService client, manager, and rish transactions to domain handlers.
    static class WrapperBinder extends Binder {
        WrapperBinder() {
            attachInterface(null, DESCRIPTOR);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws android.os.RemoteException {
            ClassLoader classLoader = getClass().getClassLoader();
            if (code == CODE_TRANSACT_REMOTE) {
                return RemoteProcessTransactions.handleTransactRemote(this, data, reply, flags);
            }
            if (code == CODE_NEW_PROCESS) {
                return RemoteProcessTransactions.handleNewProcess(data, reply);
            }
            if (code == CODE_ADD_USER_SERVICE) {
                return UserServiceTransactions.handleAddUserService(classLoader, data, reply);
            }
            if (code == CODE_REMOVE_USER_SERVICE) {
                return UserServiceTransactions.handleRemoveUserService(classLoader, data, reply);
            }
            if (code == CODE_ATTACH_USER_SERVICE) {
                return UserServiceTransactions.handleAttachUserService(classLoader, data, reply);
            }
            if (code == CODE_LEGACY_ATTACH) {
                return AttachTransactions.handleLegacyAttach(data, reply);
            }
            if (code == CODE_ATTACH_APPLICATION) {
                return AttachTransactions.handleAttachApplication(classLoader, data, reply);
            }
            if (code == CODE_CHECK_SELF_PERMISSION) {
                return AttachTransactions.handleCheckSelfPermission(data, reply);
            }
            if (code == CODE_REQUEST_PERMISSION) {
                return AttachTransactions.handleRequestPermission(data, reply);
            }
            if (code == CODE_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE) {
                return AttachTransactions.handleShouldShowRequestPermissionRationale(data, reply);
            }
            if (code == CODE_CHECK_PERMISSION) {
                return AttachTransactions.handleCheckPermission(data, reply);
            }
            if (code == CODE_GET_VERSION) {
                return AttachTransactions.handleGetVersion(data, reply);
            }
            if (code == CODE_GET_UID) {
                return AttachTransactions.handleGetUid(data, reply);
            }
            if (code == CODE_GET_SELINUX_CONTEXT) {
                return AttachTransactions.handleGetSelinuxContext(data, reply);
            }
            if (code == CODE_GET_SYSTEM_PROPERTY) {
                return AttachTransactions.handleGetSystemProperty(data, reply);
            }
            if (code == CODE_SET_SYSTEM_PROPERTY) {
                return AttachTransactions.handleSetSystemProperty(data, reply);
            }
            if (code == CODE_RISH_CREATE) {
                return RishTransactions.handleRishCreate(data, reply, flags);
            }
            if (code == CODE_RISH_RESIZE) {
                return RishTransactions.handleRishResize(data, reply);
            }
            if (code == CODE_RISH_EXIT_CODE) {
                return RishTransactions.handleRishExitCode(data, reply);
            }
            if (code == CODE_RISH_WRITE_STDIN) {
                return RishTransactions.handleRishWriteStdin(data, reply, flags);
            }
            if (code == CODE_RISH_CLOSE_STDIN) {
                return RishTransactions.handleRishCloseStdin(data, reply, flags);
            }
            if (code == CODE_MANAGER_HANDSHAKE) {
                return ManagerTransactions.handleManagerHandshake(data, reply);
            }
            if (code == CODE_SCRIPT_RPC) {
                return ScriptRpcTransactions.handleScriptRpc(data, reply, flags);
            }
            if (code == CODE_EXIT || code == CODE_CLEAR_AND_STOP) {
                return ManagerTransactions.handleExit(data, reply, code == CODE_CLEAR_AND_STOP);
            }
            if (code == CODE_IS_HIDDEN) {
                return ManagerTransactions.handleIsHidden(data, reply);
            }
            if (code == CODE_DISPATCH_PERMISSION_RESULT) {
                return ManagerTransactions.handleDispatchPermissionResult(
                        classLoader, data, reply, flags);
            }
            if (code == CODE_GET_FLAGS_FOR_UID) {
                return ManagerTransactions.handleGetFlagsForUid(data, reply);
            }
            if (code == CODE_UPDATE_FLAGS_FOR_UID) {
                return ManagerTransactions.handleUpdateFlagsForUid(data, reply);
            }
            if (code == CODE_GET_DIAGNOSTICS) {
                return ManagerTransactions.handleGetDiagnostics(data, reply);
            }
            if (code == CODE_GET_GRANT_SNAPSHOTS) {
                return ManagerTransactions.handleGetGrantSnapshots(data, reply);
            }
            if (code == CODE_UPDATE_GRANT_SNAPSHOT) {
                return ManagerTransactions.handleUpdateGrantSnapshot(data, reply);
            }
            if (code == CODE_DISPATCH_PACKAGE_CHANGED) {
                return ManagerTransactions.handleDispatchPackageChanged(data, reply);
            }
            return super.onTransact(code, data, reply, flags);
        }
    }

    static void log(String msg) {
        String line = TAG + ": " + msg;
        synchronized (sDiagnosticLog) {
            sDiagnosticLog.append(System.currentTimeMillis()).append(' ').append(line).append('\n');
            int excess = sDiagnosticLog.length() - MAX_DIAGNOSTIC_LOG_CHARS;
            if (excess > 0) sDiagnosticLog.delete(0, excess);
        }
        System.out.println(line);
    }

    static String serverDiagnostics() {
        Runtime runtime = Runtime.getRuntime();
        String log;
        synchronized (sDiagnosticLog) {
            log = sDiagnosticLog.toString();
        }
        String build = System.getenv("LUOKA_SERVER_BUILD");
        String buildSegment = (build != null && !build.isEmpty()) ? " build=" + build : "";
        return "server pid=" + Process.myPid()
                + " uid=" + Process.myUid()
                + " mode=" + ServerMode.nameOf(sServerMode)
                + buildSegment
                + " launch=" + (Process.myUid() == 0 ? "root" :
                        "wireless".equals(System.getenv("LUOKA_START_METHOD")) ? "wireless" : "computer")
                + " clients=" + sClientRegistry.size()
                + " pendingPermissions=" + sPermissionRequestLimiter.size()
                + " remoteProcesses=" + sRemoteProcesses.size()
                + " " + RemoteProcessBinder.WAITS.diagnostics()
                + " completedRemoteEndpoints=" + sRemoteProcesses.completedSize()
                + " userServices=" + sUserServices.size()
                + " memoryBytes={used=" + (runtime.totalMemory() - runtime.freeMemory())
                + ",total=" + runtime.totalMemory()
                + ",max=" + runtime.maxMemory() + "}\n"
                + log;
    }

    private static void waitForSystemServices() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            boolean pmReady = ServerPackageManager.isPackageServiceAvailable();
            boolean amReady = false;
            try {
                amReady = getActivityManager() != null;
            } catch (Exception ignored) {
            }
            if (pmReady && amReady) return;
            try {
                Thread.sleep(250);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        log("system services still starting after wait; continuing with deferred bootstrap");
    }

    private static void ensureBootstrappedIfNeeded() {
        if (sManagerIdentityInitialized && sGrantsLoaded) return;
        synchronized (sBootstrapLock) {
            if (!ServerPackageManager.isPackageServiceAvailable()) return;
            if (!sManagerIdentityInitialized) {
                refreshManagerIdentity();
                sManagerIdentityInitialized = true;
            }
            if (!sGrantsLoaded && sGrantPersistence != null) {
                try {
                    java.io.File persistFile = new java.io.File(sGrantsPersistPath);
                    if (persistFile.exists()) {
                        if (!loadGrantsFile()) return;
                        log("loaded persistent grants from " + sGrantsPersistPath);
                    }
                    sGrantsLoaded = true;
                } catch (IOException error) {
                    log("deferred grant load failed: " + error.getMessage());
                }
            }
        }
    }

    private static void refreshManagerIdentity() {
        if (sManagerIdentity.refresh(LibreLuokaHybridServer::resolveInstalledManagerIdentity)) {
            log("manager identity resolved: package=" + MANAGER_PACKAGE
                    + " uid=" + sManagerIdentity.trustedUid());
        } else {
            log("manager identity resolve failed; app control plane disabled");
        }
    }

    private static ManagerIdentity.Resolved resolveInstalledManagerIdentity() throws Exception {
        return ServerPackageManager.resolveInstalledManagerIdentity(MANAGER_PACKAGE);
    }

    private static boolean isCurrentManagerUid(int uid) {
        return sManagerIdentity.isCurrent(uid,
                LibreLuokaHybridServer::resolveInstalledManagerIdentity);
    }

    static void requestProviderRedelivery() {
        ServerConfig config = sActiveConfig;
        IBinder binder = sActiveServerBinder;
        if (config == null || binder == null) return;
        try {
            Object activityService = getActivityManager();
            deliverConfiguredBinders(activityService, binder, config);
            log("provider redelivery requested after package change");
        } catch (Exception error) {
            log("provider redelivery request failed: " + error.getMessage());
        }
    }

    static Object getActivityManager() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        return sm.getMethod("getService", String.class).invoke(null, "activity");
    }

    static int checkDecisionForUid(int userId, int uid) {
        return sPackageIdentityResolver.checkDecisionForUid(
                userId, uid, sServerMode, sClientRegistry.values(), sGrantStore);
    }

    static void revokeCleanup(int userId, int uid) {
        List<String> uidPackages = sPackageIdentityResolver.packagesForUid(uid);
        sClientAccessPolicy.revokeUid(
                userId, uid, uidPackages,
                LibreLuokaHybridServer::awaitPermissionCallbackGrace,
                LibreLuokaHybridServer::forceStopPackage);
        log("revokeCleanup: uid=" + uid + " packages=" + uidPackages);
    }

    static void revokeCleanupForPackage(int userId, int uid, String packageName) {
        sClientAccessPolicy.revokePackage(
                userId, uid, packageName,
                LibreLuokaHybridServer::awaitPermissionCallbackGrace,
                LibreLuokaHybridServer::forceStopPackage);
        log("revokeCleanupForPackage: uid=" + uid + " package=" + packageName);
    }

    private static void awaitPermissionCallbackGrace() {
        try {
            Thread.sleep(PERMISSION_CALLBACK_GRACE_MS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    static void forceStopPackage(String packageName, int userId) {
        if (!LibreLuokaProviderDelivery.forceStopPackage(packageName, userId)) {
            log("forceStopPackage failed for " + packageName + " user=" + userId);
        }
    }

    private static void deliverConfiguredBinders(
            Object activityService, IBinder serverBinder, ServerConfig config) {
        List<Integer> userIds = LibreLuokaProviderDelivery.getUserIds();
        int delivered = 0;
        int attempts = 0;
        for (int userId : userIds) {
            LinkedHashSet<String> authorities = new LinkedHashSet<>();
            authorities.add(MANAGER_SHIZUKU_AUTHORITY);
            authorities.addAll(config.explicitAuthorities);
            if (config.deliverAllCompatibleClients) {
                authorities.addAll(
                        LibreLuokaProviderDelivery.scanCompatibleProviderAuthorities(userId));
            }
            for (String authority : authorities) {
                if (authority == null || authority.isEmpty()) continue;
                attempts++;
                if (LibreLuokaProviderDelivery.deliverToAuthority(
                        activityService, serverBinder, authority, userId)) {
                    delivered++;
                }
            }
        }
        log("sendBinder delivery pass complete: " + delivered + "/" + attempts
                + " (users=" + userIds + ")");
    }

    private static boolean loadGrantsFile() throws IOException {
        GrantPersistence.LoadResult result = sGrantPersistence.load(sServerMode);
        if (!ServerPackageManager.isPackageServiceAvailable()) {
            log("package service unavailable; deferring grant pruning and keeping persisted grants");
            return false;
        }
        List<GrantRecord> currentRecords = sGrantPersistence.pruneInvalid(
                sPackageIdentityResolver::isCurrentGrantIdentity);
        sGrantStore.loadAll(currentRecords);
        int staleRecords = result.records.size() - currentRecords.size();
        log("grants file: loaded " + currentRecords.size() + " durable grant(s), discarded "
                + result.discardedOneTimeRecords + " one-time and "
                + result.discardedInsecureIdentityRecords + " insecure identity and "
                + result.discardedMalformedRecords + " malformed and "
                + staleRecords + " stale identity grant(s)");
        return true;
    }

    private static String deriveServerDexPath() {
        String[] sources = {
            System.getenv("CLASSPATH"),
            System.getProperty("java.class.path"),
        };
        for (String source : sources) {
            if (source == null || source.isEmpty()) continue;
            for (String entry : source.split(java.io.File.pathSeparator)) {
                if (entry == null || entry.isEmpty()) continue;
                java.io.File f = new java.io.File(entry);
                if (f.isFile()) {
                    return f.getAbsolutePath();
                }
            }
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        int processUid = Process.myUid();
        sServerMode = ServerMode.fromUid(processUid);
        log("server identity -> uid=" + processUid
                + " mode=" + ServerMode.nameOf(sServerMode));

        sServerDexPath = deriveServerDexPath();
        log("server dex path -> " + sServerDexPath);

        log("loading native library");
        NativeLibrary.ensureLoaded();

        IBinder serverBinder = new WrapperBinder();
        sWrapperBinder = serverBinder;
        log("wrapper binder -> " + serverBinder);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            cleanupAllRishSessions();
            sRemoteProcesses.cleanupAll();
            sUserServices.shutdown();
            sManagerRequestExecutor.close();
            sPermissionRequestScheduler.shutdownNow();
        }, "libreluoka-shutdown"));

        ServerConfig config = ServerConfig.parse(args, LibreLuokaHybridServer::log);
        sTestRejectRemoteCopyFds = config.testRejectRemoteCopyFds;
        sPermissionRequestTimeoutNanos = config.permissionRequestTimeoutNanos;
        sGrantsPersistPath = GrantSource.select(
                new java.io.File(DEFAULT_GRANTS_PATH), config.grantsFile).getPath();
        log("delivery config: all=" + config.deliverAllCompatibleClients
                + " authorities=" + config.explicitAuthorities
                + " redeliverMs=" + config.redeliverIntervalMs
                + " permissionTimeoutMs="
                + TimeUnit.NANOSECONDS.toMillis(config.permissionRequestTimeoutNanos)
                + " grants=" + sGrantsPersistPath);
        if (config.failPersistence) {
            sGrantPersistence = new GrantPersistence(
                    new java.io.File(sGrantsPersistPath), (temporary, target) -> {
                        throw new java.io.IOException("injected persistent grant failure");
                    });
            log("persistence failure injection enabled");
        } else {
            sGrantPersistence = new GrantPersistence(
                    new java.io.File(sGrantsPersistPath));
        }
        sDurableGrantController = new DurableGrantController(sGrantPersistence, sGrantStore);

        waitForSystemServices();
        ensureBootstrappedIfNeeded();

        sActiveConfig = config;
        sActiveServerBinder = serverBinder;
        Thread redeliveryThread = ProviderRedeliveryLoop.start(
                config.redeliverIntervalMs,
                true,
                LibreLuokaHybridServer::getActivityManager,
                currentActivityService -> {
                    ensureBootstrappedIfNeeded();
                    deliverConfiguredBinders(currentActivityService, serverBinder, config);
                },
                LibreLuokaHybridServer::log);

        log("server running; pid=" + Process.myPid() + " uid=" + Process.myUid());
        try {
            Thread.sleep(Long.MAX_VALUE);
        } catch (InterruptedException e) {
            // exit
        }

        redeliveryThread.interrupt();
        cleanupAllRishSessions();
        sRemoteProcesses.cleanupAll();
        sUserServices.shutdown();
        sManagerRequestExecutor.close();
        sPermissionRequestScheduler.shutdownNow();
        log("exiting");
    }
}
