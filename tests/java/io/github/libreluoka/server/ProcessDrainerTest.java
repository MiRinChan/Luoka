package io.github.libreluoka.server;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public final class ProcessDrainerTest {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        // Write >128 KiB to stderr BEFORE writing to stdout. A sequential reader that
        // waits on stdout first would deadlock once stderr fills the OS pipe buffer.
        Process process = new ProcessBuilder(
                "/bin/sh", "-c",
                "i=0; while [ $i -lt 2048 ]; do "
                        + "printf 'stderr-line-padding-0123456789abcdef0123456789abcdef-0123456789\\n' >&2; "
                        + "i=$((i + 1)); done; "
                        + "printf 'stdout-complete\\n'")
                .start();

        AtomicReference<ProcessDrainer.Result> resultRef = new AtomicReference<>();
        AtomicReference<Throwable> errorRef = new AtomicReference<>();
        Thread runner = new Thread(() -> {
            try {
                resultRef.set(ProcessDrainer.drainAndWait(process, "test-stderr-drainer"));
            } catch (Throwable error) {
                errorRef.set(error);
            }
        });
        runner.start();
        runner.join(TimeUnit.SECONDS.toMillis(10));
        if (runner.isAlive()) {
            process.destroyForcibly();
            throw new AssertionError("ProcessDrainer deadlocked on >64 KiB stderr before stdout");
        }
        if (errorRef.get() != null) {
            throw new AssertionError("ProcessDrainer failed", errorRef.get());
        }
        ProcessDrainer.Result result = resultRef.get();
        require(result != null && result.exitCode == 0, "child process must exit 0");
        require(result.stdout.contains("stdout-complete"), "stdout must be captured");
        require(result.stderr.length() > 100_000, "large stderr must be drained completely");
        require(result.combinedOutput().contains("stdout-complete")
                && result.combinedOutput().contains("stderr-line-padding"),
                "combined output must contain both streams");
        require(!result.timedOut, "completed child must not report timedOut");

        // Hung child (including a forked grandchild inheriting stdout/stderr pipes, as happens
        // under dash /bin/sh) must return promptly when timeout elapses.
        Process hung = new ProcessBuilder("/bin/sh", "-c", "sleep 10 & wait").start();
        long startNanos = System.nanoTime();
        ProcessDrainer.Result hungResult = ProcessDrainer.drainAndWait(
                hung, "test-hung-stderr", 300, TimeUnit.MILLISECONDS);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        require(hungResult.timedOut, "hung child must report timedOut=true");
        require(hungResult.exitCode != 0, "timed-out child must report non-zero exit");
        require(!hung.isAlive(), "timed-out child must be terminated");
        require(elapsedMs < 3000, "timeout must return promptly, took " + elapsedMs + "ms");

        System.out.println("ProcessDrainerTest passed");
    }
}
