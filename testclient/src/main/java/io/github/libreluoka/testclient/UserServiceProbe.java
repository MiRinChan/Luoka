package io.github.libreluoka.testclient;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import rikka.shizuku.Shizuku;

final class UserServiceProbe {
    private static final String TAG = "LibreLuokaUserServiceProbe";
    private static final java.util.concurrent.atomic.AtomicBoolean RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static final String DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    private static final String CONNECTION_DESCRIPTOR =
            "moe.shizuku.server.IShizukuServiceConnection";
    private static final int CODE_ADD_USER_SERVICE = 12;
    private static volatile IBinder sharedBinder;

    private UserServiceProbe() {}

    static void run(Context context) {
        if (!RUNNING.compareAndSet(false, true)) return;
        new Thread(() -> runBlocking(context), "user-service-probe").start();
    }

    private static void runBlocking(Context context) {
        try {
            Shizuku.UserServiceArgs args = args(context);
            RecordingConnection peekBefore = new RecordingConnection();
            require(callOnMain(() -> Shizuku.peekUserService(args, peekBefore)) == -1,
                    "peek before add unexpectedly found a service");
            Log.i(TAG, "USERSERVICE no_create=pass user="
                    + (Process.myUid() / 100000));

            RecordingConnection first = new RecordingConnection();
            callOnMain(() -> {
                Shizuku.bindUserService(args, first);
                return null;
            });
            IBinder firstBinder = first.awaitConnected();
            require(echo(firstBinder, 40) == 41, "first service echo failed");

            RecordingConnection duplicate = new RecordingConnection();
            callOnMain(() -> {
                Shizuku.bindUserService(args, duplicate);
                return null;
            });
            IBinder duplicateBinder = duplicate.awaitConnected();
            require(firstBinder.equals(duplicateBinder), "duplicate bind returned another binder");

            RecordingConnection peekAlive = new RecordingConnection();
            require(callOnMain(() -> Shizuku.peekUserService(args, peekAlive)) == 1,
                    "peek did not return live version 1");
            require(echo(peekAlive.awaitConnected(), 41) == 42, "peek binder echo failed");

            callOnMain(() -> {
                Shizuku.unbindUserService(args, first, false);
                return null;
            });
            require(echo(duplicateBinder, 42) == 43, "unbind(remove=false) killed service");

            RecordingConnection reconnect = new RecordingConnection();
            callOnMain(() -> {
                Shizuku.bindUserService(args, reconnect);
                return null;
            });
            require(echo(reconnect.awaitConnected(), 43) == 44, "reconnect echo failed");

            // The public API caches its connection wrapper by tag. Detach that
            // wrapper before changing the service version so the replacement
            // callback is observed by a fresh wrapper while the server record
            // remains alive and is replaced by the versioned add.
            callOnMain(() -> {
                Shizuku.unbindUserService(args, reconnect, false);
                return null;
            });

            Shizuku.UserServiceArgs replacementArgs = args(context).version(2);
            RecordingConnection replacement = new RecordingConnection();
            callOnMain(() -> {
                Shizuku.bindUserService(replacementArgs, replacement);
                return null;
            });
            IBinder replacementBinder = replacement.awaitConnected();
            require(!firstBinder.equals(replacementBinder),
                    "version change reused the old service binder");
            waitForDeath(firstBinder);
            require(echo(replacementBinder, 44) == 45,
                    "replacement service echo failed");
            Log.i(TAG, "USERSERVICE version_replace=pass user="
                    + (Process.myUid() / 100000));

            verifyNonOwnerComponentRejected();
            Log.i(TAG, "USERSERVICE owner_negative=pass user="
                    + (Process.myUid() / 100000));

            callOnMain(() -> {
                Shizuku.unbindUserService(replacementArgs, replacement, true);
                return null;
            });
            waitForDeath(replacement.binder);
            RecordingConnection peekAfter = new RecordingConnection();
            require(Shizuku.peekUserService(replacementArgs, peekAfter) == -1,
                    "peek after remove still found service");
            Log.i(TAG, "USERSERVICE lifecycle=pass user="
                    + (Process.myUid() / 100000));
        } catch (Throwable failure) {
            Log.e(TAG, "USERSERVICE FAIL user=" + (Process.myUid() / 100000), failure);
        }
    }

    private static Shizuku.UserServiceArgs args(Context context) {
        return argsWith(context, "demo", true);
    }

