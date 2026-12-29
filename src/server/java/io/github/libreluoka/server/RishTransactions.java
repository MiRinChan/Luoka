package io.github.libreluoka.server;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Handles {@code rish} terminal session creation, I/O streaming, resize, and exit-code
 * transactions for shell/root callers and authorized attached Shizuku clients.
 */
final class RishTransactions {
    private static final class RishCaller {
        final ClientRegistry.ClientRecord<IBinder> record;
        final OwnedChildController.OwnerToken owner;

        RishCaller(ClientRegistry.ClientRecord<IBinder> record,
                OwnedChildController.OwnerToken owner) {
            this.record = record;
            this.owner = owner;
        }
    }

    private RishTransactions() {}

    static boolean handleRishCreate(Parcel data, Parcel reply, int flags)
            throws android.os.RemoteException {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        if (reply == null || (flags & IBinder.FLAG_ONEWAY) != 0) {
            throw new IllegalArgumentException("rish create requires a synchronous reply");
        }
        int callingUid = Binder.getCallingUid();
        int callingPid = Binder.getCallingPid();
        RishCaller caller = requireRishCaller(callingUid, callingPid);
        int tty = data.readByte() & 0xff;
        int transport = data.readInt();
        if (transport != LibreLuokaHybridServer.RISH_STREAM_TRANSPORT_MAGIC) {
            throw new IllegalArgumentException("unsupported rish stream transport");
        }
        IBinder streamCallback = data.readStrongBinder();
        OutputStream stdout = null;
        OutputStream stderr = null;
        RishSession session = null;
        boolean registered = false;
        try {
            stdout = new RishCallbackOutputStream(
                    streamCallback, LibreLuokaHybridServer.RISH_STREAM_STDOUT);
            if ((tty & 4) == 0) {
                stderr = new RishCallbackOutputStream(
                        streamCallback, LibreLuokaHybridServer.RISH_STREAM_STDERR);
            }
            String[] arguments = data.createStringArray();
            String[] environment = data.createStringArray();
            String directory = data.readString();
            if (data.dataAvail() != 0) throw new IllegalArgumentException("trailing rish data");
            String[] command = RishCommand.command(arguments);
            String[] launchEnvironment = RishCommand.environment(
                    environment, LibreLuokaHybridServer.sServerMode == GrantRecord.MODE_ROOT);
            String launchDirectory = RishCommand.accessibleDirectory(directory);
            if (directory != null && !directory.isEmpty() && launchDirectory == null) {
                LibreLuokaHybridServer.log("rish cwd inaccessible; using server default caller="
                        + LibreLuokaHybridServer.clientKey(callingUid, callingPid));
            }

            LibreLuokaHybridServer.removeRishSession(callingUid, callingPid);
            session = RishSession.start(command, launchEnvironment, launchDirectory, tty,
                    stdout, stderr, child -> {
                        boolean removed = LibreLuokaHybridServer.sRemoteProcesses.processExited(child);
                        // Keep finished session in sRishSessions until handleRishExitCode reads
                        // its exit status (or disconnect/revoke/next create removes it).
                        LibreLuokaHybridServer.log("rish cleanup reason="
                                + (child.terminationRequested() ? "terminated" : "natural")
                                + " caller="
                                + LibreLuokaHybridServer.clientKey(callingUid, callingPid)
                                + " tracked=" + LibreLuokaHybridServer.sRemoteProcesses.size()
                                + " removed=" + removed);
                    });
            stdout = stderr = null;
            String key = LibreLuokaHybridServer.clientKey(callingUid, callingPid);
            RishSession previous = null;
            if (caller.record != null) {
                // Re-verify caller ownership under the record lock so a concurrent revoke
                // or disconnect cannot orphan a freshly spawned PTY child.
                synchronized (caller.record) {
                    RishCaller current = requireRishCaller(callingUid, callingPid);
                    if (current.record != caller.record || current.owner != caller.owner) {
                        throw new SecurityException("rish caller attachment changed");
                    }
                    registered = LibreLuokaHybridServer.sRemoteProcesses.register(
                            caller.owner, session);
                    if (registered) {
                        previous = LibreLuokaHybridServer.sRishSessions.put(key, session);
                    }
                }
            } else {
                registered = LibreLuokaHybridServer.sRemoteProcesses.register(
                        caller.owner, session);
                if (registered) {
                    previous = LibreLuokaHybridServer.sRishSessions.put(key, session);
                }
            }
            if (!registered) {
                throw new IllegalStateException("rish session resource limit reached");
            }
            if (previous != null && previous != session) {
                LibreLuokaHybridServer.destroyRishSessionQuietly(previous);
            }
            session.startWatching();
            reply.writeNoException();
            LibreLuokaHybridServer.log("rish create caller=" + key
                    + " tty=" + tty + " cmd0=" + (command.length > 0 ? command[0] : "")
                    + " argc=" + command.length);
        } catch (Exception error) {
            if (session != null) {
                if (registered) {
                    LibreLuokaHybridServer.sRishSessions.remove(
                            LibreLuokaHybridServer.clientKey(callingUid, callingPid), session);
                    LibreLuokaHybridServer.destroyRishSessionQuietly(session);
                } else {
                    session.cleanup(true);
                }
            }
            closeQuietly(stdout);
            closeQuietly(stderr);
            LibreLuokaHybridServer.resetReplyForException(reply, error);
        }
        return true;
    }

