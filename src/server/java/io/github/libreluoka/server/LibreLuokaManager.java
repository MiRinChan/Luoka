package io.github.libreluoka.server;

// LibreLuoka CLI Manager.
//
// A command-line tool to manage the LibreLuoka server: grant/deny/revoke permissions,
// list status, and request exit. Run via app_process as Shell.
//
// Usage:
//   CLASSPATH=<dex> app_process /system/bin io.github.libreluoka.server.LibreLuokaManager <authority> <command> [args...]
//
// Commands:
//   status              — show server version and uid
//   grant <uid>         — grant permission to uid (FLAG_ALLOWED=2)
//   deny <uid>          — deny permission to uid (FLAG_DENIED=4)
//   hide <uid>          — hide uid (FLAG_HIDDEN=8)
//   revoke <uid>        — alias for deny
//   flags <uid>         — show current flags for uid
//   exit                — request graceful server shutdown

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;

import java.lang.reflect.Method;

public class LibreLuokaManager {
    private static final String TAG = "LibreLuokaManager";
    private static final String DESCRIPTOR = "moe.shizuku.server.IShizukuService";

    private static final int CODE_GET_VERSION = 3;
    private static final int CODE_GET_UID = 4;
    private static final int CODE_EXIT = 101;
    private static final int CODE_GET_FLAGS = 106;
    private static final int CODE_UPDATE_FLAGS = 107;
    private static final int CODE_DISPATCH_PERMISSION_RESULT = 105;
    private static final int CODE_GET_GRANT_SNAPSHOTS = 110;
    private static final int CODE_UPDATE_GRANT_SNAPSHOT = 111;

