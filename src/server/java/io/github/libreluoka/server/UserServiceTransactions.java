package io.github.libreluoka.server;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Handles User Service lifecycle transactions ({@code addUserService}, {@code removeUserService},
 * {@code attachUserService}) and retirement callbacks.
 */
final class UserServiceTransactions {
    private UserServiceTransactions() {}

    // attachUserService (code 102).
    //
    // Wire format: interfaceToken + StrongBinder(serviceBinder) + Int(1) + Bundle(token).
    // The User Service process sends its IBinder back. Server matches token, stores binder,
    // and notifies all pending connections via IShizukuServiceConnection.connected().
    static boolean handleAttachUserService(ClassLoader classLoader, Parcel data, Parcel reply)
            throws android.os.RemoteException {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);

        IBinder serviceBinder = data.readStrongBinder();
        if (serviceBinder == null) {
            LibreLuokaHybridServer.log("attachUserService: null service binder");
            if (reply != null) reply.writeNoException();
            return true;
        }

        int hasBundleFlag = data.readInt();
        String token = null;
        if (hasBundleFlag == 1) {
            Bundle options = data.readBundle(classLoader);
            if (options != null) {
                token = options.getString("shizuku:user-service-arg-token");
            }
        }

        if (token == null || token.isEmpty()) {
            LibreLuokaHybridServer.log("attachUserService: no token in options");
            if (reply != null) reply.writeNoException();
            return true;
        }

        int callingUid = Binder.getCallingUid();
        int callingPid = Binder.getCallingPid();
        UserServiceController.Attach<IBinder, IBinder> attach =
                LibreLuokaHybridServer.sUserServices.attach(
                        token, serviceBinder,
                        process -> callingUid == Process.myUid() && process.id() == callingPid);
        if (!attach.accepted) {
            LibreLuokaHybridServer.log("attachUserService: rejected token=" + token
                    + " caller=" + callingUid + ":" + callingPid);
            if (reply != null) reply.writeNoException();
            return true;
        }

        LibreLuokaHybridServer.log("attachUserService: token=" + token + " binder=" + serviceBinder
                + " connections=" + attach.connections.size());

        for (IBinder conn : attach.connections) {
            sendConnected(conn, attach.service);
        }

