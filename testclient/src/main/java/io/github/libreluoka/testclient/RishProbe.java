package io.github.libreluoka.testclient;

import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;

final class RishProbe {
    private static final String TAG = "LibreLuokaClient";
    private static final String DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    private static final int CREATE = 113;
    private static final int RESIZE = 114;
    private static final int EXIT_CODE = 115;
    private static volatile RishTestSession retained;

    static void run(String runId) {
        new Thread(() -> {
            try {
                runPipes(runId);
                runPty(runId);
                runInterrupt(runId);
            } catch (Throwable error) {
                Log.e(TAG, "RISH FAIL run=" + safe(runId), error);
            }
        }, "rish-probe").start();
    }

    static void runHold(String pidPath, String runId) {
        new Thread(() -> {
            try {
                retained = create(7, new String[]{"-c",
                        "printf '%s\\n' \"$$\" > " + shellQuote(pidPath)
                                + "; printf 'HOLD_READY\\n'; while :; do sleep 1; done"},
                        new String[]{"PATH=/system/bin", "RISH_PRESERVE_ENV=1"});
                RishTestSession session = retained;
                new Thread(() -> {
                    try {
                        readAll(session.stdout);
                        pass("RISH_HOLD_CLOSED", runId);
                    } catch (Throwable error) {
                        Log.e(TAG, "RISH_HOLD_READER FAIL run=" + safe(runId), error);
                    }
                }, "rish-hold-reader").start();
                pass("RISH_HOLD_READY", runId);
            } catch (Throwable error) {
                Log.e(TAG, "RISH_HOLD FAIL run=" + safe(runId), error);
            }
        }, "rish-hold-probe").start();
    }

    static void runDenied(String runId) {
        new Thread(() -> {
            try {
                RishTestSession unexpected = create(0, new String[]{"-c", ":"}, null);
                unexpected.close();
                throw new AssertionError("denied rish create succeeded");
            } catch (SecurityException expected) {
                pass("RISH_DENIED", runId);
            } catch (Throwable error) {
                Log.e(TAG, "RISH_DENIED FAIL run=" + safe(runId), error);
            }
        }, "rish-denied-probe").start();
    }

    private static void runPipes(String runId) throws Exception {
        RishTestSession session = create(0,
                new String[]{"-c", "read line; printf 'OUT:%s:%s\\n' \"$line\" \"$RISH_PROBE\"; "
                        + "printf 'ERR_OK\\n' >&2; exit 23"},
                new String[]{"PATH=/system/bin", "RISH_PRESERVE_ENV=1", "RISH_PROBE=ENV_OK"});
        ExecutorService readers = Executors.newFixedThreadPool(2);
        try {
            Future<String> stdout = readers.submit(() -> readAll(session.stdout));
            Future<String> stderr = readers.submit(() -> readAll(session.stderr));
            session.stdin.write("EOF_INPUT\n".getBytes(StandardCharsets.UTF_8));
            session.stdin.close();
            String out = stdout.get(20, TimeUnit.SECONDS);
            String err = stderr.get(20, TimeUnit.SECONDS);
            int exit = exitCode();
            require(exit == 23, "pipe exit=" + exit);
            require(out.contains("OUT:EOF_INPUT:ENV_OK"), "pipe stdout=" + out);
            require(err.contains("ERR_OK"), "pipe stderr=" + err);
            pass("RISH_PIPE_EOF_ENV_EXIT", runId);
        } finally {
            readers.shutdownNow();
            session.close();
        }
    }

    private static void runPty(String runId) throws Exception {
        RishTestSession session = create(7,
                new String[]{"-c", "sleep 1; stty size; printf 'ENV:%s\\n' \"$RISH_PROBE\"; "
                        + "read line; printf 'PTY:%s\\n' \"$line\"; exit 7"},
                new String[]{"PATH=/system/bin", "RISH_PRESERVE_ENV=1", "RISH_PROBE=PTY_ENV"});
        ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            Future<String> output = reader.submit(() -> readAll(session.stdout));
            resize(43, 132, 800, 600);
            session.stdin.write("PTY_INPUT\n".getBytes(StandardCharsets.UTF_8));
            session.stdin.close();
            String text = output.get(20, TimeUnit.SECONDS);
            int exit = exitCode();
            require(exit == 7, "PTY exit=" + exit);
            require(text.contains("43 132"), "PTY size=" + text);
            require(text.contains("ENV:PTY_ENV"), "PTY env=" + text);
            require(text.contains("PTY:PTY_INPUT"), "PTY input=" + text);
            pass("RISH_PTY_SIZE_ENV_EOF_EXIT", runId);
        } finally {
            reader.shutdownNow();
            session.close();
        }
    }

    private static void runInterrupt(String runId) throws Exception {
        RishTestSession session = create(7, new String[]{"-c",
                "trap 'printf \\\"INT_OK\\\\n\\\"; exit 42' INT; "
                        + "printf 'READY\\n'; while :; do sleep 1; done"},
                new String[]{"PATH=/system/bin", "RISH_PRESERVE_ENV=1"});
        ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            Future<String> output = reader.submit(() -> readAll(session.stdout));
            Thread.sleep(1000);
            session.stdin.write(3);
            session.stdin.flush();
            session.stdin.close();
            String text = output.get(20, TimeUnit.SECONDS);
            int exit = exitCode();
            require(text.contains("READY") && text.contains("INT_OK"), "Ctrl-C output=" + text);
            require(exit == 42, "Ctrl-C exit=" + exit);
            pass("RISH_CTRL_C", runId);
        } finally {
            reader.shutdownNow();
            session.close();
        }
    }

    private static RishTestSession create(int tty, String[] args, String[] environment)
            throws Exception {
        IBinder server = Shizuku.getBinder();
        if (server == null) throw new IllegalStateException("server binder unavailable");
        return RishTestSession.create(server, tty, args, environment);
    }

    private static void resize(int rows, int columns, int xPixels, int yPixels) throws Exception {
        long packed = (rows & 0xffffL) | ((columns & 0xffffL) << 16)
                | ((xPixels & 0xffffL) << 32) | ((yPixels & 0xffffL) << 48);
        transact(RESIZE, packed, false);
    }

    private static int exitCode() throws Exception { return (int) transact(EXIT_CODE, 0, true); }

    private static long transact(int code, long value, boolean readResult) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (code == RESIZE) data.writeLong(value);
            require(Shizuku.getBinder().transact(code, data, reply, 0), "rish call not handled");
            reply.readException();
            return readResult ? reply.readInt() : 0;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static String readAll(InputStream input) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
        return bytes.toString(StandardCharsets.UTF_8.name());
    }

    private static void pass(String marker, String runId) {
        Log.i(TAG, marker + " PASS run=" + safe(runId));
    }

    private static String safe(String runId) { return runId == null ? "missing" : runId; }

    private static String shellQuote(String value) {
        if (value == null) throw new IllegalArgumentException("missing test path");
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private RishProbe() {}
}
