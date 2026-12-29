package io.github.libreluoka.server;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Drains a Process's stdout and stderr concurrently with a bounded wait so a child
 * writing large stderr cannot deadlock pipes and a hung child (or grandchild holding
 * inherited pipe FDs) cannot pin a Binder thread.
 */
final class ProcessDrainer {
    static final long DEFAULT_TIMEOUT_MS = 60_000L;
    private static final long NORMAL_JOIN_MS = 5_000L;
    private static final long TIMEOUT_JOIN_MS = 250L;

    static final class Result {
        final int exitCode;
        final String stdout;
        final String stderr;
        final boolean timedOut;

        Result(int exitCode, String stdout, String stderr, boolean timedOut) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
            this.timedOut = timedOut;
        }

        String combinedOutput() {
            return stdout + stderr;
        }
    }

    private static final int MAX_CAPTURE_CHARS = 256 * 1024;

    private ProcessDrainer() {}

    static Result drainAndWait(Process process, String stderrThreadName)
            throws IOException, InterruptedException {
        return drainAndWait(process, stderrThreadName, DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    static Result drainAndWait(Process process, String stderrThreadName,
            long timeout, TimeUnit unit) throws IOException, InterruptedException {
        long boundedTimeoutNanos = Math.max(1L, unit.toNanos(timeout));
        closeQuietly(process.getOutputStream());
        Object stdoutLock = new Object();
        Object stderrLock = new Object();
        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();
        AtomicReference<IOException> stdoutError = new AtomicReference<>();

        Thread stdoutReader = startReader(
                process.getInputStream(), stdout, stdoutLock, stdoutError,
                stderrThreadName + "-stdout");
        Thread stderrReader = startReader(
                process.getErrorStream(), stderr, stderrLock, null,
                stderrThreadName);

        boolean timedOut = false;
        boolean interrupted = false;
        int exitCode = -1;
        try {
            if (ProcessCompat.waitFor(process, boundedTimeoutNanos, TimeUnit.NANOSECONDS)) {
                exitCode = process.exitValue();
            } else {
                timedOut = true;
                ProcessCompat.destroyForcibly(process);
                ProcessCompat.waitFor(process, 1000, TimeUnit.MILLISECONDS);
                exitCode = -1;
            }
        } catch (InterruptedException error) {
            interrupted = true;
            ProcessCompat.destroyForcibly(process);
            throw error;
        } finally {
            if (timedOut || interrupted) {
                closeQuietly(process.getInputStream());
                closeQuietly(process.getErrorStream());
                stdoutReader.interrupt();
                stderrReader.interrupt();
            }
            if (!interrupted) {
                long joinMs = timedOut ? TIMEOUT_JOIN_MS : NORMAL_JOIN_MS;
                stdoutReader.join(joinMs);
                stderrReader.join(joinMs);
            }
        }

        if (!timedOut && stdoutError.get() != null) {
            throw stdoutError.get();
        }

        String stdoutText;
        synchronized (stdoutLock) {
            stdoutText = stdout.toString();
        }
        String stderrText;
        synchronized (stderrLock) {
            stderrText = stderr.toString();
        }
        return new Result(exitCode, stdoutText, stderrText, timedOut);
    }

    private static Thread startReader(InputStream stream, StringBuilder target, Object lock,
            AtomicReference<IOException> errorSink, String name) {
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    synchronized (lock) {
                        if (target.length() < MAX_CAPTURE_CHARS) {
                            int remaining = MAX_CAPTURE_CHARS - target.length();
                            if (line.length() + 1 <= remaining) {
                                target.append(line).append('\n');
                            } else {
                                target.append(line, 0, remaining);
                            }
                        }
                    }
                }
            } catch (IOException error) {
                if (errorSink != null) {
                    errorSink.compareAndSet(null, error);
                }
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (IOException ignored) {
        }
    }
}