    private static Shizuku.UserServiceArgs argsWith(Context context, String tag,
            boolean daemon) {
        return argsWith(context, tag, daemon, false);
    }

    private static Shizuku.UserServiceArgs argsWith(Context context, String tag,
            boolean daemon, boolean debuggable) {
        return argsWith(context, DemoUserService.class, tag, daemon, debuggable);
    }

    private static Shizuku.UserServiceArgs argsWith(Context context, Class<?> serviceClass,
            String tag, boolean daemon, boolean debuggable) {
        return new Shizuku.UserServiceArgs(new ComponentName(
                context.getPackageName(), serviceClass.getName()))
                .processNameSuffix("demo-" + tag)
                .tag(tag)
                .version(1)
                .daemon(daemon)
                .debuggable(debuggable);
    }

    static void runSlowDestroy(Context context) {
        if (!RUNNING.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                int user = Process.myUid() / 100000;
                removeAndAwaitExit(context, SlowDestroyUserService.class, "slow-destroy");
                Log.i(TAG, "USERSERVICE slow_destroy=pass user=" + user);
                removeAndAwaitExit(context, SlowDestroyUserService.Stalled.class, "stalled-destroy");
                Log.i(TAG, "USERSERVICE stalled_destroy=pass user=" + user);
            } catch (Throwable failure) {
                Log.e(TAG, "USERSERVICE slow_destroy FAIL", failure);
            }
        }, "user-service-slow-destroy").start();
    }

    private static void removeAndAwaitExit(Context context, Class<?> fixture, String tag)
            throws Exception {
        Shizuku.UserServiceArgs args = argsWith(context, fixture, tag, true, false);
        RecordingConnection connection = new RecordingConnection();
        callOnMain(() -> {
            Shizuku.bindUserService(args, connection);
            return null;
        });
        IBinder binder = connection.awaitConnected();
        CountDownLatch exited = new CountDownLatch(1);
        binder.linkToDeath(exited::countDown, 0);
        callOnMain(() -> {
            Shizuku.unbindUserService(args, connection, true);
            return null;
        });
        require(exited.await(12, TimeUnit.SECONDS), tag + " service did not exit after removal");
    }

    static void runStdoutFlood(Context context) {
        if (!RUNNING.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                Shizuku.UserServiceArgs args = argsWith(context,
                        StdoutFloodUserService.class, "stdout-flood", true, false);
                RecordingConnection connection = new RecordingConnection();
                callOnMain(() -> {
                    Shizuku.bindUserService(args, connection);
                    return null;
                });
                IBinder binder = connection.awaitConnected();
                callOnMain(() -> {
                    Shizuku.unbindUserService(args, connection, true);
                    return null;
                });
                waitForDeath(binder);
                Log.i(TAG, "USERSERVICE stdout_flood_client=pass user="
                        + (Process.myUid() / 100000));
            } catch (Throwable failure) {
                Log.e(TAG, "USERSERVICE stdout_flood FAIL", failure);
            }
        }, "user-service-stdout-flood").start();
    }

    // --- Extended lifecycle, process-mode, and runtime-option probes ---

    static void runNonDaemon(Context context) {
        if (!RUNNING.compareAndSet(false, true)) return;
        new Thread(() -> runNonDaemonBlocking(context), "user-service-nondaemon").start();
    }

    private static void runNonDaemonBlocking(Context context) {
        try {
            Shizuku.UserServiceArgs a = argsWith(context, "nd", false);
            RecordingConnection c = new RecordingConnection();
            callOnMain(() -> { Shizuku.bindUserService(a, c); return null; });
            IBinder b = c.awaitConnected();
            require(echo(b, 10) == 11, "nondaemon echo failed");
            Log.i(TAG, "USERSERVICE nondaemon_bound=pass user="
                    + (Process.myUid() / 100000));
            // Kill the client process (not the separate user-service process) so
            // the non-daemon connection dies and the server must remove it.
            try { Thread.sleep(2000); } catch (InterruptedException ignored) {}
            Process.killProcess(Process.myPid());
        } catch (Throwable t) {
            Log.e(TAG, "USERSERVICE nondaemon FAIL user="
                    + (Process.myUid() / 100000), t);
        }
    }

    static void runDaemon(Context context) {
        if (!RUNNING.compareAndSet(false, true)) return;
        new Thread(() -> runDaemonBlocking(context), "user-service-daemon").start();
    }

    private static void runDaemonBlocking(Context context) {
        try {
            Shizuku.UserServiceArgs a = argsWith(context, "d", true);
            RecordingConnection c = new RecordingConnection();
            callOnMain(() -> { Shizuku.bindUserService(a, c); return null; });
            IBinder b = c.awaitConnected();
            require(echo(b, 20) == 21, "daemon echo failed");
            Log.i(TAG, "USERSERVICE daemon_bound=pass user="
                    + (Process.myUid() / 100000));
            // Kill only the client process; the daemon user-service process is a
            // separate app_process and must survive the client's death.
            try { Thread.sleep(2000); } catch (InterruptedException ignored) {}
            Process.killProcess(Process.myPid());
        } catch (Throwable t) {
            Log.e(TAG, "USERSERVICE daemon FAIL user="
                    + (Process.myUid() / 100000), t);
        }
    }

    static void runServerDeath(Context context) {
        if (!RUNNING.compareAndSet(false, true)) return;
        new Thread(() -> runServerDeathBlocking(context), "user-service-serverdeath").start();
    }

    private static void runServerDeathBlocking(Context context) {
        try {
            Shizuku.UserServiceArgs a = argsWith(context, "sd", true);
            RecordingConnection c = new RecordingConnection();
            callOnMain(() -> { Shizuku.bindUserService(a, c); return null; });
            IBinder b = c.awaitConnected();
            require(echo(b, 30) == 31, "serverdeath echo failed");
            Log.i(TAG, "USERSERVICE server_death_bound=pass user="
                    + (Process.myUid() / 100000));
            final CountDownLatch diedLatch = new CountDownLatch(1);
            try {
                Shizuku.getBinder().linkToDeath(() -> {
                    Log.i(TAG, "USERSERVICE server_death_observed=pass user="
                            + (Process.myUid() / 100000));
                    diedLatch.countDown();
                }, 0);
            } catch (android.os.RemoteException alreadyDead) {
                diedLatch.countDown();
            }
            require(diedLatch.await(60, TimeUnit.SECONDS), "server death not observed");
            boolean reconnected = false;
            for (int i = 0; i < 90 && !reconnected; i++) {
                if (Shizuku.pingBinder()) {
                    try {
                        RecordingConnection rc = new RecordingConnection();
                        callOnMain(() -> { Shizuku.bindUserService(a, rc); return null; });
                        IBinder rb = rc.awaitConnected();
                        if (echo(rb, 31) == 32) {
                            Log.i(TAG, "USERSERVICE reconnect=pass user="
                                    + (Process.myUid() / 100000));
                            reconnected = true;
                        }
                    } catch (Throwable ignore) {
                    }
                }
                if (!reconnected) Thread.sleep(1000);
            }
            require(reconnected, "did not reconnect after server restart");
            new CountDownLatch(1).await();
        } catch (Throwable t) {
            Log.e(TAG, "USERSERVICE server_death FAIL user="
                    + (Process.myUid() / 100000), t);
        }
    }

    static void runBit32(Context context) {
        if (!RUNNING.compareAndSet(false, true)) return;
        new Thread(() -> runBit32Blocking(context), "user-service-32").start();
    }

    static void runDebuggable(Context context) {
        if (!RUNNING.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                RecordingConnection normal = new RecordingConnection();
                RecordingConnection debug = new RecordingConnection();
                callOnMain(() -> {
                    Shizuku.bindUserService(argsWith(context, "nodebug", true, false), normal);
                    return null;
                });
                callOnMain(() -> {
                    Shizuku.bindUserService(argsWith(context, "debug", true, true), debug);
                    return null;
                });
                int normalPid = servicePid(normal.awaitConnected());
                int debugPid = servicePid(debug.awaitConnected());
                require(normalPid > 0 && debugPid > 0 && normalPid != debugPid,
                        "debug probes did not launch distinct services");
                Log.i(TAG, "USERSERVICE debug_pids=pass normal=" + normalPid
                        + " debug=" + debugPid);
                new CountDownLatch(1).await();
            } catch (Throwable failure) {
                Log.e(TAG, "USERSERVICE debuggable FAIL", failure);
            }
        }, "user-service-debuggable").start();
    }

    static void runPendingPeek(Context context) {
        if (!RUNNING.compareAndSet(false, true)) return;
        new Thread(() -> runPendingPeekBlocking(context), "user-service-pending-peek").start();
    }

    static void runSharedAcrossUsers(Context context, boolean removeAfterConnect) {
        if (!RUNNING.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                Shizuku.UserServiceArgs args = argsWith(context, "shared", true);
                RecordingConnection connection = new RecordingConnection();
                callOnMain(() -> {
                    Shizuku.bindUserService(args, connection);
                    return null;
                });
                IBinder binder = connection.awaitConnected();
                int userId = Process.myUid() / 100000;
                sharedBinder = binder;
                Log.i(TAG, "USERSERVICE shared_pid=" + servicePid(binder)
                        + " user=" + userId);
                if (removeAfterConnect) {
                    callOnMain(() -> {
                        Shizuku.unbindUserService(args, connection, true);
                        return null;
                    });
                    waitForDeath(binder);
                    Log.i(TAG, "USERSERVICE shared_removed=pass user=" + userId);
                } else {
                    new CountDownLatch(1).await();
                }
            } catch (Throwable failure) {
                Log.e(TAG, "USERSERVICE shared FAIL user="
                        + (Process.myUid() / 100000), failure);
            }
        }, "user-service-shared").start();
    }

    static void checkSharedAfterParticipantRevoke() {
        new Thread(() -> {
            int userId = Process.myUid() / 100000;
            try {
                IBinder binder = sharedBinder;
                require(binder != null, "shared binder was not retained");
                require(echo(binder, 70) == 71,
                        "shared binder stopped after another participant was revoked");
                Log.i(TAG, "USERSERVICE shared_survived_revoke=pass user=" + userId
                        + " pid=" + servicePid(binder));
            } catch (Throwable failure) {
                Log.e(TAG, "USERSERVICE shared_survived_revoke FAIL user=" + userId, failure);
            }
        }, "user-service-shared-revoke-check").start();
    }

    private static void runPendingPeekBlocking(Context context) {
        try {
            Shizuku.UserServiceArgs args = new Shizuku.UserServiceArgs(new ComponentName(
                    context.getPackageName(), SlowUserService.class.getName()))
                    .processNameSuffix("demo-pending-peek")
                    .tag("pending-peek")
                    .version(1)
                    .daemon(true);
            RecordingConnection creator = new RecordingConnection();
            callOnMain(() -> {
                Shizuku.bindUserService(args, creator);
                return null;
            });

            RawConnection pending = new RawConnection();
            int result = rawPendingPeek(context, pending);
            require(result == -1, "starting peek returned " + result + " instead of -1");
            IBinder creatorBinder = creator.awaitConnected();
            IBinder pendingBinder = pending.awaitConnected();
            require(creatorBinder.equals(pendingBinder),
                    "pending peek received another service binder");

            callOnMain(() -> {
                Shizuku.unbindUserService(args, creator, true);
                return null;
            });
            waitForDeath(creatorBinder);
            Log.i(TAG, "USERSERVICE pending_peek=pass result=" + result + " user="
                    + (Process.myUid() / 100000));
        } catch (Throwable failure) {
            Log.e(TAG, "USERSERVICE pending_peek FAIL user="
                    + (Process.myUid() / 100000), failure);
        }
    }

    private static int rawPendingPeek(Context context, RawConnection connection)
            throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(connection);
            data.writeInt(1);
            Bundle args = new Bundle();
            args.putParcelable("shizuku:user-service-arg-component", new ComponentName(
                    context.getPackageName(), SlowUserService.class.getName()));
            args.putString("shizuku:user-service-arg-tag", "pending-peek");
            args.putString("shizuku:user-service-arg-process-name", "demo-pending-peek");
            args.putInt("shizuku:user-service-arg-version-code", 1);
            args.putBoolean("shizuku:user-service-arg-daemon", true);
            args.putBoolean("shizuku:user-service-arg-debuggable", false);
            args.putBoolean("shizuku:user-service-arg-use-32-bit-app-process", false);
            args.putBoolean("shizuku:user-service-arg-no-create", true);
            args.writeToParcel(data, 0);
            require(Shizuku.getBinder().transact(CODE_ADD_USER_SERVICE, data, reply, 0),
                    "pending peek transact returned false");
            reply.readException();
            return reply.readInt();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static void runBit32Blocking(Context context) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(null);
            data.writeInt(1);
            Bundle bitArgs = userServiceBundle(context, "demo-32", true);
            bitArgs.writeToParcel(data, 0);
            Shizuku.getBinder().transact(CODE_ADD_USER_SERVICE, data, reply, 0);
            reply.readException();
            int result = reply.readInt();
            Log.i(TAG, "USERSERVICE bit32_result=" + result + " user="
                    + (Process.myUid() / 100000));
            if (result == -1) {
                Log.i(TAG, "USERSERVICE bit32_rejected=pass user="
                        + (Process.myUid() / 100000));
            } else {
                Log.i(TAG, "USERSERVICE bit32_accepted=pass user="
                        + (Process.myUid() / 100000));
            }
        } catch (SecurityException rejected) {
            Log.i(TAG, "USERSERVICE bit32_rejected=pass user="
                    + (Process.myUid() / 100000));
        } catch (Throwable t) {
            Log.e(TAG, "USERSERVICE bit32 FAIL user="
                    + (Process.myUid() / 100000), t);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private interface MainCallable<T> {
        T call() throws Exception;
    }

    private static <T> T callOnMain(MainCallable<T> callable) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return callable.call();
        CountDownLatch completed = new CountDownLatch(1);
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                result.set(callable.call());
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                completed.countDown();
            }
        });
        require(completed.await(15, TimeUnit.SECONDS), "main-thread operation timed out");
        Throwable thrown = failure.get();
        if (thrown instanceof Exception) throw (Exception) thrown;
        if (thrown instanceof Error) throw (Error) thrown;
        return result.get();
    }

    private static int echo(IBinder binder, int value) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInt(value);
            require(binder.transact(DemoUserService.CODE_ECHO, data, reply, 0),
                    "echo transact returned false");
            reply.readException();
            return reply.readInt();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static int servicePid(IBinder binder) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            require(binder.transact(DemoUserService.CODE_GET_PID, data, reply, 0),
                    "pid transact returned false");
            reply.readException();
            return reply.readInt();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static void verifyNonOwnerComponentRejected() throws Exception {
        Shizuku.UserServiceArgs args = new Shizuku.UserServiceArgs(
                new ComponentName("android", "android.app.Activity"))
                .processNameSuffix("owner-check")
                .tag("demo")
                .version(1);
        try {
            Shizuku.unbindUserService(args, null, true);
        } catch (SecurityException expected) {
            return;
        }
        throw new AssertionError("non-owner component remove was accepted");
    }

    private static Bundle userServiceBundle(Context context, String tag,
            boolean use32BitAppProcess) {
        Bundle args = new Bundle();
        args.putParcelable("shizuku:user-service-arg-component", new ComponentName(
                context.getPackageName(), DemoUserService.class.getName()));
        args.putString("shizuku:user-service-arg-tag", tag);
        args.putString("shizuku:user-service-arg-process-name", "demo-" + tag);
        args.putInt("shizuku:user-service-arg-version-code", 1);
        args.putBoolean("shizuku:user-service-arg-daemon", true);
        args.putBoolean("shizuku:user-service-arg-debuggable", false);
        args.putBoolean("shizuku:user-service-arg-use-32-bit-app-process", use32BitAppProcess);
        return args;
    }

    private static void waitForDeath(IBinder binder) throws Exception {
        for (int attempt = 0; attempt < 50 && binder.isBinderAlive(); attempt++) {
            Thread.sleep(100);
        }
        require(!binder.isBinderAlive(), "removed service binder stayed alive");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class RecordingConnection implements ServiceConnection {
        private final CountDownLatch connected = new CountDownLatch(1);
        private volatile IBinder binder;

        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            binder = service;
            connected.countDown();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {}

        IBinder awaitConnected() throws InterruptedException {
            require(connected.await(15, TimeUnit.SECONDS), "service connection timed out");
            return binder;
        }
    }

    private static final class RawConnection extends android.os.Binder {
        private final CountDownLatch connected = new CountDownLatch(1);
        private volatile IBinder binder;

        RawConnection() {
            attachInterface(null, CONNECTION_DESCRIPTOR);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == IBinder.FIRST_CALL_TRANSACTION) {
                data.enforceInterface(CONNECTION_DESCRIPTOR);
                binder = data.readStrongBinder();
                connected.countDown();
                return true;
            }
            if (code == IBinder.FIRST_CALL_TRANSACTION + 1) {
                data.enforceInterface(CONNECTION_DESCRIPTOR);
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }

        IBinder awaitConnected() throws InterruptedException {
            require(connected.await(15, TimeUnit.SECONDS),
                    "pending peek connection timed out");
            return binder;
        }
    }
}
