package io.github.libreluoka.testclient;

import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuRemoteProcess;

final class RemoteProcessProbe {
    private static final String TAG = "LibreLuokaClient";
    private static final String SERVICE_DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    private static final String PROCESS_DESCRIPTOR = "moe.shizuku.server.IRemoteProcess";
    private static final int CODE_TRANSACT_REMOTE = 1;
    private static final int CODE_NEW_PROCESS = 8;
    private static final int PROCESS_GET_OUTPUT_STREAM = 1;
    private static final int PROCESS_GET_INPUT_STREAM = 2;
    private static final int PROCESS_GET_ERROR_STREAM = 3;
    private static final int PROCESS_WAIT_FOR = 4;
    private static final int PROCESS_EXIT_VALUE = 5;
    private static final int PROCESS_DESTROY = 6;
    private static final int PROCESS_ALIVE = 7;
    private static volatile IBinder retainedProcess;
    private static volatile ParcelFileDescriptor retainedStdout;
    private static volatile ParcelFileDescriptor retainedStderr;
    private static final java.util.concurrent.atomic.AtomicBoolean immediateStarted =
            new java.util.concurrent.atomic.AtomicBoolean();

    private RemoteProcessProbe() {}

    static void runLifecycle(String runId) {
        new Thread(() -> {
            try {
                IBinder process = start(new String[]{"sh", "-c", "cat; printf 'EOF_OK\\n'"});
                expectRunningExitValue(process, runId);
                expectInternalTargetRejected(process, runId);

                ParcelFileDescriptor stdin = takePfd(process, PROCESS_GET_OUTPUT_STREAM);
                ParcelFileDescriptor stdout = takePfd(process, PROCESS_GET_INPUT_STREAM);
                if (stdin == null || stdout == null) {
                    throw new AssertionError("missing process stream");
                }
                try (FileOutputStream output = new FileOutputStream(stdin.getFileDescriptor())) {
                    output.write("stdin-data\\n".getBytes(StandardCharsets.UTF_8));
                    output.flush();
                } finally {
                    stdin.close();
                }

                String text;
                try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(stdout)) {
                    text = readAll(input);
                }
                int exit = readInt(process, PROCESS_WAIT_FOR);
                if (exit != 0 || !text.contains("stdin-data") || !text.contains("EOF_OK")) {
                    throw new AssertionError("exit=" + exit + " output=" + text);
                }
                transactVoid(process, PROCESS_DESTROY);
                pass("REMOTE_PROCESS_STDIN_EOF", runId);

                final int outputBytes = 10 * 1024 * 1024;
                IBinder streamed = start(new String[]{"sh", "-c",
                        "head -c " + outputBytes + " /dev/zero | tr '\\000' O & "
                                + "out=$!; head -c " + outputBytes
                                + " /dev/zero | tr '\\000' E >&2; wait $out"});
                ParcelFileDescriptor streamedStdout = takeRequiredPfd(
                        streamed, PROCESS_GET_INPUT_STREAM, "streamed stdout");
                ParcelFileDescriptor streamedStderr = takeRequiredPfd(
                        streamed, PROCESS_GET_ERROR_STREAM, "streamed stderr");
                ExecutorService readers = Executors.newFixedThreadPool(2);
                byte[] stdoutBytes;
                byte[] stderrBytes;
                try {
                    Future<byte[]> stdoutBytesFuture = readers.submit(
                            () -> readAll(streamedStdout));
                    Future<byte[]> stderrBytesFuture = readers.submit(
                            () -> readAll(streamedStderr));
                    if (readInt(streamed, PROCESS_WAIT_FOR) != 0) {
                        throw new AssertionError("full-output process failed");
                    }
                    stdoutBytes = stdoutBytesFuture.get(45, TimeUnit.SECONDS);
                    stderrBytes = stderrBytesFuture.get(45, TimeUnit.SECONDS);
                } finally {
                    readers.shutdownNow();
                }
                if (stdoutBytes.length != outputBytes || stderrBytes.length != outputBytes) {
                    throw new AssertionError("stream lengths=" + stdoutBytes.length + ","
                            + stderrBytes.length);
                }
                transactVoid(streamed, PROCESS_DESTROY);
                pass("REMOTE_PROCESS_BACKPRESSURE", runId);
                pass("REMOTE_PROCESS_FULL_OUTPUT", runId);

                IBinder held = start(new String[]{"sh", "-c", "sleep 300"});
                ParcelFileDescriptor heldStdin = takeRequiredPfd(
                        held, PROCESS_GET_OUTPUT_STREAM, "held stdin");
                transactVoid(held, PROCESS_DESTROY);
                if (readInt(held, PROCESS_ALIVE) != 0) {
                    throw new AssertionError("destroyed process remained alive");
                }
                heldStdin.close();
                pass("REMOTE_PROCESS_HELD_STDIN", runId);
            } catch (Throwable error) {
                Log.e(TAG, "REMOTE_PROCESS_LIFECYCLE FAIL run=" + safeRun(runId), error);
            }
        }, "remote-process-lifecycle-probe").start();
    }

    private static ShizukuRemoteProcess openProcess(String script) throws Exception {
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeStrongBinder(start(new String[]{"sh", "-c", script}));
            parcel.setDataPosition(0);
            return ShizukuRemoteProcess.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    static void runConcurrentWaits(String runId) {
        new Thread(() -> {
            final int count = 32;
            ExecutorService pool = Executors.newFixedThreadPool(count + 1);
            List<ShizukuRemoteProcess> children = new ArrayList<>();
            List<java.io.OutputStream> inputs = new ArrayList<>();
            List<Future<Integer>> waits = new ArrayList<>();
            CountDownLatch ready = new CountDownLatch(count);
            CountDownLatch start = new CountDownLatch(1);
            try {
                for (int i = 0; i < count / 2; ++i) {
                    ShizukuRemoteProcess child = openProcess("read line; exit " + (20 + i));
                    children.add(child);
                    inputs.add(child.getOutputStream());
                    // Two callers on each endpoint, using the actual API 13 client.
                    for (int j = 0; j < 2; ++j) {
                        boolean timed = j == 1;
                        waits.add(pool.submit(() -> {
                            ready.countDown();
                            start.await();
                            if (!timed) return child.waitFor();
                            if (!child.waitForTimeout(20, TimeUnit.SECONDS)) {
                                throw new AssertionError("premature timeout");
                            }
                            return child.exitValue();
                        }));
                    }
                }
                if (!ready.await(5, TimeUnit.SECONDS)) throw new AssertionError("workers not ready");
                start.countDown();
                Thread.sleep(500);
                for (Future<Integer> wait : waits) {
                    if (wait.isDone()) throw new AssertionError("early result " + wait.get());
                }
                long before = android.os.SystemClock.elapsedRealtime();
                Future<?> controls = pool.submit(() -> {
                    ShizukuRemoteProcess blocked = children.get(0);
                    if (!blocked.alive() || blocked.waitForTimeout(0, TimeUnit.SECONDS)) {
                        throw new AssertionError("live poll failed");
                    }
                    long begin = android.os.SystemClock.elapsedRealtime();
                    if (blocked.waitForTimeout(150, TimeUnit.MILLISECONDS)
                            || android.os.SystemClock.elapsedRealtime() - begin < 140) {
                        throw new AssertionError("timed wait did not expire correctly");
                    }
                    ShizukuRemoteProcess other = openProcess("exit 73");
                    try {
                        if (other.waitFor() != 73 || !other.waitForTimeout(0, TimeUnit.SECONDS)
                                || other.waitFor() != 73) throw new AssertionError("exit not stable");
                    } finally {
                        other.destroy();
                    }
                    return null;
                });
                controls.get(5, TimeUnit.SECONDS);
                long elapsed = android.os.SystemClock.elapsedRealtime() - before;
                for (java.io.OutputStream input : inputs) input.close();
                for (int i = 0; i < count; ++i) {
                    int actual = waits.get(i).get(5, TimeUnit.SECONDS);
                    if (actual != 20 + i / 2) throw new AssertionError("wrong exit " + actual);
                }
                Log.i(TAG, "REMOTE_PROCESS_CONCURRENT PASS count=" + count
                        + " controlMs=" + elapsed + " run=" + safeRun(runId));
            } catch (Throwable error) {
                Log.e(TAG, "REMOTE_PROCESS_CONCURRENT FAIL run=" + safeRun(runId), error);
            } finally {
                start.countDown();
                for (java.io.OutputStream input : inputs) {
                    try { input.close(); } catch (Exception ignored) {}
                }
                pool.shutdownNow();
                for (ShizukuRemoteProcess child : children) child.destroy();
            }
        }, "concurrent-wait-probe").start();
    }

    static void runStress(String runId) {
        new Thread(() -> {
            try {
                final int iterations = 1000;
                IBinder held = start(new String[]{"cat"});
                long started = android.os.SystemClock.elapsedRealtime();
                try {
                    try (FileOutputStream stdin = new ParcelFileDescriptor.AutoCloseOutputStream(
                            takeRequiredPfd(held, PROCESS_GET_OUTPUT_STREAM, "long-lived stdin"))) {
                        for (int index = 0; index < iterations; index++) {
                            IBinder process = start(new String[]{"sh", "-c", ":"});
                            if (readInt(process, PROCESS_WAIT_FOR) != 0) {
                                throw new AssertionError("short process failed at " + index);
                            }
                            transactVoid(process, PROCESS_DESTROY);
                        }
                        stdin.write('x');
                        if (readInt(held, PROCESS_ALIVE) == 0) {
                            throw new AssertionError("long-lived child exited during stress");
                        }
                    }
                    if (readInt(held, PROCESS_WAIT_FOR) != 0) {
                        throw new AssertionError("long-lived child failed after stdin EOF");
                    }
                } finally {
                    transactVoid(held, PROCESS_DESTROY);
                }
                Log.i(TAG, "REMOTE_PROCESS_LONG_LIVED PASS elapsedMs="
                        + (android.os.SystemClock.elapsedRealtime() - started));
                Log.i(TAG, "REMOTE_PROCESS_STRESS PASS count=" + iterations
                        + " run=" + safeRun(runId));
            } catch (Throwable error) {
                Log.e(TAG, "REMOTE_PROCESS_STRESS FAIL run=" + safeRun(runId), error);
            }
        }, "remote-process-stress-probe").start();
    }

    static void runOwner(String descendantPath, String runId) {
        new Thread(() -> {
            try {
                retainedProcess = start(descendantCommand(descendantPath));
                pass("REMOTE_PROCESS_OWNER_READY", runId);
            } catch (Throwable error) {
                Log.e(TAG, "REMOTE_PROCESS_OWNER FAIL", error);
            }
        }, "remote-process-owner-probe").start();
    }

    static void runDestroy(String descendantPath, String runId) {
        new Thread(() -> {
            try {
                IBinder process = start(descendantCommand(descendantPath));
                Thread.sleep(1000);
                transactVoid(process, PROCESS_DESTROY);
                pass("REMOTE_PROCESS_DESTROY", runId);
            } catch (Throwable error) {
                Log.e(TAG, "REMOTE_PROCESS_DESTROY FAIL", error);
            }
        }, "remote-process-destroy-probe").start();
    }

    static void runNaturalExit(String descendantPath, String runId) {
        new Thread(() -> {
            try {
                IBinder process = start(new String[]{"sh", "-c",
                        "sleep 300 & child=$!; printf '%s\\n' \"$child\" > '"
                                + descendantPath + "'; printf retained-stdout; "
                                + "printf retained-stderr >&2; sleep 1"});
                retainedStdout = takeRequiredPfd(
                        process, PROCESS_GET_INPUT_STREAM, "retained stdout");
                retainedStderr = takeRequiredPfd(
                        process, PROCESS_GET_ERROR_STREAM, "retained stderr");
                int exit = readInt(process, PROCESS_WAIT_FOR);
                if (exit != 0) throw new AssertionError("natural exit=" + exit);
                retainedProcess = process;
                pass("REMOTE_PROCESS_NATURAL_ROOT_EXIT", runId);
            } catch (Throwable error) {
                Log.e(TAG, "REMOTE_PROCESS_NATURAL_EXIT FAIL", error);
            }
        }, "remote-process-natural-exit-probe").start();
    }

    static void runFastFork(String descendantPath, String runId) {
        new Thread(() -> {
            try {
                IBinder process = start(new String[]{"sh", "-c",
                        "pids=''; i=0; while [ $i -lt 32 ]; do sleep 300 & "
                                + "pids=\"$pids $!\"; i=$((i+1)); done; "
                                + "printf '%s\\n' \"$pids\" > '" + descendantPath + "'"});
                if (readInt(process, PROCESS_WAIT_FOR) != 0) {
                    throw new AssertionError("fast fork command failed");
                }
                transactVoid(process, PROCESS_DESTROY);
                pass("REMOTE_PROCESS_FAST_FORK", runId);
            } catch (Throwable error) {
                Log.e(TAG, "REMOTE_PROCESS_FAST_FORK FAIL run=" + safeRun(runId), error);
            }
        }, "remote-process-fast-fork-probe").start();
    }

    static void runImmediateCallback(String runId) {
        if (!immediateStarted.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                IBinder process = start(new String[]{"sh", "-c", "printf callback-ready"});
                if (readInt(process, PROCESS_WAIT_FOR) != 0) {
                    throw new AssertionError("immediate callback process failed");
                }
                byte[] output = readAll(takeRequiredPfd(
                        process, PROCESS_GET_INPUT_STREAM, "immediate stdout"));
                if (!new String(output, StandardCharsets.UTF_8).contains("callback-ready")) {
                    throw new AssertionError("immediate callback output missing");
                }
                transactVoid(process, PROCESS_DESTROY);
                pass("REMOTE_PROCESS_IMMEDIATE_CALLBACK", runId);
            } catch (Throwable error) {
                Log.e(TAG, "REMOTE_PROCESS_IMMEDIATE_CALLBACK FAIL run="
                        + safeRun(runId), error);
            }
        }, "remote-process-immediate-callback-probe").start();
    }

    private static String[] descendantCommand(String path) {
        return new String[]{"sh", "-c",
                "sleep 300 & child=$!; printf '%s\\n' \"$child\" > '" + path
                        + "'; wait \"$child\""};
    }

    private static IBinder start(String[] command) throws Exception {
        IBinder server = Shizuku.getBinder();
        if (server == null) throw new IllegalStateException("server binder unavailable");
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            data.writeStringArray(command);
            data.writeStringArray(null);
            data.writeString("/");
            if (!server.transact(CODE_NEW_PROCESS, data, reply, 0)) {
                throw new IllegalStateException("newProcess not handled");
            }
            reply.readException();
            IBinder process = reply.readStrongBinder();
            if (process == null) throw new IllegalStateException("newProcess returned null");
            return process;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static ParcelFileDescriptor takePfd(IBinder process, int code) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(PROCESS_DESCRIPTOR);
            if (!process.transact(code, data, reply, 0)) {
                throw new IllegalStateException("stream transaction not handled");
            }
            reply.readException();
            return reply.readInt() == 0
                    ? null : ParcelFileDescriptor.CREATOR.createFromParcel(reply);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static ParcelFileDescriptor takeRequiredPfd(IBinder process, int code, String name)
            throws Exception {
        ParcelFileDescriptor descriptor = takePfd(process, code);
        if (descriptor == null) throw new AssertionError("missing " + name);
        return descriptor;
    }

    private static int readInt(IBinder process, int code) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(PROCESS_DESCRIPTOR);
            if (!process.transact(code, data, reply, 0)) {
                throw new IllegalStateException("process transaction not handled");
            }
            reply.readException();
            return reply.readInt();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static void transactVoid(IBinder process, int code) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(PROCESS_DESCRIPTOR);
            if (!process.transact(code, data, reply, 0)) {
                throw new IllegalStateException("process transaction not handled");
            }
            reply.readException();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static void expectRunningExitValue(IBinder process, String runId) throws Exception {
        try {
            readInt(process, PROCESS_EXIT_VALUE);
            throw new AssertionError("running exitValue returned a sentinel");
        } catch (IllegalArgumentException expected) {
            pass("REMOTE_PROCESS_EXIT_VALUE", runId);
        }
    }

    private static void expectInternalTargetRejected(IBinder process, String runId)
            throws Exception {
        IBinder server = Shizuku.getBinder();
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            data.writeStrongBinder(process);
            data.writeInt(PROCESS_ALIVE);
            data.writeInt(0);
            data.writeInterfaceToken(PROCESS_DESCRIPTOR);
            boolean handled = server.transact(CODE_TRANSACT_REMOTE, data, reply, 0);
            if (!handled) {
                pass("REMOTE_PROCESS_INTERNAL_TARGET", runId);
                return;
            }
            reply.readException();
            throw new AssertionError("remote process accepted as transactRemote target");
        } catch (SecurityException expected) {
            pass("REMOTE_PROCESS_INTERNAL_TARGET", runId);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static byte[] readAll(ParcelFileDescriptor descriptor) throws Exception {
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            return readAllBytes(input);
        }
    }

    private static byte[] readAllBytes(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        return output.toByteArray();
    }

    private static String readAll(InputStream input) throws Exception {
        return new String(readAllBytes(input), StandardCharsets.UTF_8);
    }

    private static void pass(String marker, String runId) {
        Log.i(TAG, marker + " PASS run=" + safeRun(runId));
    }

    private static String safeRun(String runId) {
        return runId == null ? "missing" : runId;
    }
}