        final String deathToken = token;
        try {
            serviceBinder.linkToDeath(new IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    LibreLuokaHybridServer.log("userService died: token=" + deathToken);
                    LibreLuokaHybridServer.sUserServices.serviceDied(deathToken, serviceBinder);
                }
            }, 0);
        } catch (android.os.RemoteException e) {
            LibreLuokaHybridServer.log("attachUserService: binder already dead for token=" + token);
            LibreLuokaHybridServer.sUserServices.serviceDied(token, serviceBinder);
        }

        if (reply != null) reply.writeNoException();
        return true;
    }

    // addUserService (code 12).
    //
    // Wire: interfaceToken + StrongBinder(IShizukuServiceConnection) + Int(1) + Bundle(args)
    // Returns int: version code of existing alive service, 0 for newly started, -1 for noCreate fail.
    static boolean handleAddUserService(ClassLoader classLoader, Parcel data, Parcel reply)
            throws android.os.RemoteException {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);

        IBinder connBinder = data.readStrongBinder();
        int hasBundleFlag = data.readInt();
        Bundle args = null;
        if (hasBundleFlag == 1) {
            args = data.readBundle(classLoader);
        }
        if (args == null) args = new Bundle();

        // The Shizuku API stores the component as a ComponentName Parcelable
        // (not a String), so we must read it as getParcelable first.
        String component = null;
        android.content.ComponentName componentObj = AndroidCompat.getParcelable(
                args, "shizuku:user-service-arg-component",
                android.content.ComponentName.class);
        if (componentObj != null) {
            component = componentObj.getPackageName() + "/"
                    + componentObj.getClassName();
        }
        if (component == null) {
            component = args.getString("shizuku:user-service-arg-component");
        }
        String tag = args.getString("shizuku:user-service-arg-tag");
        String processName = args.getString("shizuku:user-service-arg-process-name");
        boolean debuggable = args.getBoolean("shizuku:user-service-arg-debuggable", false);
        int versionCode = args.getInt("shizuku:user-service-arg-version-code", 1);
        boolean daemon = args.getBoolean("shizuku:user-service-arg-daemon", true);
        boolean noCreate = args.getBoolean("shizuku:user-service-arg-no-create", false);
        boolean use32BitAppProcess = args.getBoolean(
                "shizuku:user-service-arg-use-32-bit-app-process", false);

        String packageName = null, className = null;
        if (component != null && component.contains("/")) {
            String[] parts = component.split("/", 2);
            packageName = parts[0];
            className = parts[1].startsWith(".")
                    ? packageName + parts[1] : parts[1];
        }

        int callingUid = Binder.getCallingUid();
        int callingPid = Binder.getCallingPid();
        int callingUserId = callingUid / 100000;
        if (callingPid != Process.myPid()
                && !LibreLuokaHybridServer.sClientAccessPolicy.isCallerAllowed(
                        callingUid, callingPid)) {
            LibreLuokaHybridServer.log("addUserService: REJECTED — caller uid=" + callingUid
                    + " pid=" + callingPid + " has no active grant");
            throw new SecurityException(
                    "addUserService requires an active Shizuku permission grant");
        }

        if (callingPid != Process.myPid()) {
            try {
                LibreLuokaHybridServer.sPackageIdentityResolver.verifyPackageBelongsToUid(
                        packageName, callingUid);
            } catch (Exception e) {
                LibreLuokaHybridServer.log("addUserService: REJECTED — package " + packageName
                        + " not owned by uid " + callingUid + ": " + e.getMessage());
                throw new SecurityException(
                        "addUserService component package does not belong to caller");
            }
        }

        // Reject 32-bit requests early on 64-bit-only devices where app_process32 is absent.
        if (use32BitAppProcess) {
            if (!new java.io.File("/system/bin/app_process32").exists()) {
                LibreLuokaHybridServer.log("addUserService: REJECTED 32-bit app_process32 unavailable"
                        + " package=" + packageName + " tag=" + tag);
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt(-1);
                }
                return true;
            }
        }

        UserServiceController.Key key = UserServiceController.Key.of(
                callingUserId, callingUid, packageName, className, tag);

        LibreLuokaHybridServer.log("addUserService: user=" + callingUserId
                + " key=" + key.packageName + ":" + key.serviceId
                + " version=" + versionCode
                + " daemon=" + daemon + " processName=" + processName);

        String token = java.util.UUID.randomUUID().toString()
                + "-" + System.currentTimeMillis();

        UserServiceController.Reservation<IBinder, IBinder, ProcessGroup> reservation;
        try {
            reservation = LibreLuokaHybridServer.sUserServices.reserve(
                    key, token, versionCode, daemon, noCreate, connBinder);
        } catch (IllegalArgumentException e) {
            LibreLuokaHybridServer.log("addUserService: duplicate token: " + e.getMessage());
            throw new SecurityException("addUserService duplicate token");
        } catch (RejectedExecutionException e) {
            LibreLuokaHybridServer.log("addUserService: scheduler rejected: " + e.getMessage());
            if (reply != null) {
                reply.writeNoException();
                reply.writeInt(-1);
            }
            return true;
        }

        ClientRegistry.ClientRecord<IBinder> callerRecord =
                LibreLuokaHybridServer.findExactClient(callingUid, callingPid);
        int callingApiVersion = (callerRecord != null && callerRecord.apiVersion > 0)
                ? callerRecord.apiVersion
                : LibreLuokaHybridServer.SERVER_VERSION;

        switch (reservation.kind) {
            case NOT_FOUND: {
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt((noCreate && callingApiVersion < 13) ? 1 : -1);
                }
                return true;
            }
            case PENDING: {
                linkConnectionDeath(reservation.token, connBinder);
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt((noCreate && callingApiVersion < 13) ? 1 : -1);
                }
                return true;
            }
            case ALIVE: {
                linkConnectionDeath(reservation.token, connBinder);
                sendConnected(connBinder, reservation.service);
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt((noCreate && callingApiVersion < 13) ? 0 : reservation.version);
                }
                return true;
            }
            case WAITING: {
                linkConnectionDeath(reservation.token, connBinder);
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt(reservation.version);
                }
                return true;
            }
            case CREATED:
                break;
            default:
                throw new IllegalStateException(
                        "unexpected reservation kind: " + reservation.kind);
        }

        linkConnectionDeath(token, connBinder);
        for (UserServiceController.Cleanup<IBinder, IBinder, ProcessGroup> c
                : reservation.cleanup) {
            retireUserService(c);
        }

        String apkClasspath = LibreLuokaHybridServer.sPackageIdentityResolver.getPackageClasspath(
                packageName, callingUserId);
        if (apkClasspath == null) {
            LibreLuokaHybridServer.log("addUserService: could not resolve APK classpath for "
                    + packageName + " user=" + callingUserId);
            LibreLuokaHybridServer.sUserServices.launchFailed(token);
            if (reply != null) {
                reply.writeNoException();
                reply.writeInt(-1);
            }
            return true;
        }

        String serverDex = LibreLuokaHybridServer.sServerDexPath;
        if (serverDex == null) {
            LibreLuokaHybridServer.log("addUserService: server dex path unknown, cannot launch");
            LibreLuokaHybridServer.sUserServices.launchFailed(token);
            if (reply != null) {
                reply.writeNoException();
                reply.writeInt(-1);
            }
            return true;
        }

        String appProcessBin = "/system/bin/app_process";
        if (use32BitAppProcess) {
            appProcessBin = "/system/bin/app_process32";
        }
        String serverAuthority = LibreLuokaProviderDelivery.resolveProviderAuthorityForPackage(
                packageName, callingUserId);

        String niceNameSuffix = processName != null && !processName.isEmpty()
                ? processName : (tag != null ? tag : className);
        String niceName = packageName + ":" + niceNameSuffix;
        String[] command = UserServiceLaunchCommand.build(
                appProcessBin, niceName, token, packageName, className,
                callingUid, callingUserId, serverAuthority, debuggable,
                android.os.Build.VERSION.SDK_INT);
        String[] environment = {
                // The package Context supplies the client class loader and JNI search path.
                "CLASSPATH=" + serverDex,
        };

        LibreLuokaHybridServer.log("addUserService: launching " + appProcessBin + " for "
                + packageName + " token=" + token + " debuggable=" + debuggable
                + " installedApks=" + apkClasspath);
        try {
            ProcessGroup process = ProcessGroup.startWithInheritedEnvironment(
                    command, environment, null, candidate -> {
                        if (!LibreLuokaHybridServer.sUserServices.launched(token, candidate)) {
                            throw new IllegalStateException(
                                    "User Service reservation retired before process start");
                        }
                    });
            process.discardOutput();
        } catch (Exception e) {
            LibreLuokaHybridServer.log("addUserService: launch failed: " + e.getMessage());
            LibreLuokaHybridServer.sUserServices.launchFailed(token);
            if (reply != null) {
                reply.writeNoException();
                reply.writeInt(-1);
            }
            return true;
        }

        LibreLuokaHybridServer.log("addUserService: started, user=" + callingUserId
                + " token=" + token);

        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(0);
        }
        return true;
    }

    // removeUserService (code 13).
    //
    // Wire: interfaceToken + StrongBinder(IShizukuServiceConnection) + Int(1) + Bundle(args)
    static boolean handleRemoveUserService(ClassLoader classLoader, Parcel data, Parcel reply)
            throws android.os.RemoteException {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);

        IBinder connBinder = data.readStrongBinder();
        int hasBundleFlag = data.readInt();
        Bundle args = null;
        if (hasBundleFlag == 1) {
            args = data.readBundle(classLoader);
        }
        if (args == null) args = new Bundle();

        boolean remove = !args.containsKey("shizuku:user-service-remove")
                || args.getBoolean("shizuku:user-service-remove", true);
        String component = null;
        android.content.ComponentName componentObj = AndroidCompat.getParcelable(
                args, "shizuku:user-service-arg-component",
                android.content.ComponentName.class);
        if (componentObj != null) {
            component = componentObj.getPackageName() + "/"
                    + componentObj.getClassName();
        }
        if (component == null) {
            component = args.getString("shizuku:user-service-arg-component");
        }
        String tag = args.getString("shizuku:user-service-arg-tag");

        String packageName = null, className = null;
        if (component != null && component.contains("/")) {
            String[] parts = component.split("/", 2);
            packageName = parts[0];
            className = parts[1].startsWith(".")
                    ? packageName + parts[1] : parts[1];
        }

        int callingUid = Binder.getCallingUid();
        int callingPid = Binder.getCallingPid();
        ClientRegistry.ClientRecord<IBinder> caller =
                LibreLuokaHybridServer.requireAllowedClient(callingUid, callingPid);
        if (!caller.packageName.equals(packageName)) {
            LibreLuokaHybridServer.log("removeUserService: REJECTED — caller " + caller.packageName
                    + " does not own component package " + packageName);
            throw new SecurityException("removeUserService caller does not own service");
        }

        UserServiceController.Key serviceKey = UserServiceController.Key.of(
                caller.userId, callingUid, packageName, className, tag);

        LibreLuokaHybridServer.log("removeUserService: key=" + serviceKey.packageName + ":"
                + serviceKey.serviceId + " remove=" + remove);

        boolean existed;
        if (remove) {
            existed = LibreLuokaHybridServer.sUserServices.remove(serviceKey);
        } else {
            existed = LibreLuokaHybridServer.sUserServices.disconnect(serviceKey, connBinder);
        }

        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(existed ? 0 : 1);
        }
        return true;
    }

    private static void sendConnected(IBinder conn, IBinder serviceBinder) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(LibreLuokaHybridServer.CONN_DESCRIPTOR);
            data.writeStrongBinder(serviceBinder);
            conn.transact(LibreLuokaHybridServer.CONN_CODE_CONNECTED, data, null,
                    IBinder.FLAG_ONEWAY);
        } catch (Exception e) {
            LibreLuokaHybridServer.log("sendConnected failed: " + e.getMessage());
        } finally {
            data.recycle();
        }
    }

    private static final java.util.Map<IBinder, IBinder.DeathRecipient> sConnectionDeaths =
            new java.util.IdentityHashMap<>();

    private static void linkConnectionDeath(String token, IBinder connBinder) {
        final String deathToken = token;
        IBinder.DeathRecipient recipient = () -> {
            unlinkConnectionDeath(connBinder);
            LibreLuokaHybridServer.sUserServices.connectionDied(deathToken, connBinder);
        };
        synchronized (sConnectionDeaths) {
            IBinder.DeathRecipient previous = sConnectionDeaths.put(connBinder, recipient);
            if (previous != null) {
                try {
                    connBinder.unlinkToDeath(previous, 0);
                } catch (RuntimeException ignored) {
                }
            }
        }
        try {
            connBinder.linkToDeath(recipient, 0);
        } catch (android.os.RemoteException e) {
            unlinkConnectionDeath(connBinder);
            LibreLuokaHybridServer.sUserServices.connectionDied(token, connBinder);
        }
    }

    private static void unlinkConnectionDeath(IBinder connBinder) {
        if (connBinder == null) return;
        IBinder.DeathRecipient recipient;
        synchronized (sConnectionDeaths) {
            recipient = sConnectionDeaths.remove(connBinder);
        }
        if (recipient != null) {
            try {
                connBinder.unlinkToDeath(recipient, 0);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static boolean sendUserServiceDestroy(IBinder serviceBinder) {
        Parcel data = Parcel.obtain();
        try {
            String descriptor = serviceBinder.getInterfaceDescriptor();
            if (descriptor == null || descriptor.isEmpty()) {
                LibreLuokaHybridServer.log(
                        "sendUserServiceDestroy failed: service has no interface descriptor");
                return false;
            }
            data.writeInterfaceToken(descriptor);
            return serviceBinder.transact(LibreLuokaHybridServer.CODE_USER_SERVICE_DESTROY,
                    data, null, IBinder.FLAG_ONEWAY);
        } catch (Exception e) {
            LibreLuokaHybridServer.log("sendUserServiceDestroy failed: " + e.getMessage());
            return false;
        } finally {
            data.recycle();
        }
    }

    private static void terminateUserServiceProcess(
            UserServiceController.Cleanup<IBinder, IBinder, ProcessGroup> cleanup) {
        if (cleanup.service != null && UserServiceRetirementPolicy.isNormalExit(cleanup.reason)
                && !LibreLuokaHybridServer.sUserServices.claimExit(cleanup)) return;
        try {
            if (ProcessCompat.isAlive(cleanup.process.process())) {
                LibreLuokaHybridServer.log("retireUserService: terminating group="
                        + cleanup.process.id() + " reason=" + cleanup.reason);
            }
            cleanup.process.terminate();
        } catch (RuntimeException error) {
            LibreLuokaHybridServer.log(
                    "retireUserService: process termination failed: " + error.getMessage());
        }
    }

    private static void terminateUserServiceProcessAfterDestroy(
            UserServiceController.Cleanup<IBinder, IBinder, ProcessGroup> cleanup, long delayMs) {
        try {
            LibreLuokaHybridServer.sUserServiceScheduler.schedule(
                    () -> terminateUserServiceProcess(cleanup), delayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException error) {
            LibreLuokaHybridServer.log(
                    "retireUserService: destroy grace rejected: " + error.getMessage());
            terminateUserServiceProcess(cleanup);
        }
    }

    private static void sendConnectionDied(IBinder conn) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(LibreLuokaHybridServer.CONN_DESCRIPTOR);
            conn.transact(LibreLuokaHybridServer.CONN_CODE_DIED, data, null, IBinder.FLAG_ONEWAY);
        } catch (Exception e) {
            // connection already dead
        } finally {
            data.recycle();
        }
    }

    static void retireUserService(
            UserServiceController.Cleanup<IBinder, IBinder, ProcessGroup> cleanup) {
        LibreLuokaHybridServer.log("retireUserService: token=" + cleanup.token
                + " reason=" + cleanup.reason
                + " state=" + cleanup.state
                + " key=" + cleanup.key.packageName + ":" + cleanup.key.serviceId);
        boolean destroyQueued = cleanup.service != null
                && sendUserServiceDestroy(cleanup.service);
        if (cleanup.process != null) {
            UserServiceRetirementPolicy.ProcessAction action =
                    UserServiceRetirementPolicy.processAction(cleanup.reason, destroyQueued);
            switch (action) {
                case TERMINATE_AFTER_CLEANUP:
                    terminateUserServiceProcessAfterDestroy(cleanup,
                            UserServiceRetirementPolicy.NORMAL_EXIT_GRACE_MS);
                    break;
                case TERMINATE_AFTER_GRACE:
                    terminateUserServiceProcessAfterDestroy(cleanup,
                            LibreLuokaHybridServer.USER_SERVICE_DESTROY_GRACE_MS);
                    break;
                case TERMINATE_NOW:
                    terminateUserServiceProcess(cleanup);
                    break;
            }
        }
        for (IBinder conn : cleanup.connections) {
            unlinkConnectionDeath(conn);
            sendConnectionDied(conn);
        }
    }
}