    static boolean handleRishWriteStdin(Parcel data, Parcel reply, int flags) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        if (reply == null || (flags & IBinder.FLAG_ONEWAY) != 0) {
            throw new IllegalArgumentException("rish input requires a synchronous reply");
        }
        int uid = Binder.getCallingUid();
        int pid = Binder.getCallingPid();
        requireRishCaller(uid, pid);
        byte[] value = data.createByteArray();
        if (value == null || value.length == 0
                || value.length > LibreLuokaHybridServer.RISH_STREAM_MAX_CHUNK) {
            throw new IllegalArgumentException("invalid rish input chunk");
        }
        if (data.dataAvail() != 0) throw new IllegalArgumentException("trailing rish input data");
        RishSession session = LibreLuokaHybridServer.sRishSessions.get(
                LibreLuokaHybridServer.clientKey(uid, pid));
        if (session == null) throw new IllegalStateException("rish session is not active");
        try {
            session.writeInput(value);
            reply.writeNoException();
        } catch (IOException error) {
            LibreLuokaHybridServer.resetReplyForException(reply, error);
        }
        return true;
    }

    static boolean handleRishCloseStdin(Parcel data, Parcel reply, int flags) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        if (reply == null || (flags & IBinder.FLAG_ONEWAY) != 0) {
            throw new IllegalArgumentException("rish input close requires a synchronous reply");
        }
        int uid = Binder.getCallingUid();
        int pid = Binder.getCallingPid();
        requireRishCaller(uid, pid);
        if (data.dataAvail() != 0) throw new IllegalArgumentException("trailing rish input data");
        RishSession session = LibreLuokaHybridServer.sRishSessions.get(
                LibreLuokaHybridServer.clientKey(uid, pid));
        if (session == null) throw new IllegalStateException("rish session is not active");
        try {
            session.closeInput();
            reply.writeNoException();
        } catch (IOException error) {
            LibreLuokaHybridServer.resetReplyForException(reply, error);
        }
        return true;
    }

    static boolean handleRishResize(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        int uid = Binder.getCallingUid();
        int pid = Binder.getCallingPid();
        requireRishCaller(uid, pid);
        long size = data.readLong();
        if (data.dataAvail() != 0) throw new IllegalArgumentException("trailing rish resize data");
        RishSession session = LibreLuokaHybridServer.sRishSessions.get(
                LibreLuokaHybridServer.clientKey(uid, pid));
        try {
            if (session != null) session.resize(size);
            if (reply != null) reply.writeNoException();
        } catch (IOException error) {
            LibreLuokaHybridServer.resetReplyForException(reply, error);
        }
        return true;
    }

    static boolean handleRishExitCode(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        int uid = Binder.getCallingUid();
        int pid = Binder.getCallingPid();
        requireRishCaller(uid, pid);
        if (data.dataAvail() != 0) throw new IllegalArgumentException("trailing rish exit data");
        String key = LibreLuokaHybridServer.clientKey(uid, pid);
        RishSession session = LibreLuokaHybridServer.sRishSessions.get(key);
        int result = session == null ? -1 : session.exitCode();
        if (session != null && result != RishSession.EXIT_PENDING
                && LibreLuokaHybridServer.sRishSessions.remove(key, session)) {
            if (!LibreLuokaHybridServer.sRemoteProcesses.destroyChild(session)) {
                session.cleanup(false);
            }
        }
        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(result);
        }
        return true;
    }

    private static RishCaller requireRishCaller(int uid, int pid) {
        if (LibreLuokaHybridServer.isShellOrRootUid(uid)) {
            return new RishCaller(null, LibreLuokaHybridServer.sLocalRishOwner);
        }
        ClientRegistry.ClientRecord<IBinder> record =
                LibreLuokaHybridServer.requireAllowedClient(uid, pid);
        return new RishCaller(record, record.processOwner);
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (IOException ignored) {
        }
    }
}