    private static void log(String msg) { System.out.println(msg); }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception error) {
            String message = error.getMessage();
            log("Error: " + (message != null ? message : error.getClass().getSimpleName()));
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        if (args.length < 2) {
            printUsage();
            System.exit(1);
        }

        String authority = args[0];
        String command = args[1];

        IBinder server = getServerBinder(authority);
        if (server == null) {
            log("Error: could not connect to server via " + authority);
            System.exit(1);
        }

        switch (command) {
            case "status":
                doStatus(server);
                break;
            case "diagnostics":
                Parcel data = Parcel.obtain(), reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    if (!server.transact(LibreLuokaHybridServer.CODE_GET_DIAGNOSTICS, data, reply, 0)) {
                        throw new IllegalStateException("Server does not support diagnostics");
                    }
                    reply.readException();
                    log(reply.readString());
                } finally {
                    data.recycle();
                    reply.recycle();
                }
                break;
            case "grant":
                requireArg(args, 2, "uid");
                doUpdateFlags(server, Integer.parseInt(args[2]), 2 | 4 | 8, 2);
                log("Granted uid " + args[2]);
                break;
            case "deny":
            case "revoke":
                requireArg(args, 2, "uid");
                doUpdateFlags(server, Integer.parseInt(args[2]), 2 | 4 | 8, 4);
                log("Denied uid " + args[2]);
                break;
            case "hide":
                requireArg(args, 2, "uid");
                doUpdateFlags(server, Integer.parseInt(args[2]), 2 | 4 | 8, 8);
                log("Hidden uid " + args[2]);
                break;
            case "flags":
                requireArg(args, 2, "uid");
                int flags = doGetFlags(server, Integer.parseInt(args[2]), 0xFFFF);
                String desc = flags == 2 ? "ALLOWED" : flags == 4 ? "DENIED"
                        : flags == 8 ? "HIDDEN" : "UNKNOWN(" + flags + ")";
                log("Flags for uid " + args[2] + ": " + desc + " (raw=" + flags + ")");
                break;
            case "snapshots":
                doGrantSnapshots(server);
                break;
            case "exact":
                requireArg(args, 7, "user uid package digest mode grant|deny|hide");
                int exactValue = "grant".equals(args[7]) ? 2
                        : "deny".equals(args[7]) ? 4
                        : "hide".equals(args[7]) ? 8 : -1;
                if (exactValue < 0) throw new IllegalArgumentException(
                        "exact decision must be grant, deny, or hide");
                doUpdateExact(server, Integer.parseInt(args[2]), Integer.parseInt(args[3]),
                        args[4], args[5], Integer.parseInt(args[6]), exactValue);
                break;
            case "exit":
                doExit(server);
                log("Exit request sent.");
                break;
            case "confirm":
                requireArg(args, 6, "uid pid requestCode requestToken decision");
                doConfirm(server, Integer.parseInt(args[2]), Integer.parseInt(args[3]),
                        Integer.parseInt(args[4]), args[5], args[6]);
                break;
            default:
                log("Unknown command: " + command);
                printUsage();
                System.exit(1);
        }
    }

    private static void printUsage() {
        log("Usage: LibreLuokaManager <authority> <command> [args...]");
        log("Commands: status, diagnostics, grant <uid>, deny <uid>, hide <uid>, flags <uid>, snapshots, exit");
        log("          exact <user> <uid> <package> <digest> <mode> <grant|deny|hide>");
        log("          confirm <uid> <pid> <requestCode> <requestToken> <allow|deny|onetime>");
    }

    private static void requireArg(String[] args, int index, String name) {
        if (args.length <= index) {
            log("Error: missing argument: " + name);
            System.exit(1);
        }
    }

    private static void doStatus(IBinder server) throws Exception {
        // getVersion (code 3)
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESCRIPTOR);
            server.transact(CODE_GET_VERSION, d, r, 0);
            r.readException();
            int version = r.readInt();
            log("Server version: " + version);
        } finally { d.recycle(); r.recycle(); }

        // getUid (code 4)
        d = Parcel.obtain(); r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESCRIPTOR);
            server.transact(CODE_GET_UID, d, r, 0);
            r.readException();
            int uid = r.readInt();
            log("Server uid: " + uid);
        } finally { d.recycle(); r.recycle(); }
    }

    private static int doGetFlags(IBinder server, int uid, int mask) throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESCRIPTOR);
            d.writeInt(uid);
            d.writeInt(mask);
            server.transact(CODE_GET_FLAGS, d, r, 0);
            r.readException();
            return r.readInt();
        } finally { d.recycle(); r.recycle(); }
    }

    private static void doUpdateFlags(IBinder server, int uid, int mask, int value)
            throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESCRIPTOR);
            d.writeInt(uid);
            d.writeInt(mask);
            d.writeInt(value);
            server.transact(CODE_UPDATE_FLAGS, d, r, 0);
            r.readException();
        } finally { d.recycle(); r.recycle(); }
    }

    private static void doExit(IBinder server) throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESCRIPTOR);
            server.transact(CODE_EXIT, d, r, 0);
            r.readException();
        } finally { d.recycle(); r.recycle(); }
    }

    private static void doGrantSnapshots(IBinder server) throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESCRIPTOR);
            server.transact(CODE_GET_GRANT_SNAPSHOTS, d, r, 0);
            r.readException();
            java.util.ArrayList<String> fields = new java.util.ArrayList<>();
            r.readStringList(fields);
            if (fields.size() % 6 != 0) {
                throw new IllegalStateException("malformed grant snapshot reply");
            }
            for (int i = 0; i < fields.size(); i += 6) {
                log("snapshot package=" + fields.get(i) + " digest=" + fields.get(i + 1)
                        + " uid=" + fields.get(i + 2) + " user=" + fields.get(i + 3)
                        + " mode=" + fields.get(i + 4) + " flags=" + fields.get(i + 5));
            }
            log("Grant snapshots: " + (fields.size() / 6));
        } finally { d.recycle(); r.recycle(); }
    }

    private static void doUpdateExact(IBinder server, int userId, int uid, String packageName,
            String digest, int mode, int value) throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESCRIPTOR);
            d.writeInt(userId);
            d.writeInt(uid);
            d.writeString(packageName);
            d.writeString(digest);
            d.writeInt(mode);
            d.writeInt(value);
            server.transact(CODE_UPDATE_GRANT_SNAPSHOT, d, r, 0);
            r.readException();
            log("Updated exact grant package=" + packageName + " user=" + userId
                    + " uid=" + uid + " value=" + value);
        } finally { d.recycle(); r.recycle(); }
    }

    private static void doConfirm(IBinder server, int uid, int pid, int requestCode,
            String requestToken, String decision) throws Exception {
        if (requestToken == null || requestToken.isEmpty()) {
            throw new IllegalArgumentException("missing request token");
        }
        boolean allowed = "allow".equals(decision) || "onetime".equals(decision);
        boolean onetime = "onetime".equals(decision);
        if (!allowed && !"deny".equals(decision)) {
            throw new IllegalArgumentException("decision must be allow, deny, or onetime");
        }
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESCRIPTOR);
            d.writeInt(uid);
            d.writeInt(pid);
            d.writeInt(requestCode);
            Bundle result = new Bundle();
            result.putString("libreluoka:request-token", requestToken);
            result.putBoolean("shizuku:request-permission-reply-allowed", allowed);
            result.putBoolean("shizuku:request-permission-reply-is-onetime", onetime);
            d.writeInt(1);
            result.writeToParcel(d, 0);
            server.transact(CODE_DISPATCH_PERMISSION_RESULT, d, r, 0);
            r.readException();
            log("Confirmed uid=" + uid + " pid=" + pid + " requestCode=" + requestCode
                    + " allowed=" + allowed + " onetime=" + onetime);
        } finally { d.recycle(); r.recycle(); }
    }

    private static IBinder getServerBinder(String authority) throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder activityBinder = (IBinder) sm.getMethod("getService", String.class)
                .invoke(null, "activity");
        Object iam = AndroidCompat.asActivityManager(activityBinder);
        IBinder token = new Binder();
        boolean acquired = false;
        try {
            Object provider = AndroidCompat.getContentProviderExternal(
                    iam, authority, 0, token, "com.android.shell");
            if (provider == null) return null;
            acquired = true;
            Bundle result = AndroidCompat.callContentProvider(provider, authority,
                    Process.myUid(), "com.android.shell", "getBinder", null, new Bundle());
            if (result == null) return null;
            result.setClassLoader(LibreLuokaManager.class.getClassLoader());
            moe.shizuku.api.BinderContainer container = AndroidCompat.getParcelable(
                    result, "moe.shizuku.privileged.api.intent.extra.BINDER",
                    moe.shizuku.api.BinderContainer.class);
            return container == null ? null : container.binder;
        } finally {
            if (acquired) {
                try {
                    AndroidCompat.removeContentProviderExternal(iam, authority, 0, token);
                } catch (Exception ignored) {
                }
            }
        }
    }
}
