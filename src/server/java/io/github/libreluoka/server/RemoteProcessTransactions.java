package io.github.libreluoka.server;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;

/**
 * Handles remote Binder forwarding ({@code transactRemote}) and remote process spawning
 * ({@code newProcess}) transactions for authorized client processes.
 */
final class RemoteProcessTransactions {
    private RemoteProcessTransactions() {}

    static boolean handleTransactRemote(Binder self, Parcel data, Parcel reply, int outerFlags)
            throws android.os.RemoteException {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);

        int callerUid = Binder.getCallingUid();
        int callerPid = Binder.getCallingPid();
        if (callerPid == 0) {
            LibreLuokaHybridServer.log("transactRemote: rejected missing caller PID uid="
                    + callerUid + " oneway=" + ((outerFlags & IBinder.FLAG_ONEWAY) != 0));
            throw new SecurityException("transactRemote requires an attached caller PID");
        }
        ClientRegistry.ClientRecord<IBinder> record =
                LibreLuokaHybridServer.requireAllowedClient(callerUid, callerPid);

        IBinder target = data.readStrongBinder();
        if (target == null) {
            LibreLuokaHybridServer.log("transactRemote: null target binder");
            return false;
        }

        // Reject server-owned binders so clients cannot re-enter with cleared calling identity.
        if (target == self || target == LibreLuokaHybridServer.sWrapperBinder
                || target instanceof RemoteProcessBinder
                || LibreLuokaHybridServer.sRemoteProcesses.isInternalTarget(target)) {
            LibreLuokaHybridServer.log("transactRemote: REJECTED — target is a server-internal binder");
            throw new SecurityException("transactRemote target is server-internal");
        }

        int headerBytes = Integer.BYTES * (record.apiVersion >= 13 ? 2 : 1);
        if (data.dataAvail() < headerBytes) {
            throw new IllegalArgumentException("remote transaction header is incomplete");
        }
        int targetCode = data.readInt();
        int targetFlags = record.apiVersion >= 13 ? data.readInt() : outerFlags;
        Parcel payload = Parcel.obtain();
        try {
            int remaining = data.dataAvail();
            if (remaining > 0) {
                if (LibreLuokaHybridServer.sTestRejectRemoteCopyFds) {
                    try {
                        Parcel.class.getMethod("pushAllowFds", boolean.class).invoke(payload, false);
                    } catch (ReflectiveOperationException error) {
                        throw new IllegalStateException("test Parcel FD policy unavailable", error);
                    }
                }
                try {
                    payload.appendFrom(data, data.dataPosition(), remaining);
                } catch (RuntimeException error) {
                    LibreLuokaHybridServer.log("transactRemote: payload copy failed: "
                            + error.getClass().getSimpleName());
                    throw error;
                }
                data.setDataPosition(data.dataPosition() + remaining);
            }
            // Clear calling identity to forward as Shell
            long token = Binder.clearCallingIdentity();
            try {
                return target.transact(targetCode, payload, reply, targetFlags);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        } finally {
            payload.recycle();
        }
    }

    // newProcess (code 8). The core third-party shell-app entry point.
    // Wire: token + StringArray(cmd) + StringArray(env) + String(dir)
    // -> readException + readStrongBinder(IRemoteProcess).
    // Launches the supplied argv as the server (shell) identity. Requires a live allow
    // grant, matching the remote-transact gate.
    static boolean handleNewProcess(Parcel data, Parcel reply)
            throws android.os.RemoteException {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        int callingUid = Binder.getCallingUid();
        int callingPid = Binder.getCallingPid();
        ClientRegistry.ClientRecord<IBinder> record =
                LibreLuokaHybridServer.requireAllowedClient(callingUid, callingPid);

        String[] cmd = data.createStringArray();
        String[] env = data.createStringArray();
        String dir = data.readString();

        if (cmd == null || cmd.length == 0) {
            LibreLuokaHybridServer.log("newProcess: empty cmd");
            if (reply != null) {
                try {
                    reply.writeNoException();
                    reply.writeStrongBinder(null);
                } catch (RuntimeException error) {
                    LibreLuokaHybridServer.resetReplyForException(reply, error);
                }
            }
            return true;
        }

        LibreLuokaHybridServer.log("newProcess: cmd0=" + (cmd.length > 0 ? cmd[0] : "")
                + " argc=" + cmd.length + " dir=" + dir + " uid=" + callingUid);

        RemoteProcessBinder proc = null;
        boolean registered = false;
        try {
            proc = new RemoteProcessBinder(
                    LibreLuokaHybridServer.sRemoteProcesses,
                    LibreLuokaHybridServer::log, cmd, env, dir);
            synchronized (record) {
                if (LibreLuokaHybridServer.requireAllowedClient(callingUid, callingPid) != record) {
                    throw new SecurityException("caller attachment changed during launch");
                }
                if (!LibreLuokaHybridServer.sRemoteProcesses.register(record.processOwner, proc)) {
                    throw new SecurityException("remote process resource limit reached");
                }
                registered = true;
            }
            proc.startWatching();
            if (reply == null) throw new IllegalStateException("newProcess requires a reply");
            reply.writeNoException();
            reply.writeStrongBinder(proc);
            LibreLuokaHybridServer.log("newProcess: OK pid=" + proc.getChildPid());
        } catch (Exception e) {
            if (proc != null) {
                if (registered) {
                    LibreLuokaHybridServer.sRemoteProcesses.destroyChild(proc);
                } else {
                    proc.cleanup(true);
                }
            }
            LibreLuokaHybridServer.log("newProcess: launch failed: " + e.getMessage());
            LibreLuokaHybridServer.resetReplyForException(reply, new IllegalStateException(
                    "newProcess failed: " + e.getMessage(), e));
        }
        return true;
    }
}
