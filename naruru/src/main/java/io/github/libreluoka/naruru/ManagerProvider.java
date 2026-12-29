package io.github.libreluoka.naruru;

import io.github.libreluoka.naruru.scripts.ScriptBus;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Messenger;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

/**
 * ContentProvider (authority {@code moe.shizuku.privileged.api.manager}) that receives
 * permission prompt requests from the privileged server (UID 0 or UID 2000).
 */
public class ManagerProvider extends ContentProvider {
    private static final String TAG = "ManagerProvider";

    private static final int UID_ROOT = 0;
    private static final int UID_SHELL = 2000;
    private static final int PER_USER_RANGE = 100000;

    private IBinder lifetime;
    private IBinder.DeathRecipient onServerDeath;

    @Override
    public boolean onCreate() {
        Context context = getContext();
        if (context == null) return false;
        ScriptBus.initialize(context);
        NaruruBridge.init();
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if ("requestPermission".equals(method) && extras != null) {
            return handleRequestPermission(extras);
        }
        return null;
    }

    private synchronized Bundle handleRequestPermission(Bundle extras) {
        int callingUid = Binder.getCallingUid();
        if (!isAllowedCaller(callingUid)) {
            Log.w(TAG, "requestPermission REJECTED: caller uid=" + callingUid
                    + " is not Shell/root");
            return null;
        }

        int uid = extras.getInt("uid", -1);
        int pid = extras.getInt("pid", -1);
        int userId = extras.getInt("userId", uid / 100000);
        String packageName = extras.getString("packageName", "");
        String signingDigest = extras.getString("signingDigest", "");
        int requestCode = extras.getInt("requestCode", 0);
        int serverMode = extras.getInt("serverMode", 0);
        boolean requiresUserDecision = extras.getBoolean("requiresUserDecision", true);
        String requestToken = extras.getString("requestToken", "");

        if (uid < 0 || packageName.isEmpty() || (requiresUserDecision && requestToken.isEmpty())) {
            Log.w(TAG, "requestPermission REJECTED: missing uid/packageName/token"
                    + " uid=" + uid + " pkg=" + packageName);
            return null;
        }
        if (!packageBelongsToUid(packageName, uid, userId)) {
            Log.w(TAG, "requestPermission REJECTED: package " + packageName
                    + " does not belong to uid=" + uid + " userId=" + userId);
            return null;
        }
        Log.i(TAG, "Permission request: pkg=" + packageName + " uid=" + uid
                + " pid=" + pid + " userId=" + userId
                + " digest=" + signingDigest
                + " code=" + requestCode + " mode=" + serverMode
                + " callerUid=" + callingUid);

        if (!observeServer(extras.getBinder("requestLifetime"))) return null;
        if (!requiresUserDecision) {
            Log.i(TAG, "attach observed: pkg=" + packageName + " uid=" + uid
                    + " code=" + requestCode);
            Bundle result = new Bundle();
            result.putBoolean("queued", false);
            result.putBoolean("dialogLaunched", false);
            result.putBoolean("shouldLaunchDialog", false);
            return result;
        }

        boolean serverLaunchesDialog = extras.getBoolean("serverLaunchesDialog", false);
        PermissionRequest request = NaruruBridge.enqueuePermissionRequest(uid, pid, userId,
                packageName, signingDigest, requestCode, serverMode, requestToken);
        IBinder launcher = extras.getBinder("launchPresentation");
        if (launcher != null) request.setServerLauncher(() -> signalLauncher(launcher));
        boolean shouldLaunch = NaruruBridge.isOldestPendingRequest(request);
        boolean launched = shouldLaunch && !serverLaunchesDialog && launchPermissionDialog(request);
        Bundle result = new Bundle();
        result.putInt("presentationId", request.presentationId);
        result.putString("presentationNonce", request.presentationNonce);
        // Each endpoint can only dismiss its own presentation. The client's
        // application Binder never leaves the server.
        result.putParcelable("withdrawPresentation", new Messenger(
                new Handler(Looper.getMainLooper(), message -> {
                    if (message.sendingUid != callingUid) return true;
                    PermissionRequest next;
                    synchronized (ManagerProvider.this) {
                        next = NaruruBridge.withdrawPermissionRequest(request);
                    }
                    Log.i(TAG, "Withdrew permission request presentationId="
                            + request.presentationId + " uid=" + uid + " pid=" + pid);
                    if (NaruruBridge.isOldestPendingRequest(next) && !next.launchFromServer()) {
                        launchPermissionDialog(next);
                    }
                    return true;
                })));
        result.putBoolean("queued", true);
        result.putBoolean("shouldLaunchDialog", shouldLaunch);
        result.putBoolean("dialogLaunched", launched);
        return result; // non-null = request accepted
    }

    private static void signalLauncher(IBinder launcher) {
        Parcel data = ApiCompat.obtainParcel(launcher);
        try {
            data.writeInterfaceToken("io.github.libreluoka.PermissionDialogLauncher");
            launcher.transact(IBinder.FIRST_CALL_TRANSACTION, data, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException dead) {
            Log.w(TAG, "Server exited while advancing the permission queue", dead);
        } finally {
            data.recycle();
        }
    }

    private boolean observeServer(IBinder token) {
        if (token == null) return true; // Older servers omit the lifetime token.
        if (token == lifetime) return token.isBinderAlive();
        IBinder.DeathRecipient recipient = () -> serverDied(token);
        try {
            token.linkToDeath(recipient, 0);
        } catch (RemoteException dead) {
            return false;
        }
        if (lifetime != null) {
            lifetime.unlinkToDeath(onServerDeath, 0);
            NaruruBridge.cancelPendingPermissionRequests();
        }
        lifetime = token;
        onServerDeath = recipient;
        return true;
    }

    private synchronized void serverDied(IBinder token) {
        if (token != lifetime) return;
        lifetime = null;
        onServerDeath = null;
        NaruruBridge.cancelPendingPermissionRequests();
    }

    private static boolean isAllowedCaller(int callingUid) {
        if (callingUid == UID_ROOT) return true;
        if (callingUid == UID_SHELL) return true;
        return false;
    }

    private boolean packageBelongsToUid(String packageName, int uid, int userId) {
        Context context = getContext();
        if (context == null || userId < 0 || uid < 0) return false;
        int appId = uid % PER_USER_RANGE;
        if (uid / PER_USER_RANGE != userId || appId < 0 || appId >= PER_USER_RANGE) {
            return false;
        }
        try {
            String[] packages = context.getPackageManager().getPackagesForUid(uid);
            if (packages == null) return false;
            for (String ownedPackage : packages) {
                if (packageName.equals(ownedPackage)) return true;
            }
        } catch (SecurityException denied) {
            Log.w(TAG, "Unable to resolve package identity for user " + userId, denied);
        }
        return false;
    }

    // Current servers launch the oldest queued request directly. Older servers delegate here.
    private boolean launchPermissionDialog(PermissionRequest request) {
        Context context = getContext();
        if (context == null) return false;
        long token = Binder.clearCallingIdentity();
        try {
            Intent intent = new Intent(context, PermissionDialogActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PermissionRequestIntent.put(intent, request);
            context.startActivity(intent);
            return true;
        } catch (RuntimeException error) {
            Log.w(TAG, "Permission dialog launch rejected; request remains pending", error);
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
