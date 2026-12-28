package io.github.libreluoka.server;

import android.content.AttributionSource;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

import java.lang.reflect.Method;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Handles client attach, permission query/request, and runtime identity/system property
 * transactions, plus permission result dispatching to attached clients.
 */
final class AttachTransactions {
    private static final String PERMISSION_INTENT_PREFIX =
            "io.github.libreluoka.naruru.permission.";
    private static final String PERMISSION_DIALOG_CLASS =
            "io.github.libreluoka.naruru.PermissionDialogActivity";
    private static final long PERMISSION_DIALOG_LAUNCH_TIMEOUT_SECONDS = 3L;

    private AttachTransactions() {}

    static boolean handleLegacyAttach(Parcel data, Parcel reply)
            throws android.os.RemoteException {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);

        IBinder callback = data.readStrongBinder();
        if (callback == null) {
            LibreLuokaHybridServer.log("legacyAttach: null callback binder");
            return false;
        }

        String packageName = data.readString();

        int callingUid = Binder.getCallingUid();
        int userId = callingUid / 100000;
        String signingDigest;
        try {
            signingDigest = LibreLuokaHybridServer.sPackageIdentityResolver
                    .resolveVerifiedSigningDigest(packageName, callingUid, userId);
        } catch (Exception error) {
            SecurityException rejection = new SecurityException(
                    "attach identity verification failed", error);
            LibreLuokaHybridServer.log("legacyAttach: REJECTED — " + error.getMessage());
            if (reply != null) reply.writeException(rejection);
            return true;
        }

        ClientAccessPolicy.AttachDecision attach = LibreLuokaHybridServer.sClientAccessPolicy
                .evaluateAttach(userId, callingUid, packageName, signingDigest);
        int decision = attach.decision;
        boolean permissionGranted = attach.permissionGranted;
        int callingPid = Binder.getCallingPid();

        LibreLuokaHybridServer.log("legacyAttach: package=" + packageName
                + " callingUid=" + callingUid + " signingDigest=" + signingDigest
                + " decision=" + decision + " granted=" + permissionGranted);

        Bundle replyBundle = buildAttachReply(
                LibreLuokaHybridServer.LEGACY_SERVER_VERSION,
                permissionGranted,
                attach.shouldShowRationale);

        ClientRegistry.Registration<IBinder> registration = null;
        try {
            registration = LibreLuokaHybridServer.registerClient(
                    callingUid, callingPid, userId,
                    packageName != null ? packageName : "", signingDigest,
                    LibreLuokaHybridServer.LEGACY_SERVER_VERSION, callback);
            if (!sendBindApplication(callback, replyBundle)) {
                throw new android.os.RemoteException("bindApplication callback was rejected");
            }
            if (reply != null) reply.writeNoException();
        } catch (Exception error) {
            if (registration != null && registration.created) {
                LibreLuokaHybridServer.retireClientRecord(registration.record, true);
            }
            LibreLuokaHybridServer.resetReplyForException(reply, error);
            return true;
        }

        if (!permissionGranted) {
            requestPermissionFromManager(callingUid, callingPid, userId,
                    packageName != null ? packageName : "", signingDigest,
                    LibreLuokaHybridServer.CODE_LEGACY_ATTACH,
                    LibreLuokaHybridServer.sServerMode, null);
        }

