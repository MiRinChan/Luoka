package io.github.libreluoka.naruru;

import io.github.libreluoka.naruru.scripts.ScriptBus;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import rikka.shizuku.Shizuku;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Static Java facade between the Compose ViewModel/Activities and privileged Android services.
 *
 * <p>Owns the single serialized {@code backendExecutor} so Binder grant updates and snapshot
 * refreshes never reorder, manages the server IBinder connection and pending permission
 * queue, and delegates asset extraction, system UI, and app label resolution
 * to dedicated helpers.
 */
public class NaruruBridge {
    private static final String TAG = "NaruruBridge";

    // Manager wire flag bits (must match libreluoka::permission_gate.hpp).
    public static final int WIRE_FLAG_ALLOWED = GrantDecisionState.VALUE_ALLOWED;
    public static final int WIRE_FLAG_DENIED = GrantDecisionState.VALUE_DENIED;
    public static final int WIRE_FLAG_HIDDEN = 8;
    public static final int WIRE_FLAG_UNKNOWN = 0;
    public static final int WIRE_FLAG_MASK = WIRE_FLAG_ALLOWED | WIRE_FLAG_DENIED | WIRE_FLAG_HIDDEN;

    // Local snapshot states for UI rendering (NOT the wire encoding).
    public static final int SNAPSHOT_UNKNOWN = -1;
    public static final int SNAPSHOT_ALLOWED = 0;
    public static final int SNAPSHOT_DENIED = 1;

    static final class BinderCache {
        private final Object binderLock = new Object();
        private IBinder serverBinder;

        IBinder acquire(boolean refresh, java.util.function.Supplier<IBinder> handshake) {
            synchronized (binderLock) {
                if (refresh || serverBinder == null || !serverBinder.isBinderAlive())
                    serverBinder = handshake.get();
                return serverBinder;
            }
        }

        void clear() {
            synchronized (binderLock) {
                serverBinder = null;
            }
        }
    }

    private static final BinderCache binders = new BinderCache();
    private static volatile String backendConnectionError = "";
    private static boolean initialized = false;