        LibreLuokaHybridServer.log("legacyAttach: bindApplication sent to " + packageName
                + " (granted=" + permissionGranted + ", version="
                + LibreLuokaHybridServer.LEGACY_SERVER_VERSION + ")");
        return true;
    }

    static boolean handleAttachApplication(ClassLoader classLoader, Parcel data, Parcel reply)
            throws android.os.RemoteException {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);

        IBinder callback = data.readStrongBinder();
        if (callback == null) {
            LibreLuokaHybridServer.log("attachApplication: null callback binder");
            return false;
        }

        int hasBundleFlag = data.readInt();
        String packageName = null;
        int apiVersion = -1;
        if (hasBundleFlag == 1) {
            Bundle args = data.readBundle(classLoader);
            if (args != null) {
                packageName = args.getString("shizuku:attach-package-name");
                apiVersion = args.getInt("shizuku:attach-api-version", -1);
            }
        }

        int callingUid = Binder.getCallingUid();
        int userId = callingUid / 100000;
        String signingDigest;
        try {
            signingDigest = LibreLuokaHybridServer.sPackageIdentityResolver
                    .resolveVerifiedSigningDigest(packageName, callingUid, userId);
        } catch (Exception error) {
            SecurityException rejection = new SecurityException(
                    "attach identity verification failed", error);
            LibreLuokaHybridServer.log("attachApplication: REJECTED — " + error.getMessage());
            if (reply != null) reply.writeException(rejection);
            return true;
        }

        ClientAccessPolicy.AttachDecision attach = LibreLuokaHybridServer.sClientAccessPolicy
                .evaluateAttach(userId, callingUid, packageName, signingDigest);
        int decision = attach.decision;
        boolean permissionGranted = attach.permissionGranted;
        int callingPid = Binder.getCallingPid();

        LibreLuokaHybridServer.log("attachApplication: package=" + packageName
                + " apiVersion=" + apiVersion
                + " callingUid=" + callingUid + " userId=" + userId
                + " signingDigest=" + signingDigest
                + " decision=" + decision + " granted=" + permissionGranted
                + " callback=" + callback);

        Bundle replyBundle = buildAttachReply(
                LibreLuokaHybridServer.SERVER_VERSION,
                permissionGranted,
                attach.shouldShowRationale);

        ClientRegistry.Registration<IBinder> registration = null;
        try {
            registration = LibreLuokaHybridServer.registerClient(
                    callingUid, callingPid, userId,
                    packageName != null ? packageName : "", signingDigest,
                    apiVersion, callback);
            if (!sendBindApplication(callback, replyBundle)) {
                throw new android.os.RemoteException("bindApplication callback was rejected");
            }
            if (reply != null) reply.writeNoException();
        } catch (Exception error) {
            if (registration != null && registration.created) {
                LibreLuokaHybridServer.retireClientRecord(registration.record, true);
            }
            LibreLuokaHybridServer.resetReplyForException(reply, error);
            return true;
        }

        if (!permissionGranted) {
            requestPermissionFromManager(callingUid, callingPid, userId,
                    packageName != null ? packageName : "", signingDigest,
                    LibreLuokaHybridServer.CODE_ATTACH_APPLICATION,
                    LibreLuokaHybridServer.sServerMode, null);
        }

        LibreLuokaHybridServer.log("attachApplication: bindApplication sent to " + packageName
                + " (granted=" + permissionGranted + ")");
        return true;
    }

    static boolean handleCheckSelfPermission(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        int callingUid = Binder.getCallingUid();
        int userId = callingUid / 100000;
        ClientRegistry.ClientRecord<IBinder> record =
                LibreLuokaHybridServer.requireAttachedClient(callingUid, Binder.getCallingPid());
        String pkg = record.packageName;
        String digest = record.signingDigest;
        int decision = LibreLuokaHybridServer.sGrantStore.checkAttachPermission(
                userId, callingUid, pkg, digest, LibreLuokaHybridServer.sServerMode);
        boolean granted = record.grantState.allows(
                decision == LibreLuokaHybridServer.DECISION_ALLOWED);
        LibreLuokaHybridServer.log("checkSelfPermission: uid=" + callingUid + " pkg=" + pkg
                + " decision=" + decision + " -> " + granted);
        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(granted ? 1 : 0);
        }
        return true;
    }

    static boolean handleRequestPermission(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        int requestCode = data.readInt();
        int callingUid = Binder.getCallingUid();
        int callingPid = Binder.getCallingPid();
        int userId = callingUid / 100000;
        ClientRegistry.ClientRecord<IBinder> record =
                LibreLuokaHybridServer.requireAttachedClient(callingUid, callingPid);
        String pkg = record.packageName;
        String digest = record.signingDigest;

        int decision = LibreLuokaHybridServer.sGrantStore.checkAttachPermission(
                userId, callingUid, pkg, digest, LibreLuokaHybridServer.sServerMode);
        boolean granted = record.grantState.allows(
                decision == LibreLuokaHybridServer.DECISION_ALLOWED);
        LibreLuokaHybridServer.log("requestPermission: uid=" + callingUid + " code=" + requestCode
                + " decision=" + decision + " granted=" + granted);

        if (reply != null) reply.writeNoException();

        if (granted) {
            sendDispatchRequestPermissionResult(
                    record, requestCode, true, record.grantState.isSessionAllowed());
            return true;
        }
        if (decision == LibreLuokaHybridServer.DECISION_DENIED
                || decision == LibreLuokaHybridServer.DECISION_HIDDEN) {
            record.grantState.clearSession();
            sendDispatchRequestPermissionResult(record, requestCode, false, false);
            return true;
        }

        PendingPermissionRequestStore.OfferResult offered =
                record.pendingRequests.offer(requestCode, newPermissionRequestToken());
        if (offered == null) {
            LibreLuokaHybridServer.log("requestPermission rejected at pending limit: uid="
                    + callingUid + " pid=" + callingPid + " perClientLimit="
                    + LibreLuokaHybridServer.MAX_PENDING_PERMISSION_REQUESTS_PER_CLIENT
                    + " globalLimit="
                    + LibreLuokaHybridServer.MAX_PENDING_PERMISSION_REQUESTS_GLOBAL);
            sendDispatchRequestPermissionResult(record, requestCode, false, false);
            return true;
        }

        if (offered.created) {
            String token = offered.entry.token;
            try {
                LibreLuokaHybridServer.sPermissionRequestScheduler.schedule(
                        () -> expirePendingPermissionRequest(callingUid, callingPid,
                                requestCode, token),
                        LibreLuokaHybridServer.sPermissionRequestTimeoutNanos,
                        TimeUnit.NANOSECONDS);
                requestPermissionFromManager(callingUid, callingPid, userId, pkg, digest,
                        requestCode, LibreLuokaHybridServer.sServerMode, offered.entry);
            } catch (RejectedExecutionException error) {
                failPendingPermissionRequest(callingUid, callingPid, requestCode,
                        token, "timeout scheduler unavailable");
            }
        }
        return true;
    }

    static boolean handleShouldShowRequestPermissionRationale(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        int callingUid = Binder.getCallingUid();
        int callingPid = Binder.getCallingPid();
        boolean shouldShowRationale;
        if (callingUid == Process.myUid() || callingPid == Process.myPid()) {
            shouldShowRationale = true;
        } else {
            ClientRegistry.ClientRecord<IBinder> record =
                    LibreLuokaHybridServer.requireAttachedClient(callingUid, callingPid);
            int decision = LibreLuokaHybridServer.sGrantStore.checkAttachPermission(
                    record.userId, record.uid, record.packageName, record.signingDigest,
                    LibreLuokaHybridServer.sServerMode);
            shouldShowRationale = decision == LibreLuokaHybridServer.DECISION_DENIED;
        }
        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(shouldShowRationale ? 1 : 0);
        }
        return true;
    }

    static boolean handleCheckPermission(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceCallingPermission();
        String permission = data.readString();
        int result;
        if (permission == null || permission.isEmpty()) {
            result = android.content.pm.PackageManager.PERMISSION_DENIED;
        } else if (Process.myUid() == 0) {
            result = android.content.pm.PackageManager.PERMISSION_GRANTED;
        } else {
            result = android.content.pm.PackageManager.PERMISSION_DENIED;
            try {
                Method check = android.app.ActivityManager.class.getDeclaredMethod(
                        "checkComponentPermission", String.class, int.class,
                        int.class, boolean.class);
                check.setAccessible(true);
                result = (Integer) check.invoke(null, permission, Process.myUid(), -1, true);
            } catch (Exception e) {
                try {
                    result = checkUidPermissionViaPackageManager(permission, Process.myUid());
                } catch (Exception fallbackError) {
                    LibreLuokaHybridServer.log("checkPermission failed closed for " + permission
                            + ": " + e.getMessage()
                            + " (fallback: " + fallbackError.getMessage() + ")");
                }
            }
        }
        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(result);
        }
        return true;
    }

    private static int checkUidPermissionViaPackageManager(String permission, int uid)
            throws Exception {
        Object pm = ServerPackageManager.getPackageManager();
        try {
            Method checkUid = pm.getClass().getMethod(
                    "checkUidPermission", String.class, int.class);
            return (Integer) checkUid.invoke(pm, permission, uid);
        } catch (NoSuchMethodException unavailable) {
            Method checkUid = pm.getClass().getMethod(
                    "checkUidPermission", String.class, int.class, int.class);
            return (Integer) checkUid.invoke(pm, permission, uid, 0);
        }
    }

    static boolean handleGetVersion(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceIdentityQueryPermission();
        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(LibreLuokaHybridServer.SERVER_VERSION);
        }
        return true;
    }

    static boolean handleGetUid(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceIdentityQueryPermission();
        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(Process.myUid());
        }
        return true;
    }

    static boolean handleGetSelinuxContext(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceIdentityQueryPermission();
        if (reply != null) {
            reply.writeNoException();
            reply.writeString(LibreLuokaHybridServer.currentSelinuxContext());
        }
        return true;
    }

    static boolean handleGetSystemProperty(Parcel data, Parcel reply)
            throws android.os.RemoteException {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.requireAllowedClient(Binder.getCallingUid(), Binder.getCallingPid());
        String name = data.readString();
        String def = data.readString();

        String value = def;
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            value = (String) get.invoke(null, name, def);
        } catch (Exception e) {
            LibreLuokaHybridServer.log("getSystemProperty: read failed for " + name + ": "
                    + e.getMessage());
            value = def;
        }
        LibreLuokaHybridServer.log("getSystemProperty: name=" + name + " -> " + value);
        if (reply != null) {
            reply.writeNoException();
            reply.writeString(value);
        }
        return true;
    }

    static boolean handleSetSystemProperty(Parcel data, Parcel reply)
            throws android.os.RemoteException {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.requireAllowedClient(Binder.getCallingUid(), Binder.getCallingPid());
        String name = data.readString();
        String value = data.readString();

        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method set = sp.getMethod("set", String.class, String.class);
            set.invoke(null, name, value);
            LibreLuokaHybridServer.log("setSystemProperty: name=" + name + " value=" + value);
        } catch (Exception e) {
            LibreLuokaHybridServer.log("setSystemProperty: write failed for " + name + ": "
                    + e.getMessage());
            if (reply != null) {
                reply.writeException(new IllegalStateException(
                        "setSystemProperty failed: " + e.getMessage()));
            }
            return true;
        }
        if (reply != null) {
            reply.writeNoException();
        }
        return true;
    }

    static int dispatchPermissionResultToClients(int uid, int pid, int requestCode,
            boolean allowed, boolean onetime) {
        int notified = 0;
        for (ClientRegistry.ClientRecord<IBinder> record
                : LibreLuokaHybridServer.sClientRegistry.values()) {
            if (record.uid != uid) continue;
            if (pid >= 0 && record.pid != pid) continue;
            List<PendingPermissionRequestStore.Entry> requests;
            if (requestCode >= 0) {
                PendingPermissionRequestStore.Entry request =
                        record.pendingRequests.take(requestCode);
                requests = request == null
                        ? Collections.emptyList()
                        : Collections.singletonList(request);
            } else {
                PendingPermissionRequestStore.DrainResult drained =
                        record.pendingRequests.drainByAge();
                for (PendingPermissionRequestStore.Entry expired : drained.expired) {
                    expired.withdraw();
                    sendDispatchRequestPermissionResult(
                            record, expired.requestCode, false, false);
                }
                requests = drained.active;
            }
            for (PendingPermissionRequestStore.Entry request : requests) {
                request.withdraw();
                if (allowed && onetime) {
                    record.grantState.allowForSession();
                } else {
                    record.grantState.clearSession();
                }
                if (sendDispatchRequestPermissionResult(
                        record, request.requestCode, allowed, onetime)) {
                    notified++;
                }
            }
        }
        return notified;
    }

    static int dispatchPermissionResultToIdentity(int userId, int uid,
            String packageName, String signingDigest, boolean allowed) {
        int notified = 0;
        for (ClientRegistry.ClientRecord<IBinder> record
                : LibreLuokaHybridServer.sClientRegistry.values()) {
            if (record.userId != userId || record.uid != uid
                    || !record.packageName.equals(packageName)
                    || !record.signingDigest.equals(signingDigest)) {
                continue;
            }
            PendingPermissionRequestStore.DrainResult drained =
                    record.pendingRequests.drainByAge();
            for (PendingPermissionRequestStore.Entry expired : drained.expired) {
                expired.withdraw();
                sendDispatchRequestPermissionResult(
                        record, expired.requestCode, false, false);
            }
            for (PendingPermissionRequestStore.Entry request : drained.active) {
                request.withdraw();
                record.grantState.clearSession();
                if (sendDispatchRequestPermissionResult(
                        record, request.requestCode, allowed, false)) {
                    notified++;
                }
            }
        }
        return notified;
    }

    static boolean sendDispatchRequestPermissionResult(
            ClientRegistry.ClientRecord<IBinder> record,
            int requestCode, boolean allowed, boolean onetime) {
        if (record.callback == null) return false;
        Bundle result = new Bundle();
        result.putBoolean("shizuku:request-permission-reply-allowed", allowed);
        result.putBoolean("shizuku:request-permission-reply-is-onetime", onetime);
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(LibreLuokaHybridServer.APPLICATION_DESCRIPTOR);
            data.writeInt(requestCode);
            data.writeInt(1); // has bundle
            result.writeToParcel(data, 0);
            record.callback.transact(
                    LibreLuokaHybridServer.CODE_DISPATCH_REQUEST_PERMISSION_RESULT,
                    data, null, IBinder.FLAG_ONEWAY);
            LibreLuokaHybridServer.log("dispatchRequestPermissionResult -> "
                    + LibreLuokaHybridServer.clientKey(record.uid, record.pid)
                    + " code=" + requestCode + " allowed=" + allowed
                    + " onetime=" + onetime);
            return true;
        } catch (Exception e) {
            LibreLuokaHybridServer.log("sendDispatchRequestPermissionResult failed for "
                    + LibreLuokaHybridServer.clientKey(record.uid, record.pid)
                    + ": " + e.getMessage());
            return false;
        } finally {
            data.recycle();
        }
    }

    private static boolean sendBindApplication(IBinder callback, Bundle replyBundle)
            throws android.os.RemoteException {
        Parcel callbackData = Parcel.obtain();
        try {
            callbackData.writeInterfaceToken(LibreLuokaHybridServer.APPLICATION_DESCRIPTOR);
            callbackData.writeInt(1);
            replyBundle.writeToParcel(callbackData, 0);
            return callback.transact(LibreLuokaHybridServer.CODE_BIND_APPLICATION,
                    callbackData, null, IBinder.FLAG_ONEWAY);
        } finally {
            callbackData.recycle();
        }
    }

    private static Bundle buildAttachReply(int version, boolean permissionGranted,
            boolean shouldShowRationale) {
        Bundle replyBundle = new Bundle();
        replyBundle.putInt("shizuku:attach-reply-uid", Process.myUid());
        replyBundle.putInt("shizuku:attach-reply-version", version);
        replyBundle.putInt("shizuku:attach-reply-patch-version",
                LibreLuokaHybridServer.SERVER_PATCH_VERSION);
        replyBundle.putString("shizuku:attach-reply-secontext",
                LibreLuokaHybridServer.currentSelinuxContext());
        replyBundle.putBoolean("shizuku:attach-reply-permission-granted", permissionGranted);
        replyBundle.putBoolean(
                "shizuku:attach-reply-should-show-request-permission-rationale",
                shouldShowRationale);
        return replyBundle;
    }

    private static String newPermissionRequestToken() {
        byte[] bytes = new byte[16];
        LibreLuokaHybridServer.sPermissionRequestRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static void expirePendingPermissionRequest(
            int uid, int pid, int requestCode, String requestToken) {
        ClientRegistry.ClientRecord<IBinder> record =
                LibreLuokaHybridServer.findExactClient(uid, pid);
        if (record == null) return;
        PendingPermissionRequestStore.Entry expired =
                record.pendingRequests.takeExpired(requestCode, requestToken);
        if (expired == null) return;
        expired.withdraw();
        LibreLuokaHybridServer.log("requestPermission timed out: uid=" + uid + " pid=" + pid
                + " code=" + requestCode);
        sendDispatchRequestPermissionResult(record, requestCode, false, false);
    }

    private static void failPendingPermissionRequest(
            int uid, int pid, int requestCode, String requestToken, String reason) {
        ClientRegistry.ClientRecord<IBinder> record =
                LibreLuokaHybridServer.findExactClient(uid, pid);
        if (record == null) return;
        PendingPermissionRequestStore.Entry failed =
                record.pendingRequests.remove(requestCode, requestToken);
        if (failed == null) return;
        failed.withdraw();
        LibreLuokaHybridServer.log("requestPermission delivery failed: uid=" + uid + " pid=" + pid
                + " code=" + requestCode + " reason=" + reason);
        sendDispatchRequestPermissionResult(record, requestCode, false, false);
    }

    // A background manager cannot bring the next dialog to the foreground.
    // Only the manager can signal the server, and it cannot supply launch arguments.
    private static final class DialogLauncher extends Binder {
        private static final String DESCRIPTOR = "io.github.libreluoka.PermissionDialogLauncher";
        // Both installation and execution run on the serial manager request executor.
        private Runnable launch;

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags);
            LibreLuokaHybridServer.enforceManagerPermission();
            data.enforceInterface(DESCRIPTOR);
            data.enforceNoDataAvail();
            if (!LibreLuokaHybridServer.sManagerRequestExecutor.tryExecute(this::present)) {
                LibreLuokaHybridServer.log("queued dialog deferred: manager request queue full");
            }
            return true;
        }

        void present() {
            Runnable action = launch;
            launch = null;
            if (action != null) action.run();
        }
    }

    private static void requestPermissionFromManager(int uid, int pid, int userId,
            String packageName, String signingDigest, int requestCode, int serverMode,
            PendingPermissionRequestStore.Entry pending) {
        boolean requiresUserDecision = pending != null;
        String requestToken = pending != null ? pending.token : "";
        boolean accepted = LibreLuokaHybridServer.sManagerRequestExecutor.tryExecute(() -> {
            if (pending != null && pending.isWithdrawn()) return;
            String safePackageName = packageName != null ? packageName : "";
            String safeSigningDigest = signingDigest != null ? signingDigest : "";
            Bundle extras = new Bundle();
            extras.putInt("uid", uid);
            extras.putInt("pid", pid);
            extras.putInt("userId", userId);
            extras.putString("packageName", safePackageName);
            extras.putString("signingDigest", safeSigningDigest);
            extras.putInt("requestCode", requestCode);
            extras.putInt("serverMode", serverMode);
            extras.putBoolean("requiresUserDecision", requiresUserDecision);
            extras.putBinder("requestLifetime", LibreLuokaHybridServer.sPermissionRequestLifetime);
            extras.putString("requestToken", requestToken);
            extras.putBoolean("serverLaunchesDialog", true);
            DialogLauncher launcher = pending == null ? null : new DialogLauncher();
            if (launcher != null) extras.putBinder("launchPresentation", launcher);

            Object activityService = null;
            IBinder providerToken = new Binder();
            Bundle replyBundle = null;
            try {
                activityService = LibreLuokaHybridServer.getActivityManager();
                Object provider = LibreLuokaProviderDelivery.getContentProvider(
                        activityService, LibreLuokaHybridServer.MANAGER_AUTHORITY, 0,
                        providerToken);
                if (provider == null) {
                    LibreLuokaHybridServer.log("requestPermissionFromManager: provider unavailable for "
                            + LibreLuokaHybridServer.MANAGER_AUTHORITY);
                    if (requiresUserDecision) {
                        failPendingPermissionRequest(uid, pid, requestCode, requestToken,
                                "manager provider unavailable");
                    }
                    return;
                }

                AttributionSource attrSource = new AttributionSource.Builder(Process.myUid())
                        .setPackageName("com.android.shell")
                        .build();
                Method callMethod = provider.getClass().getMethod("call",
                        AttributionSource.class, String.class, String.class,
                        String.class, Bundle.class);
                Object result = callMethod.invoke(provider, attrSource,
                        LibreLuokaHybridServer.MANAGER_AUTHORITY,
                        "requestPermission", null, extras);
                if (result instanceof Bundle) {
                    replyBundle = (Bundle) result;
                    if (pending != null) {
                        Messenger dismiss = replyBundle.getParcelable(
                                "withdrawPresentation", Messenger.class);
                        if (dismiss != null) pending.onWithdrawal(() -> {
                            try {
                                dismiss.send(Message.obtain());
                            } catch (RemoteException ignored) {
                                // The manager process that owned this presentation exited.
                            }
                        });
                    }
                }
                LibreLuokaHybridServer.log("requestPermissionFromManager: uid=" + uid
                        + " pid=" + pid + " pkg=" + packageName
                        + " requestCode=" + requestCode + " requestToken=" + requestToken
                        + " reply=" + result);
            } catch (Exception e) {
                LibreLuokaHybridServer.log("requestPermissionFromManager failed: "
                        + e.getMessage());
                if (requiresUserDecision) {
                    failPendingPermissionRequest(uid, pid, requestCode, requestToken,
                            "manager provider call failed");
                }
                return;
            } finally {
                if (activityService != null) {
                    try {
                        LibreLuokaProviderDelivery.removeContentProvider(
                                activityService, LibreLuokaHybridServer.MANAGER_AUTHORITY,
                                providerToken);
                    } catch (Exception e) {
                        LibreLuokaHybridServer.log("requestPermissionFromManager release failed: "
                                + e.getMessage());
                    }
                }
            }

            if (launcher != null && !pending.isWithdrawn() && replyBundle != null) {
                int presentationId = replyBundle.getInt("presentationId", -1);
                String presentationNonce = replyBundle.getString("presentationNonce", "");
                launcher.launch = () -> {
                    ClientRegistry.ClientRecord<IBinder> record =
                            LibreLuokaHybridServer.findExactClient(uid, pid);
                    if (record == null || !record.pendingRequests.claimPresentation(
                            requestCode, requestToken)) return;
                    launchPermissionDialogFromServer(
                            presentationId, presentationNonce,
                            userId, uid, pid, requestCode, serverMode,
                            safePackageName, safeSigningDigest, requestToken);
                };
                if (replyBundle.getBoolean("shouldLaunchDialog", false)) launcher.present();
            }
        });
        if (!accepted) {
            LibreLuokaHybridServer.log("requestPermissionFromManager rejected: manager queue full uid="
                    + uid + " pid=" + pid + " code=" + requestCode);
            if (requiresUserDecision) {
                failPendingPermissionRequest(uid, pid, requestCode, requestToken,
                        "manager request queue full");
            }
        }
    }

    static String[] buildPermissionDialogCommand(
            String[] prefix,
            int presentationId,
            String presentationNonce,
            int userId,
            int uid,
            int pid,
            int requestCode,
            int serverMode,
            String packageName,
            String signingDigest,
            String requestToken) {
        String component = LibreLuokaHybridServer.MANAGER_PACKAGE + "/" + PERMISSION_DIALOG_CLASS;
        int flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                | android.content.Intent.FLAG_ACTIVITY_MULTIPLE_TASK;
        String[] tail = {
                "--user", "0",
                "-n", component,
                "-f", String.valueOf(flags),
                "--ei", PERMISSION_INTENT_PREFIX + "presentationId", String.valueOf(presentationId),
                "--es", PERMISSION_INTENT_PREFIX + "presentationNonce",
                presentationNonce != null ? presentationNonce : "",
                "--ei", PERMISSION_INTENT_PREFIX + "userId", String.valueOf(userId),
                "--ei", PERMISSION_INTENT_PREFIX + "uid", String.valueOf(uid),
                "--ei", PERMISSION_INTENT_PREFIX + "pid", String.valueOf(pid),
                "--ei", PERMISSION_INTENT_PREFIX + "requestCode", String.valueOf(requestCode),
                "--ei", PERMISSION_INTENT_PREFIX + "serverMode", String.valueOf(serverMode),
                "--es", PERMISSION_INTENT_PREFIX + "packageName",
                packageName != null ? packageName : "",
                "--es", PERMISSION_INTENT_PREFIX + "signingDigest",
                signingDigest != null ? signingDigest : "",
                "--es", PERMISSION_INTENT_PREFIX + "requestToken",
                requestToken != null ? requestToken : "",
        };
        String[] command = new String[prefix.length + tail.length];
        System.arraycopy(prefix, 0, command, 0, prefix.length);
        System.arraycopy(tail, 0, command, prefix.length, tail.length);
        return command;
    }

    private static void launchPermissionDialogFromServer(
            int presentationId,
            String presentationNonce,
            int userId,
            int uid,
            int pid,
            int requestCode,
            int serverMode,
            String packageName,
            String signingDigest,
            String requestToken) {
        String[] cmdCommand = buildPermissionDialogCommand(
                new String[]{"/system/bin/cmd", "activity", "start-activity"},
                presentationId, presentationNonce, userId, uid, pid,
                requestCode, serverMode, packageName, signingDigest, requestToken);
        if (runDialogLaunchProcess(cmdCommand, "cmd", presentationId)) {
            return;
        }
        String[] amCommand = buildPermissionDialogCommand(
                new String[]{"/system/bin/am", "start"},
                presentationId, presentationNonce, userId, uid, pid,
                requestCode, serverMode, packageName, signingDigest, requestToken);
        runDialogLaunchProcess(amCommand, "am", presentationId);
    }

    private static boolean runDialogLaunchProcess(
            String[] command, String label, int presentationId) {
        try {
            java.lang.Process process = new ProcessBuilder(command).start();
            try {
                process.getOutputStream().close();
            } catch (Exception ignored) {
            }
            ProcessDrainer.Result result = ProcessDrainer.drainAndWait(
                    process,
                    "perm-dialog-" + label,
                    PERMISSION_DIALOG_LAUNCH_TIMEOUT_SECONDS,
                    TimeUnit.SECONDS);
            String output = result.combinedOutput();
            if (!result.timedOut && result.exitCode == 0
                    && !output.contains("Error:") && !output.contains("Exception")) {
                LibreLuokaHybridServer.log("launched permission dialog via " + label
                        + " presentationId=" + presentationId);
                return true;
            }
            LibreLuokaHybridServer.log("permission dialog launch via " + label
                    + " failed (exit=" + result.exitCode + ", timedOut=" + result.timedOut + "): "
                    + output.trim());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            LibreLuokaHybridServer.log("permission dialog launch via " + label + " interrupted");
        } catch (Exception error) {
            LibreLuokaHybridServer.log("permission dialog launch via " + label + " threw: "
                    + error.getMessage());
        }
        return false;
    }
}