    static final ScheduledExecutorService backendExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "naruru-backend");
        thread.setDaemon(true);
        return thread;
    });

    private static final AtomicBoolean statusRefreshInFlight = new AtomicBoolean(false);
    private static final AtomicBoolean appRefreshInFlight = new AtomicBoolean(false);
    private static final AtomicInteger appRefreshGeneration = new AtomicInteger(0);

    private static volatile Context appContext = null;
    private static volatile boolean snapshotConnected = false;
    private static volatile int snapshotVersion = -1;
    private static volatile int snapshotUid = -1;
    private static volatile String snapshotSELinuxContext = "";
    private static volatile String snapshotDiagnostics = "";
    private static volatile String[] authorizedAppSnapshots;
    static final class ScanBackoff {
        private static final long[] DELAYS = {2000L, 6000L, 15000L};
        private volatile long nextAllowed;
        private int failures;

        synchronized void reset() {
            failures = 0;
            nextAllowed = 0;
        }

        synchronized void failed(long now) {
            nextAllowed = failures < DELAYS.length ? now + DELAYS[failures++] : Long.MAX_VALUE;
        }

        boolean allows(long now) {
            return now >= nextAllowed;
        }
    }

    private static final ScanBackoff scanBackoff = new ScanBackoff();
    private static volatile long lastAppRefreshMs = 0;
    private static final GrantDecisionState grantDecisions = new GrantDecisionState();
    private static final PermissionRequestStore permissionRequests = new PermissionRequestStore();
    private static final AtomicInteger visiblePermissionDialogs = new AtomicInteger();
    private static final AtomicBoolean permissionDialogLaunchPending = new AtomicBoolean();
    private static final AtomicReference<String> startupLog = new AtomicReference<>("");

    // Shizuku transaction codes (from protocol.hpp).
    private static final int TRANSACTION_getVersion = 3;
    private static final int TRANSACTION_getUid = 4;
    private static final int TRANSACTION_getSELinuxContext = 9;
    private static final int TRANSACTION_exit = 101;
    private static final int TRANSACTION_dispatchPackageChanged = 103;
    private static final int TRANSACTION_dispatchPermissionConfirmationResult = 105;
    private static final int TRANSACTION_updateFlagsForUid = 107;
    // Manager only. No path argument. The server removes the three deployed binaries,
    // reports whether cleanup succeeded and stops. Never fall back to exit on older servers.
    private static final int TRANSACTION_clearAndStop = 120;
    private static final int TRANSACTION_scriptRpc = 121;
    private static final int TRANSACTION_getDiagnostics = 109;
    private static final int TRANSACTION_getGrantSnapshots = 110;
    private static final int TRANSACTION_updateGrantSnapshot = 111;

    private static final String KEY_REQUEST_PERMISSION_REPLY_ALLOWED =
            "shizuku:request-permission-reply-allowed";
    private static final String KEY_REQUEST_PERMISSION_REPLY_IS_ONETIME =
            "shizuku:request-permission-reply-is-onetime";
    private static final String KEY_REQUEST_TOKEN = "libreluoka:request-token";
    private static final String DESCRIPTOR = "moe.shizuku.server.IShizukuService";

    public static void dispatchPackageChangedAsync(Intent source, Runnable done) {
        backendExecutor.execute(() -> {
            Parcel data = Parcel.obtain();
            try {
                IBinder binder = refreshServerBinder();
                if (binder == null) return;
                Intent sanitized = new Intent(source.getAction());
                sanitized.setData(source.getData());
                sanitized.putExtra("android.intent.extra.UID",
                        source.getIntExtra("android.intent.extra.UID", -1));
                sanitized.putExtra("android.intent.extra.REPLACING",
                        source.getBooleanExtra("android.intent.extra.REPLACING", false));
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(1);
                sanitized.writeToParcel(data, 0);
                binder.transact(TRANSACTION_dispatchPackageChanged, data, null,
                        IBinder.FLAG_ONEWAY);
            } catch (Exception e) {
                Log.e(TAG, "dispatchPackageChanged failed", e);
            } finally {
                data.recycle();
                done.run();
            }
        });
    }

    // ---- Permission request queue ----

    public static PermissionRequest enqueuePermissionRequest(int uid, int pid, int userId,
            String packageName, String signingDigest, int requestCode, int serverMode,
            String requestToken) {
        return permissionRequests.enqueue(userId, uid, pid, requestCode, serverMode,
                packageName, signingDigest, requestToken);
    }

    public static PermissionRequest getRequest(int presentationId, String nonce) {
        return permissionRequests.findPresentation(presentationId, nonce);
    }

    static PermissionRequest restorePermissionRequest(int userId, int uid, int pid,
            int requestCode, int serverMode, String packageName, String signingDigest,
            String requestToken, int presentationId, String presentationNonce) {
        return permissionRequests.restore(userId, uid, pid, requestCode, serverMode,
                packageName, signingDigest, requestToken, presentationId, presentationNonce);
    }

    static void cancelPendingPermissionRequests() {
        for (PermissionRequest request : permissionRequests.removeAll()) {
            request.cancel();
        }
    }

    public static boolean hasPendingPermissionRequest() {
        return permissionRequests.peek() != null;
    }

    public static boolean isOldestPendingRequest(PermissionRequest request) {
        PermissionRequest oldest = permissionRequests.peek();
        return request != null && oldest != null
                && request.presentationId == oldest.presentationId
                && request.presentationNonce.equals(oldest.presentationNonce);
    }

    public static PermissionRequest completeRequestAndGetNext(int presentationId, String nonce) {
        return permissionRequests.removePresentationAndPeek(presentationId, nonce);
    }

    static PermissionRequest withdrawPermissionRequest(PermissionRequest request) {
        return permissionRequests.withdraw(request);
    }

    public static void onPermissionDialogCreated() {
        visiblePermissionDialogs.incrementAndGet();
        permissionDialogLaunchPending.set(false);
    }

    public static void onPermissionDialogDestroyed() {
        visiblePermissionDialogs.updateAndGet(count -> Math.max(0, count - 1));
    }

    public static void showPendingRequestDialogIfAny(Activity activity) {
        if (activity == null) return;
        PermissionRequest req = permissionRequests.peek();
        if (req == null) return;
        if (visiblePermissionDialogs.get() != 0
                || !permissionDialogLaunchPending.compareAndSet(false, true)) return;
        try {
            Intent intent = new Intent(activity, PermissionDialogActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PermissionRequestIntent.put(intent, req);
            activity.startActivity(intent);
            Log.i(TAG, "showPendingRequestDialogIfAny: launched dialog for "
                    + req.packageName + " uid=" + req.uid);
        } catch (Exception e) {
            permissionDialogLaunchPending.set(false);
            Log.w(TAG, "showPendingRequestDialogIfAny failed", e);
        }
    }

    // ---- Lifecycle & auto-refresh ----

    public static void init() {
        if (initialized) return;
        initialized = true;

        com.topjohnwu.superuser.Shell.setDefaultBuilder(
                com.topjohnwu.superuser.Shell.Builder.create().setTimeout(15)
        );

        Shizuku.addBinderReceivedListener(() -> {
            Log.i(TAG, "Binder received from Shizuku");
            backendExecutor.execute(() -> {
                resetBackendState();
                queueStatusRefresh();
            });
        });

        Shizuku.addBinderDeadListener(() -> {
            Log.i(TAG, "Binder dead");
            backendExecutor.execute(NaruruBridge::resetBackendState);
        });

        if (Shizuku.pingBinder()) {
            Log.i(TAG, "Binder already available");
        }
        queueStatusRefresh();
    }

    private static void resetBackendState() {
        ScriptBus.status(false, -1, "");
        binders.clear();
        authorizedAppSnapshots = null;
        snapshotConnected = false;
        snapshotVersion = -1;
        snapshotUid = -1;
        snapshotSELinuxContext = "";
        snapshotDiagnostics = "";
        appRefreshGeneration.incrementAndGet();
        grantDecisions.clear();
        backendConnectionError = "";
        scanBackoff.reset();
        lastAppRefreshMs = 0;
    }

    public static void attachManager(Context context) {
        if (context != null) {
            appContext = context.getApplicationContext();
            WirelessAdbController.initialize(context);
        }
    }

    // ---- Asset extraction (delegated to NaruruAssets) ----

    public static void extractStartScript(Context context) {
        NaruruAssets.extractStartScript(context);
    }

    public static void extractHybridArtifacts(Context context) {
        NaruruAssets.extractHybridArtifacts(context);
    }

    // ---- Settings & system UI (delegated to NaruruSystemUi) ----

    public static int getSetting(Context context, String key, int defaultValue) {
        return NaruruSystemUi.getSetting(context, key, defaultValue);
    }

    public static void setSetting(Context context, String key, int value) {
        NaruruSystemUi.setSetting(context, key, value);
    }

    public static String getSystemLanguage() {
        return NaruruSystemUi.getSystemLanguage();
    }

    public static int[] getDynamicColors(Context context, int forceDark) {
        return NaruruSystemUi.getDynamicColors(context, forceDark);
    }

    public static void configureSystemBars(Activity activity, boolean lightBg) {
        NaruruSystemUi.configureSystemBars(activity, lightBg);
    }

    public static void copyToClipboard(Context context, String text) {
        NaruruSystemUi.copyToClipboard(context, text);
    }

    // ---- Server status & authorized app snapshots ----

    public static boolean isConnected() {
        queueStatusRefresh();
        return snapshotConnected;
    }

    public static int getServerVersion() {
        queueStatusRefresh();
        return snapshotVersion;
    }

    public static int getServerUid() {
        queueStatusRefresh();
        return snapshotUid;
    }

    public static String getSELinuxContext() {
        queueStatusRefresh();
        return snapshotSELinuxContext;
    }

    public static String getServerDiagnostics() {
        queueStatusRefresh();
        return snapshotDiagnostics;
    }

    public static String invokeScriptRpc(String method, String payloadJson) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            IBinder binder = binders.acquire(false, NaruruBridge::handshake);
            if (binder != null && binder.isBinderAlive()) {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeString(method);
                data.writeString(payloadJson);
                if (binder.transact(TRANSACTION_scriptRpc, data, reply, 0)) {
                    reply.readException();
                    String response = reply.readString();
                    return response != null ? response : "{\"ok\":false,\"error\":\"Invalid RPC response\"}";
                }
            }
        } catch (android.os.TransactionTooLargeException error) {
            return "{\"ok\":false,\"error\":\"Script RPC payload exceeded Binder transaction limit\"}";
        } catch (RemoteException | RuntimeException error) {
            Log.w(TAG, "Script RPC failed", error);
        } finally {
            data.recycle();
            reply.recycle();
        }
        return "{\"ok\":false,\"error\":\"Luoka server is not connected\"}";
    }

    private static IBinder refreshServerBinder() {
        return binders.acquire(true, NaruruBridge::handshake);
    }

    private static IBinder handshake() {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            IBinder candidate = Shizuku.getBinder();
            if (candidate == null || !candidate.isBinderAlive()) {
                backendConnectionError = "";
                return null;
            }
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(ManagerProtocol.VERSION);
            if (!candidate.transact(ManagerProtocol.TRANSACTION, data, reply, 0)) {
                throw new IllegalArgumentException(
                        "Backend has no manager handshake; start the matching LibreLuoka server");
            }
            reply.readException();
            ManagerProtocol.validate(reply.readString(), reply.readInt(), reply.readInt());
            if (reply.dataAvail() != 0) {
                throw new IllegalArgumentException("Malformed manager handshake");
            }
            backendConnectionError = "";
            return candidate;
        } catch (RemoteException | RuntimeException e) {
            backendConnectionError = "Manager connection rejected: " + e.getMessage();
            Log.w(TAG, "refreshServerBinder failed", e);
        } finally {
            data.recycle();
            reply.recycle();
        }
        return null;
    }

    private static void queueStatusRefresh() {
        if (!statusRefreshInFlight.compareAndSet(false, true)) return;
        backendExecutor.execute(() -> {
            boolean wasConnected = snapshotConnected;
            try {
                IBinder binder = refreshServerBinder();
                if (binder == null) {
                    snapshotConnected = false;
                    snapshotVersion = -1;
                    snapshotUid = -1;
                    snapshotSELinuxContext = "";
                    snapshotDiagnostics = backendConnectionError;
                    return;
                }
                int version = transactInt(binder, TRANSACTION_getVersion, "getServerVersion");
                int uid = transactInt(binder, TRANSACTION_getUid, "getServerUid");
                String secontext = transactString(binder,
                        TRANSACTION_getSELinuxContext, "getSELinuxContext");
                String diagnostics = transactString(binder,
                        TRANSACTION_getDiagnostics, "getServerDiagnostics");
                snapshotVersion = version;
                snapshotUid = uid;
                snapshotSELinuxContext = secontext;
                snapshotDiagnostics = diagnostics;
                snapshotConnected = version >= 0 && uid >= 0;
            } finally {
                if (wasConnected && !snapshotConnected) {
                    authorizedAppSnapshots = null;
                    appRefreshGeneration.incrementAndGet();
                    lastAppRefreshMs = 0;
                    grantDecisions.clear();
                }
                statusRefreshInFlight.set(false);
                ScriptBus.status(snapshotConnected, snapshotUid, snapshotDiagnostics);
            }
        });
    }

    // Legacy display API. Only appScan receives authoritative scan completions.
    public static String[] getAuthorizedAppSnapshots(Context context) {
        queueAppRefresh(context);
        String[] fields = authorizedAppSnapshots;
        return fields == null ? new String[0] : fields.clone();
    }

    static void forceAppRefresh(Context context) {
        scanBackoff.reset();
        lastAppRefreshMs = 0;
        queueAppRefresh(context);
    }

    static void queueAppRefresh(Context context) {
        if (!snapshotConnected) return;
        long now = SystemClock.uptimeMillis();
        if (!scanBackoff.allows(now)) return;
        if (lastAppRefreshMs != 0 && now - lastAppRefreshMs < 3000) return;
        if (!appRefreshInFlight.compareAndSet(false, true)) return;
        Context applicationContext = context.getApplicationContext();
        int generation = appRefreshGeneration.get();
        backendExecutor.execute(() -> {
            try {
                String[] fields = scanAuthorizedAppSnapshots(applicationContext);
                if (snapshotConnected && generation == appRefreshGeneration.get()) {
                    if (fields != null) {
                        authorizedAppSnapshots = fields;
                        reconcileGrantDecisions(fields);
                        scanBackoff.reset();
                        lastAppRefreshMs = SystemClock.uptimeMillis();
                    } else {
                        lastAppRefreshMs = 0;
                        scanBackoff.failed(SystemClock.uptimeMillis());
                    }
                    ScriptBus.appScan(fields);
                }
            } finally {
                appRefreshInFlight.set(false);
                if (generation != appRefreshGeneration.get()) {
                    lastAppRefreshMs = 0;
                    queueAppRefresh(applicationContext);
                }
            }
        });
    }

    private static String[] scanAuthorizedAppSnapshots(Context context) {
        try {
            String[] serverFields = getGrantSnapshotsBlocking();
            if (serverFields == null || serverFields.length % 6 != 0) return null;
            ArrayList<String> result = new ArrayList<>();
            for (int offset = 0; offset + 5 < serverFields.length; offset += 6) {
                String packageName = serverFields[offset];
                String digest = serverFields[offset + 1];
                int uid = Integer.parseInt(serverFields[offset + 2]);
                int userId = Integer.parseInt(serverFields[offset + 3]);
                int mode = Integer.parseInt(serverFields[offset + 4]);
                int flags = Integer.parseInt(serverFields[offset + 5]);
                if (packageName == null || packageName.isEmpty() || digest == null
                        || digest.isEmpty() || uid < 0 || userId < 0 || mode < 0 || mode > 2) return null;
                String label = AppLabelResolver.resolve(context, userId, packageName);
                AuthorizedAppSnapshotFields.append(result, packageName, label, uid,
                        snapshotFromWireFlags(flags), userId, mode, digest);
            }
            return result.toArray(new String[0]);
        } catch (Exception e) {
            Log.e(TAG, "scanAuthorizedAppSnapshots failed", e);
            return null;
        }
    }

    private static int snapshotFromWireFlags(int flags) {
        if ((flags & WIRE_FLAG_ALLOWED) != 0) return SNAPSHOT_ALLOWED;
        if ((flags & (WIRE_FLAG_DENIED | WIRE_FLAG_HIDDEN)) != 0) return SNAPSHOT_DENIED;
        return SNAPSHOT_UNKNOWN;
    }

    private static String[] getGrantSnapshotsBlocking() {
        IBinder binder = refreshServerBinder();
        if (binder == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!binder.transact(TRANSACTION_getGrantSnapshots, data, reply, 0)) return null;
            reply.readException();
            ArrayList<String> fields = reply.createStringArrayList();
            if (fields == null) return null;
            return fields.toArray(new String[0]);
        } catch (RemoteException | RuntimeException error) {
            Log.e(TAG, "getGrantSnapshots failed", error);
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void reconcileGrantDecisions(String[] fields) {
        for (int offset = 0; offset < fields.length;
                offset += AuthorizedAppSnapshotFields.FIELD_COUNT) {
            String packageName = fields[offset];
            int uid = Integer.parseInt(fields[offset + 2]);
            int state = Integer.parseInt(fields[offset + 3]);
            int userId = Integer.parseInt(fields[offset + 4]);
            int mode = Integer.parseInt(fields[offset + 5]);
            String signingDigest = fields[offset + 6];
            String identityKey = exactGrantKey(userId, uid, packageName, signingDigest, mode);
            if (state == SNAPSHOT_ALLOWED) {
                grantDecisions.reconcile(identityKey, WIRE_FLAG_ALLOWED);
                grantDecisions.reconcile(uid, WIRE_FLAG_ALLOWED);
            } else if (state == SNAPSHOT_DENIED) {
                grantDecisions.reconcile(identityKey, WIRE_FLAG_DENIED);
                grantDecisions.reconcile(uid, WIRE_FLAG_DENIED);
            }
        }
    }

    private static int transactInt(IBinder binder, int code, String label) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            binder.transact(code, data, reply, 0);
            reply.readException();
            return reply.readInt();
        } catch (RemoteException | RuntimeException e) {
            Log.e(TAG, label + " failed", e);
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static String transactString(IBinder binder, int code, String label) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            binder.transact(code, data, reply, 0);
            reply.readException();
            String value = reply.readString();
            return value != null ? value : "";
        } catch (RemoteException | RuntimeException e) {
            Log.e(TAG, label + " failed", e);
            return "";
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    // ---- Grant decisions ----

    public static boolean dispatchPermissionConfirmationResult(int uid, int pid, int requestCode,
            String requestToken, boolean allowed, boolean onetime) {
        IBinder binder = refreshServerBinder();
        if (binder == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            // Match Shizuku-API 13.1.5 AIDL signature: (int, int, int, Bundle).
            // Carry replay-protection token inside the Bundle instead of an extra parcel slot.
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(uid);
            data.writeInt(pid);
            data.writeInt(requestCode);
            Bundle result = new Bundle();
            result.putBoolean(KEY_REQUEST_PERMISSION_REPLY_ALLOWED, allowed);
            result.putBoolean(KEY_REQUEST_PERMISSION_REPLY_IS_ONETIME, onetime);
            if (requestToken != null && !requestToken.isEmpty()) {
                result.putString(KEY_REQUEST_TOKEN, requestToken);
            }
            data.writeInt(1);
            result.writeToParcel(data, 0);
            binder.transact(TRANSACTION_dispatchPermissionConfirmationResult,
                    data, reply, 0);
            reply.readException();
            return true;
        } catch (RemoteException | RuntimeException e) {
            Log.e(TAG, "dispatchPermissionConfirmationResult failed", e);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static boolean updateFlagsForUid(int uid, int mask, int value) {
        IBinder binder = refreshServerBinder();
        if (binder == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(uid);
            data.writeInt(mask);
            data.writeInt(value);
            binder.transact(TRANSACTION_updateFlagsForUid, data, reply, 0);
            reply.readException();
            queueStatusRefresh();
            appRefreshGeneration.incrementAndGet();
            scanBackoff.reset();
            lastAppRefreshMs = 0;
            return true;
        } catch (RemoteException | RuntimeException e) {
            Log.e(TAG, "updateFlagsForUid failed", e);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static boolean requestGrantDecision(int uid, int value) {
        GrantDecisionState.Attempt attempt = grantDecisions.begin(uid, value);
        if (attempt == null) return false;
        backendExecutor.execute(() -> {
            boolean success = updateFlagsForUid(attempt.uid, WIRE_FLAG_MASK, attempt.value);
            grantDecisions.complete(attempt, success);
            if (success && appContext != null) queueAppRefresh(appContext);
        });
        return true;
    }

    public static boolean requestExactGrantDecision(int userId, int uid, String packageName,
            String signingDigest, int mode, int value) {
        if (userId < 0 || uid < 0 || packageName == null || packageName.isEmpty()
                || signingDigest == null || signingDigest.isEmpty()
                || mode < 0 || mode > 2
                || (value != WIRE_FLAG_ALLOWED && value != WIRE_FLAG_DENIED
                && value != WIRE_FLAG_HIDDEN)) {
            return false;
        }
        String identityKey = exactGrantKey(userId, uid, packageName, signingDigest, mode);
        GrantDecisionState.Attempt attempt = grantDecisions.begin(identityKey, uid, value);
        if (attempt == null) return false;
        backendExecutor.execute(() -> grantDecisions.complete(attempt,
                applyExactGrant(userId, uid, packageName, signingDigest, mode, value)));
        return true;
    }

    // Called on backendExecutor after validation or an exact match in a fresh scan.
    static boolean applyExactGrant(int userId, int uid, String packageName,
            String signingDigest, int mode, int value) {
        IBinder binder = refreshServerBinder();
        if (binder == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(userId);
            data.writeInt(uid);
            data.writeString(packageName);
            data.writeString(signingDigest);
            data.writeInt(mode);
            data.writeInt(value);
            if (!binder.transact(TRANSACTION_updateGrantSnapshot, data, reply, 0)) return false;
            reply.readException();
            appRefreshGeneration.incrementAndGet();
            scanBackoff.reset();
            lastAppRefreshMs = 0;
            queueStatusRefresh();
            return true;
        } catch (RemoteException | RuntimeException error) {
            Log.e(TAG, "requestExactGrantDecision failed for " + packageName
                    + " user=" + userId, error);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static String exactGrantKey(int userId, int uid, String packageName,
            String signingDigest, int mode) {
        return userId + "\u0000" + uid + "\u0000" + packageName + "\u0000"
                + signingDigest + "\u0000" + mode;
    }

    public static int[] getGrantDecisionSnapshot(int uid) {
        GrantDecisionState.Snapshot snapshot = grantDecisions.snapshot(uid);
        return new int[] {snapshot.status, snapshot.value};
    }

    public static int[] getExactGrantDecisionSnapshot(int userId, int uid, String packageName,
            String signingDigest, int mode) {
        GrantDecisionState.Snapshot snapshot = grantDecisions.snapshot(
                exactGrantKey(userId, uid, packageName, signingDigest, mode));
        return new int[] {snapshot.status, snapshot.value};
    }

    static void requestExit(boolean clear, java.util.function.IntConsumer result) {
        backendExecutor.execute(() -> {
            IBinder binder = refreshServerBinder();
            if (binder == null) {
                result.accept(0);
                return;
            }
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                int code = clear ? TRANSACTION_clearAndStop : TRANSACTION_exit;
                if (!binder.transact(code, data, reply, 0)) {
                    result.accept(0);
                    return;
                }
                reply.readException();
                result.accept(!clear || reply.readInt() == 1 ? 1 : -1);
            } catch (RemoteException | RuntimeException e) {
                Log.e(TAG, "requestExit failed", e);
                result.accept(0);
            } finally {
                data.recycle();
                reply.recycle();
            }
        });
    }

    // ---- Root startup ----

    public static String getStartupLog() {
        String automatic = appContext == null ? "" : RootStartup.lastResult(appContext);
        return startupLog.get() + (automatic.isEmpty() ? "" : "\n" + automatic);
    }

    public static boolean startRootServer(Context context) {
        File filesDir = context.getExternalFilesDir(null);
        File abiMarker = new File(filesDir, "hybrid_abi");
        File startScript = new File(filesDir, "start.sh");
        if (!abiMarker.isFile() || !startScript.isFile()) {
            startupLog.set("hybrid artifacts not extracted");
            Log.e(TAG, "startRootServer: hybrid artifacts or start.sh not extracted");
            return false;
        }
        try {
            String abi = new String(Files.readAllBytes(abiMarker.toPath())).trim();
            startupLog.set("Starting root server (abi=" + abi + ")...\n");
            // Open a fresh shell per attempt so a denied su never caches a non-root shell.
            com.topjohnwu.superuser.Shell shell =
                    com.topjohnwu.superuser.Shell.Builder.create().setTimeout(15).build();
            try (RootStartup.ShellSession session = new RootStartup.ShellSession() {
                @Override
                public boolean isRoot() {
                    return shell.isRoot();
                }

                @Override
                public int exec(String command, java.util.List<String> output) {
                    com.topjohnwu.superuser.Shell.Result result =
                            shell.newJob().add(command).to(output, output).exec();
                    return result.getCode();
                }

                @Override
                public void close() {
                    try {
                        shell.close();
                    } catch (IOException ignored) {
                    }
                }
            }) {
                boolean success = runRootStartupCommand(
                        session, "sh '" + startScript.getAbsolutePath() + "' --background --all");
                if (success) {
                    Log.i(TAG, "startRootServer: server starting in background");
                    queueStatusRefresh();
                } else {
                    Log.e(TAG, "startRootServer: root shell startup failed");
                }
                return success;
            }
        } catch (Exception e) {
            startupLog.set("startRootServer failed: " + e.getMessage() + "\n");
            Log.e(TAG, "startRootServer failed", e);
            return false;
        }
    }

    static boolean runRootStartupCommand(RootStartup.ShellSession session, String command) {
        if (session == null || !session.isRoot()) {
            startupLog.set(startupLog.get() + formatRootStartResult(
                    false, 1, java.util.Collections.emptyList(), java.util.Collections.emptyList()));
            return false;
        }
        java.util.List<String> output = new java.util.ArrayList<>();
        int code = session.exec(command, output);
        boolean success = code == 0;
        startupLog.set(startupLog.get() + formatRootStartResult(
                success, code, output, java.util.Collections.emptyList()));
        return success;
    }

    static String formatRootStartResult(boolean success, int code,
            java.util.List<String> stdout, java.util.List<String> stderr) {
        StringBuilder sb = new StringBuilder();
        if (success) {
            sb.append("Root shell OK\n");
            sb.append("Server process launched, waiting for binder...\n");
        } else {
            sb.append("Root shell FAILED (code=").append(code).append(")\n");
            String diagnosis = rootStartFailureReason(code, stdout, stderr);
            if (!diagnosis.isEmpty()) {
                sb.append(diagnosis).append('\n');
            }
        }
        appendLogLines(sb, stdout);
        appendLogLines(sb, stderr);
        return sb.toString();
    }

    private static String rootStartFailureReason(int code,
            java.util.List<String> stdout, java.util.List<String> stderr) {
        String combined = joinLines(stdout, stderr);
        if (combined.contains("shell handoff requires uid=0")
                || combined.contains("could not clear root-owned deployment files")
                || combined.contains("could not hand grant state to uid=2000")) {
            return "Shell handoff cleanup failed (--handoff-shell).";
        }
        switch (code) {
            case 2:
                return "Canonical hybrid server artifacts are missing.";
            case 3:
                return "Could not deploy or seal hybrid server artifacts.";
            case 4:
                return "Another server startup is already in progress.";
            case 5:
                return "Could not stop existing server or complete mode handoff.";
            case 6:
                return "Hybrid server exited before becoming ready.";
            case 7:
                return "Hybrid server readiness timed out.";
            default:
                return combined.isEmpty() ? "Is naruru granted root permission?" : "";
        }
    }

    private static void appendLogLines(StringBuilder sb, java.util.List<String> lines) {
        if (lines == null) return;
        for (String line : lines) {
            if (line != null && !line.isEmpty()) {
                sb.append(line).append('\n');
            }
        }
    }

    private static String joinLines(java.util.List<String> stdout,
            java.util.List<String> stderr) {
        StringBuilder sb = new StringBuilder();
        appendLogLines(sb, stdout);
        appendLogLines(sb, stderr);
        return sb.toString();
    }

    // ---- Wireless ADB (delegated to WirelessAdbController) ----

    public static String[] getWirelessAdbSnapshot() {
        return WirelessAdbController.snapshot();
    }

    public static void discoverWirelessAdb(Activity activity) {
        WirelessAdbController.discover(activity);
    }

    public static void pairWirelessAdb(Context context, String endpoint, String code) {
        WirelessAdbController.pair(context, endpoint, code);
    }

    public static void startWirelessAdb(Context context, String endpoint) {
        WirelessAdbController.start(context, endpoint);
    }
}
